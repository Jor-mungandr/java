package com.hmdp.agent.tools;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.hmdp.entity.SeckillVoucher;
import com.hmdp.entity.Shop;
import com.hmdp.entity.ShopType;
import com.hmdp.entity.Voucher;
import com.hmdp.service.ISeckillVoucherService;
import com.hmdp.service.IShopService;
import com.hmdp.service.IShopTypeService;
import com.hmdp.service.IVoucherService;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.stereotype.Component;

import javax.annotation.Resource;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static com.hmdp.utils.RedisConstants.SHOP_GEO_KEY;

/**
 * 店铺与优惠券工具集，供 LLM 通过 Function Calling 调用。
 *
 * ============ 两条硬性约束 ============
 *
 * 【约束1：返回值绝不能为空】
 * LangChain4j 构造 ToolExecutionResultMessage 时会 ensureNotBlank，
 * 一旦工具返回空串或 null，整个对话抛 IllegalArgumentException: text cannot be null or blank。
 * → 所有方法统一通过 finish() 收口，保证非空。
 *
 * 【约束2：参数一律用 String】
 * LangChain4j 0.35.0 对 Integer/double 等非 String 参数的绑定不稳健，
 * 模型传 "5" 或省略参数时可能在反射调用前就失败，且异常 message 为 null，
 * 表现为上面那条误导性的 "text cannot be null or blank"。
 * → 所有参数声明为 String，在方法内用 parseXxx 手动转换并给默认值。
 *
 * ============ 设计原则 ============
 * 1. 全部只读 —— 不注册任何交易类操作（抢券/下单/支付）
 * 2. 查不到时返回文字说明而非 null —— 防止模型编造
 * 3. @Tool 描述写清「做什么 / 返回什么 / 什么时候调」
 * 4. 折扣率在 Java 里算好 —— 模型算术不可靠
 */
@Slf4j
@Component
public class ShopTools {

    @Resource
    private IShopService shopService;
    @Resource
    private IShopTypeService shopTypeService;
    @Resource
    private IVoucherService voucherService;
    @Resource
    private ISeckillVoucherService seckillVoucherService;
    @Resource
    private StringRedisTemplate stringRedisTemplate;

    private static final int MAX_LIMIT = 10;

    // ==================== 1. 店铺详情（支持名称或ID） ====================

    @Tool("查询某家具体店铺的详情，返回名称、区域、地址、人均价格、评分、销量、评论数、营业时间。" +
            "【重要】用户说的是店名（如 海底捞、新白鹿、浅草屋），不是ID。" +
            "当用户问「XX店在哪/怎么样/人均多少/营业时间」时，把店名传给 shopName 参数即可，" +
            "绝对不要向用户索要店铺ID，用户也不知道ID是什么。" +
            "只有用户自己报出数字ID时才使用 shopId 参数。")
    public String getShopInfo(
            @P("店铺名称关键词，如 海底捞、新白鹿、浅草屋，可省略") String shopName,
            @P("店铺ID（纯数字），仅当用户直接给出ID时才用，可省略") String shopId) {

        log.info("[Tool] getShopInfo, shopName={}, shopId={}", shopName, shopId);
        try {
            // 优先按 ID 查（用户明确给了数字）
            Long id = parseLong(shopId, null);
            if (id != null) {
                Shop shop = shopService.getById(id);
                if (shop != null) {
                    return finish(safeJson(shop), "商户详情(按ID)");
                }
                // ID 查不到时，如果没给名字就直接返回不存在
                if (StrUtil.isBlank(shopName)) {
                    return "商户不存在：数据库中查不到 ID 为 " + id + " 的商户";
                }
            }

            // 按名称模糊搜（更符合真实用户表达）
            if (StrUtil.isNotBlank(shopName)) {
                List<Shop> matched = shopService.list(
                        new QueryWrapper<Shop>()
                                .like("name", shopName.trim())
                                .orderByDesc("score")
                                .last("LIMIT " + MAX_LIMIT));

                if (matched == null || matched.isEmpty()) {
                    // 名称搜不到时，给个有用的提示而不是干巴巴的"不存在"
                    return "没有找到名称包含「" + shopName + "」的店铺。"
                            + "可以试试问「有什么火锅店」这类分类查询，或者换个关键词。";
                }
                if (matched.size() == 1) {
                    return finish(safeJson(matched.get(0)), "商户详情(按名称)");
                }
                // 多个匹配：全部返回，让模型告诉用户有哪些分店
                return finish(safeJson(matched),
                        "名称包含「" + shopName + "」的 " + matched.size() + " 家店铺");
            }

            return "请告诉我要查询哪家店铺的名称";
        } catch (Throwable e) {
            return fail("查询店铺详情", e);
        }
    }

    // ==================== 2. 按类型查店铺 ====================

    @Tool("根据店铺类型查询店铺列表，支持一级分类和二级分类。" +
            "一级分类如：美食、KTV、丽人·美发、健身运动、按摩·足疗、美容SPA、亲子游乐、酒吧、轰趴馆、美睫·美甲；" +
            "美食下的二级分类如：火锅、烧烤、日料、烤鱼、茶餐厅、江浙菜、西餐。" +
            "当用户说「有什么火锅店」「推荐几家KTV」这类按类别查找的需求时调用。" +
            "返回结果已按评分从高到低排序。limit 可省略，默认 5 条。")
    public String queryShopsByType(
            @P("店铺类型名称，如 火锅、KTV、美食") String typeName,
            @P("返回条数，可省略，默认5，最大10") String limit) {

        log.info("[Tool] queryShopsByType, typeName={}, limit={}", typeName, limit);
        try {
            if (StrUtil.isBlank(typeName)) {
                return "请告诉我你想找哪一类店铺，例如：火锅、KTV、美食、按摩";
            }

            Long typeId = resolveTypeId(typeName);
            if (typeId == null) {
                return "没有找到类型「" + typeName + "」。当前支持的分类有：" + listAllTypeNames();
            }

            int safeLimit = clampLimit(parseInt(limit, 5));

            // 注意：这里用 QueryWrapper + 字符串列名，而不是 LambdaQueryWrapper + Shop::getXxx。
            // 原因：LambdaQueryWrapper 需要反射读取 SerializedLambda 的内部字段来还原列名，
            // 而 JDK 16+ 的模块封装禁止此反射（InaccessibleObjectException: java.lang.invoke），
            // 导致 SerializedLambdaMeta 初始化失败。字符串列名没有这个问题，且性能更好（无反射）。
            QueryWrapper<Shop> wrapper = new QueryWrapper<>();

            // 判断查到的是二级分类还是一级分类：
            // 二级分类直接按 sub_type_id 精确匹配；一级分类按 type_id 匹配全部子商户
            ShopType matched = shopTypeService.getById(typeId);
            boolean isSubType = matched != null && matched.getParentId() != null
                    && matched.getParentId() > 0;

            if (isSubType) {
                wrapper.eq("sub_type_id", typeId);
            } else {
                wrapper.eq("type_id", typeId);
            }
            wrapper.orderByDesc("score").last("LIMIT " + safeLimit);

            List<Shop> shops = shopService.list(wrapper);

            if (shops == null || shops.isEmpty()) {
                // 二级分类为空时给出降级提示：告诉用户该分类下没有，但父分类有
                if (isSubType) {
                    return "「" + typeName + "」下暂时没有店铺，但「"
                            + parentTypeName(matched.getParentId()) + "」分类下有其他店铺可推荐";
                }
                return "「" + typeName + "」类型下暂时没有店铺";
            }
            return finish(safeJson(shops), "「" + typeName + "」类型的店铺列表");
        } catch (Throwable e) {
            return fail("查询「" + typeName + "」类型店铺", e);
        }
    }

    // ==================== 2b. 按关键词搜索店名 ====================

    @Tool("按关键词搜索店铺列表（可返回多家）。" +
            "适用于用户想找「名字里带某个词」的店，但不确定具体是哪一家的情况，" +
            "例如「有哪些火锅店」、「带‘老北京’的店」。返回按评分排序的列表。" +
            "如果用户明确只问某一家店（如「海底捞怎么样」），用 getShopInfo 更合适。")
    public String searchShopsByName(
            @P("搜索关键词，如 火锅、老北京、寿司") String keyword,
            @P("返回条数，可省略，默认5，最大10") String limit) {

        log.info("[Tool] searchShopsByName, keyword={}, limit={}", keyword, limit);
        try {
            if (StrUtil.isBlank(keyword)) {
                return "请提供要搜索的关键词，例如：火锅、寿司、KTV";
            }

            int safeLimit = clampLimit(parseInt(limit, 5));
            List<Shop> shops = shopService.list(
                    new QueryWrapper<Shop>()
                            .like("name", keyword.trim())
                            .orderByDesc("score")
                            .last("LIMIT " + safeLimit));

            if (shops == null || shops.isEmpty()) {
                return "没有找到名称中包含「" + keyword + "」的店铺";
            }
            return finish(safeJson(shops), "名称包含「" + keyword + "」的店铺");
        } catch (Throwable e) {
            return fail("按关键词搜索店铺", e);
        }
    }

    // ==================== 3. 附近店铺 ====================

    @Tool("根据用户当前位置的经纬度查询附近的店铺，结果按距离从近到远排序。" +
            "当用户说「附近有什么店」「离我最近的店」这类需求时调用。" +
            "如果用户没有提供坐标，请先询问用户当前位置的经纬度，不要自行编造坐标。")
    public String getNearbyShops(
            @P("经度，如 121.499") String longitude,
            @P("纬度，如 31.239") String latitude,
            @P("搜索半径（米），可省略，默认 3000") String radius) {

        log.info("[Tool] getNearbyShops, x={}, y={}, radius={}", longitude, latitude, radius);
        try {
            Double x = parseDouble(longitude);
            Double y = parseDouble(latitude);
            if (x == null || y == null) {
                return "请提供有效的经纬度坐标（经度范围 -180~180，纬度范围 -90~90）";
            }

            int safeRadius = clampRadius(parseInt(radius, 3000));
            String key = SHOP_GEO_KEY + 0;

            GeoResults<RedisGeoCommands.GeoLocation<String>> results = stringRedisTemplate.opsForGeo()
                    .search(key,
                            GeoReference.fromCoordinate(x, y),
                            new Distance(safeRadius),
                            RedisGeoCommands.GeoSearchCommandArgs.newGeoSearchArgs()
                                    .includeDistance()
                                    .limit(MAX_LIMIT));

            if (results == null || results.getContent() == null || results.getContent().isEmpty()) {
                return "在半径 " + safeRadius + " 米内没有找到店铺。可能该区域未收录，或附近商户数据尚未初始化。";
            }

            List<Long> ids = new ArrayList<>();
            Map<String, Double> distanceMap = new HashMap<>();
            for (GeoResult<RedisGeoCommands.GeoLocation<String>> r : results.getContent()) {
                String shopIdStr = r.getContent().getName();
                Long sid = parseLong(shopIdStr, null);
                if (sid != null) {
                    ids.add(sid);
                    distanceMap.put(String.valueOf(sid), r.getDistance().getValue());
                }
            }
            if (ids.isEmpty()) {
                return "在半径 " + safeRadius + " 米内没有找到有效店铺";
            }

            List<Shop> shops = shopService.query()
                    .in("id", ids)
                    .last("ORDER BY FIELD(id," + StrUtil.join(",", ids) + ")")
                    .list();
            if (shops == null || shops.isEmpty()) {
                return "附近查到 " + ids.size() + " 个商户坐标，但数据库中找不到对应的商户详情";
            }
            shops.forEach(s -> s.setDistance(distanceMap.get(String.valueOf(s.getId()))));
            return finish(safeJson(shops), "附近的店铺");
        } catch (Throwable e) {
            return fail("查询附近店铺", e);
        }
    }

    // ==================== 4. 店铺的优惠券 ====================

    @Tool("查询指定店铺可用的优惠券列表。返回券的标题、面值、售价、折扣率、库存、使用规则。" +
            "当用户询问某家店有什么优惠、有什么券、能否便宜点时必须调用此工具。" +
            "注意：本工具只查询，不执行领取或购买。")
    public String queryVoucherOfShop(@P("商户ID，纯数字") String shopId) {
        log.info("[Tool] queryVoucherOfShop, shopId={}", shopId);
        Long id = parseLong(shopId, null);
        if (id == null) {
            return "请提供一个有效的商户ID（纯数字）";
        }
        try {
            List<Voucher> vouchers = voucherService.query()
                    .eq("shop_id", id)
                    .list();
            if (vouchers == null || vouchers.isEmpty()) {
                return "商户 " + id + " 目前没有可用的优惠券";
            }

            // 折扣率在 Java 里算好，不让模型做算术
            List<Map<String, Object>> result = new ArrayList<>();
            for (Voucher v : vouchers) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("券ID", v.getId());
                item.put("标题", v.getTitle());
                item.put("副标题", v.getSubTitle());
                if (v.getPayValue() != null) {
                    item.put("售价", yuan(v.getPayValue()));
                }
                if (v.getActualValue() != null) {
                    item.put("面值", yuan(v.getActualValue()));
                }
                if (v.getPayValue() != null && v.getActualValue() != null && v.getActualValue() > 0) {
                    item.put("相当于", String.format("%.1f折", v.getPayValue() * 10.0 / v.getActualValue()));
                    item.put("可省", yuan(v.getActualValue() - v.getPayValue()));
                }
                item.put("库存", queryStock(v.getId()));
                item.put("使用规则", StrUtil.blankToDefault(v.getRules(), "无特殊限制"));
                result.add(item);
            }
            return finish(safeJson(result), "商户 " + id + " 的优惠券列表");
        } catch (Throwable e) {
            return fail("查询优惠券", e);
        }
    }

    // ==================== 返回值收口 ====================

    /**
     * 保证返回值非空。所有 @Tool 方法必须经过它返回。
     * 这是对 LangChain4j ensureNotBlank 校验的兜底。
     */
    private String finish(String text, String desc) {
        if (StrUtil.isBlank(text)) {
            log.warn("[Tool] 返回内容为空, desc={}", desc);
            return desc + "：查询成功但没有返回内容";
        }
        log.info("[Tool] 返回 {} 字符, desc={}", text.length(), desc);
        return text;
    }

    /**
     * 统一异常处理：把异常转成非空的自然语言文本。
     * 绝不能把异常抛给 LangChain4j —— 它会用 e.getMessage() 构造消息，
     * 而 NPE 等异常的 message 为 null，会引发二次异常掩盖真实原因。
     */
    private String fail(String action, Throwable e) {
        String msg = e.getMessage();
        if (StrUtil.isBlank(msg)) {
            msg = e.getClass().getSimpleName();
        }
        log.error("[Tool] {}失败: {}", action, msg, e);
        return action + "时发生错误：" + msg;
    }

    /** 安全序列化，失败时返回 null 交给 finish 处理 */
    private String safeJson(Object obj) {
        try {
            String json = JSONUtil.toJsonStr(obj);
            return "null".equals(json) ? null : json;
        } catch (Throwable e) {
            log.error("[Tool] JSON 序列化失败, type={}",
                    obj == null ? "null" : obj.getClass().getName(), e);
            return null;
        }
    }

    // ==================== 参数解析 ====================

    private Long parseLong(String s, Long def) {
        if (StrUtil.isBlank(s)) return def;
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            log.warn("[Tool] 无法解析为 Long: {}", s);
            return def;
        }
    }

    private int parseInt(String s, int def) {
        if (StrUtil.isBlank(s)) return def;
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            log.warn("[Tool] 无法解析为 int: {}", s);
            return def;
        }
    }

    private Double parseDouble(String s) {
        if (StrUtil.isBlank(s)) return null;
        try {
            double v = Double.parseDouble(s.trim());
            return Double.isNaN(v) || Double.isInfinite(v) ? null : v;
        } catch (NumberFormatException e) {
            log.warn("[Tool] 无法解析为 double: {}", s);
            return null;
        }
    }

    private int clampLimit(int limit) {
        if (limit <= 0) return 5;
        return Math.min(limit, MAX_LIMIT);
    }

    /** 列出全部可用分类名（一级 + 二级），供匹配失败时提示用户 */
    private String listAllTypeNames() {
        List<ShopType> types = shopTypeService.list();
        if (types == null || types.isEmpty()) {
            return "（暂未配置任何店铺分类）";
        }
        // 一级分类平铺，二级分类用括号附在其父分类后
        Map<Long, List<String>> subMap = new HashMap<>();
        List<String> roots = new ArrayList<>();
        for (ShopType t : types) {
            if (t.getParentId() != null && t.getParentId() > 0) {
                subMap.computeIfAbsent(t.getParentId(), k -> new ArrayList<>()).add(t.getName());
            } else {
                roots.add(t.getName());
            }
        }
        StringBuilder sb = new StringBuilder();
        for (String root : roots) {
            if (sb.length() > 0) sb.append("、");
            sb.append(root);
        }
        // 二级分类单独列一段，方便模型知道可以按这些词查
        List<String> allSubs = new ArrayList<>();
        subMap.values().forEach(allSubs::addAll);
        if (!allSubs.isEmpty()) {
            sb.append("；细分品类有：").append(String.join("、", allSubs));
        }
        return sb.toString();
    }

    /** 查父分类名称，用于二级分类为空时的降级提示 */
    private String parentTypeName(Long parentId) {
        if (parentId == null) return "上级";
        ShopType p = shopTypeService.getById(parentId);
        return p == null ? "上级" : p.getName();
    }

    private int clampRadius(int radius) {
        if (radius <= 0) return 3000;
        return Math.min(radius, 20000);
    }

    private String yuan(long fen) {
        return String.format("%.2f元", fen / 100.0);
    }

    private Object queryStock(Long voucherId) {
        if (voucherId == null) return "不限";
        try {
            SeckillVoucher sv = seckillVoucherService.getById(voucherId);
            return sv == null ? "不限" : sv.getStock();
        } catch (Throwable e) {
            log.warn("[Tool] 查询库存失败, voucherId={}", voucherId, e);
            return "未知";
        }
    }

    /** 类型名 → typeId，支持精确与包含匹配 */
    private Long resolveTypeId(String typeName) {
        if (StrUtil.isBlank(typeName)) return null;
        List<ShopType> types = shopTypeService.list();
        if (types == null || types.isEmpty()) return null;
        String target = typeName.trim();
        for (ShopType t : types) {
            if (target.equals(t.getName())) return t.getId();
        }
        for (ShopType t : types) {
            String n = t.getName();
            if (StrUtil.isBlank(n)) continue;
            if (target.contains(n) || n.contains(target)) return t.getId();
        }
        return null;
    }
}
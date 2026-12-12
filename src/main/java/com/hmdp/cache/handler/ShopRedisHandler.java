package com.hmdp.cache.handler;

import cn.hutool.json.JSONUtil;
import com.github.benmanes.caffeine.cache.Cache;
import com.hmdp.entity.Shop;
import com.hmdp.service.IShopService;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RBloomFilter;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import javax.annotation.Resource;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static com.hmdp.utils.RedisConstants.CACHE_SHOP_KEY;
import static com.hmdp.utils.RedisConstants.CACHE_SHOP_TTL;
import static com.hmdp.utils.RedisConstants.SHOP_GEO_KEY;

/**
 * Redis 侧的缓存操作封装 + 启动预热。
 *
 * 修复了参考实现里的 key 双拼 bug：
 * 原代码 `set(key + shop.getId(), json)` 会把 key 拼成 "cache:shop:11"，
 * 与读路径的 "cache:shop:1" 对不上，导致同步实际不生效。
 */
@Slf4j
@Component
public class ShopRedisHandler implements InitializingBean {

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Resource
    private IShopService shopService;

    @Resource
    private Cache<String, Object> localCacheManager;

    @Resource
    private RBloomFilter<Long> shopBloomFilter;

    /**
     * 启动预热：把全部商户加载进 Caffeine + Redis。
     * 适用于商户数量较小的场景（黑马点评 tb_shop 只有几十条）。
     * 若商户量很大，应改为按需加载 + Canal 增量同步。
     */
    @Override
    public void afterPropertiesSet() {
        try {
            List<Shop> shopList = shopService.list();
            if (shopList == null || shopList.isEmpty()) {
                log.info("[预热] tb_shop 无数据，跳过预热");
                return;
            }
            for (Shop shop : shopList) {
                String key = CACHE_SHOP_KEY + shop.getId();
                localCacheManager.put(key, shop);
                stringRedisTemplate.opsForValue()
                        .set(key, JSONUtil.toJsonStr(shop), CACHE_SHOP_TTL, TimeUnit.MINUTES);
                shopBloomFilter.add(shop.getId());
            }
            log.info("[预热] 完成，共加载 {} 条商户缓存", shopList.size());
            log.info("[预热] 布隆过滤器写入 {} 个商户 ID", shopList.size());

            // 同步导入 GEO 数据
            // queryShopByType 在带经纬度时会走 GEO 查询，若 Redis 里没有 shop:geo:*，
            // 前端按分类查看店铺会一直返回空列表。
            loadGeoData(shopList);

        } catch (Exception e) {
            // 预热失败不能拖垮启动
            log.error("[预热] 商户缓存预热失败", e);
        }
    }

    /**
     * 把商户坐标写入 Redis GEO，供「附近店铺」和「按分类+坐标查店」使用。
     *
     * Key 设计：shop:geo:{typeId}
     *   与 ShopServiceImpl.queryShopByType 里的 key 保持一致（按一级分类分桶）。
     *
     * 另外额外维护 shop:geo:0 作为「不限类型」的全局集合，
     * 供 agent 的 getNearbyShops 工具使用。
     */
    private void loadGeoData(List<Shop> shopList) {
        int count = 0;
        for (Shop shop : shopList) {
            if (shop.getX() == null || shop.getY() == null || shop.getId() == null) {
                continue;
            }
            String member = String.valueOf(shop.getId());
            Point point = new Point(shop.getX(), shop.getY());

            // 1. 按一级分类分桶（前端按分类查店用）
            if (shop.getTypeId() != null) {
                stringRedisTemplate.opsForGeo()
                        .add(SHOP_GEO_KEY + shop.getTypeId(), point, member);
            }
            // 2. 全局桶（agent 的附近店铺工具用）
            stringRedisTemplate.opsForGeo()
                    .add(SHOP_GEO_KEY + 0, point, member);
            count++;
        }
        log.info("[预热] GEO 数据导入完成，共 {} 个商户坐标", count);
    }

    /** 写入/更新 Redis 缓存 */
    public void saveShop(Shop shop) {
        if (shop == null || shop.getId() == null) {
            return;
        }
        String key = CACHE_SHOP_KEY + shop.getId();
        stringRedisTemplate.opsForValue()
                .set(key, JSONUtil.toJsonStr(shop), CACHE_SHOP_TTL, TimeUnit.MINUTES);
        // Canal 捕获到新增/更新商户时，同步写入布隆过滤器
        shopBloomFilter.add(shop.getId());
    }

    /** 删除 Redis 缓存 */
    public void deleteShopById(Long id) {
        if (id == null) {
            return;
        }
        stringRedisTemplate.delete(CACHE_SHOP_KEY + id);
    }
}
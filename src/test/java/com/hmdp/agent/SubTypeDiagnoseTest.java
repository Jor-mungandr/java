package com.hmdp.agent;

import cn.hutool.json.JSONUtil;
import com.hmdp.entity.Shop;
import com.hmdp.service.IShopService;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.junit4.SpringRunner;

import java.lang.reflect.Field;

import static com.hmdp.utils.RedisConstants.CACHE_SHOP_KEY;

/**
 * 诊断 subTypeId 为什么没有进入 Redis。
 *
 * 三层检查：
 * 1. 实体类有没有这个字段（验证是否编译了最新代码）
 * 2. 数据库查询出来的对象有没有值（验证 SQL 和字段映射）
 * 3. Redis 里存的 JSON 有没有（验证序列化）
 *
 * 哪一层丢的，一眼就能看出来。
 */
@RunWith(SpringRunner.class)
@SpringBootTest
public class SubTypeDiagnoseTest {

    @Autowired
    private IShopService shopService;
    @Autowired
    private StringRedisTemplate redis;

    @Test
    public void diagnose() {
        System.out.println("\n========== 第1层：实体类字段 ==========");
        Field[] fields = Shop.class.getDeclaredFields();
        boolean hasSubType = false;
        for (Field f : fields) {
            if ("subTypeId".equals(f.getName())) {
                hasSubType = true;
                System.out.println("✅ 实体类有 subTypeId 字段, 类型=" + f.getType().getName());
            }
        }
        if (!hasSubType) {
            System.out.println("❌ 实体类没有 subTypeId 字段！代码未重新编译");
            System.out.println("   当前所有字段: ");
            for (Field f : fields) {
                System.out.println("     - " + f.getName());
            }
            return;
        }

        System.out.println("\n========== 第2层：数据库查询 ==========");
        Shop s5 = shopService.getById(5L);
        if (s5 == null) {
            System.out.println("❌ 查不到 id=5 的商户");
        } else {
            System.out.println("id=5 name=" + s5.getName());
            System.out.println("  typeId=" + s5.getTypeId());
            System.out.println("  subTypeId=" + s5.getSubTypeId()
                    + (s5.getSubTypeId() == null ? "  ❌ 为 null（SQL 未落库或字段映射失败）" : "  ✅"));
            System.out.println("  >>> 完整 JSON: " + JSONUtil.toJsonStr(s5));
        }

        System.out.println("\n========== 第3层：Redis 缓存 ==========");
        String cached = redis.opsForValue().get(CACHE_SHOP_KEY + 5);
        if (cached == null) {
            System.out.println("⚠️ Redis 里没有 " + CACHE_SHOP_KEY + 5 + "（尚未预热或已被清理）");
        } else {
            System.out.println("缓存内容: " + cached);
            System.out.println("包含 subTypeId: " + cached.contains("subTypeId"));
        }

        System.out.println("\n========== 第4层：分类表 ==========");
        System.out.println("提醒：tb_shop_type 是另一张表，它的缓存 key 是 cache:shop:type");
        String typeCache = redis.opsForValue().get("cache:shop:type");
        System.out.println("cache:shop:type 内容 = " + typeCache);
    }
}
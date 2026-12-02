package com.hmdp.service;

import com.hmdp.service.impl.VoucherOrderServiceImpl;
import com.hmdp.utils.RedisConstants;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.test.context.junit4.SpringRunner;

import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;

/**
 * 验证 restoreStock 的 Redis 回补行为（自愈版）。
 *
 * ============ 背景 ============
 * 原实现用 Redis 的 INCR 回补库存。INCR 在 key 不存在时会先置 0 再加 1，
 * 凭空造出「库存=1」的 key。
 *
 * 危害不是超卖（DB 的 gt("stock",0) 保证不减成负数），而是**静默少卖**：
 * 设 key 丢失时 DB 库存为 D0，此后恒有 R = D - D0。
 * 只要 D0 > 0，Redis 就长期少报库存，那些真实库存永远卖不出去。
 * 例：D0=100，取消一单后 DB=101 而 Redis=1，剩下 100 件全冻结。
 *
 * ============ 修复后 ============
 * restore_stock.lua 在 key 不存在时，用 DB 当前库存 SET 重建（自愈）。
 * 重建后 R == D，库存不再冻结。
 *
 * ============ 怎么跑 ============
 * 直接运行 @Test 方法。需要 MySQL / Redis / Canal 可用
 * （会加载完整 Spring 上下文）。
 *
 * ⚠️ 用 voucherId = 999999（库中不存在的券），不会碰真实库存。
 */
@RunWith(SpringRunner.class)
@SpringBootTest
public class RestoreStockTest {

    private static final Long TEST_VOUCHER_ID = 999999L;

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @Autowired
    private VoucherOrderServiceImpl voucherOrderService;

    private String testKey() {
        return RedisConstants.SECKILL_STOCK_KEY + TEST_VOUCHER_ID;
    }

    /**
     * 场景一：key 存在时，应该正常 +1（不重建）。
     *
     * 期望：100 → 101，脚本返回 1
     */
    @Test
    public void testRestoreWhenKeyExists() {
        String key = testKey();
        stringRedisTemplate.delete(key);
        stringRedisTemplate.opsForValue().set(key, "100");

        System.out.println("========================================");
        System.out.println("【场景一】key 存在，初始值 100");

        Long ret = executeRestoreScript(key, "1");
        String after = stringRedisTemplate.opsForValue().get(key);

        System.out.println("  脚本返回：" + ret + "（期望 1 = 正常回补）");
        System.out.println("  库存变为：" + after + "（期望 101）");
        System.out.println("========================================");

        assertEquals("key 存在时脚本应返回 1", Long.valueOf(1L), ret);
        assertEquals("key 存在时应回补为 101", "101", after);

        stringRedisTemplate.delete(key);
    }

    /**
     * 场景二：key 不存在时，用 DB 库存重建（自愈）。
     *
     * 这是修复的核心：不再凭空造 1，而是恢复成 DB 的真实值。
     */
    @Test
    public void testRestoreRebuildsFromDbWhenKeyMissing() {
        String key = testKey();
        stringRedisTemplate.delete(key);

        System.out.println("========================================");
        System.out.println("【场景二】key 不存在，模拟 Redis 库存丢失");
        System.out.println("  模拟 DB 库存 = 101（下单后取消，DB 已 +1）");

        Long ret = executeRestoreScript(key, "101");
        String after = stringRedisTemplate.opsForValue().get(key);

        System.out.println("  脚本返回：" + ret + "（期望 -1 = 已重建）");
        System.out.println("  库存变为：" + after + "（期望 101，与 DB 一致）");
        System.out.println("  ⚠️ 修复前这里是 1（凭空造出），会少卖 100 件");
        System.out.println("========================================");

        assertEquals("key 缺失时脚本应返回 -1", Long.valueOf(-1L), ret);
        assertEquals("应重建为 DB 库存 101，而非凭空 1", "101", after);

        stringRedisTemplate.delete(key);
    }

    /**
     * 场景三：key 不存在且没有 DB 库存可参考时，不处理。
     *
     * 此时应保持 key 缺失，让 seckill.lua 立即报错，
     * 而不是继续静默少卖。
     */
    @Test
    public void testRestoreWithoutDbStockLeavesKeyMissing() {
        String key = testKey();
        stringRedisTemplate.delete(key);

        System.out.println("========================================");
        System.out.println("【场景三】key 不存在，且调用方未提供 DB 库存");

        // 传空串，模拟 dbStock == null
        Long ret = executeRestoreScript(key, "");
        Boolean exists = stringRedisTemplate.hasKey(key);
        String value = stringRedisTemplate.opsForValue().get(key);

        System.out.println("  脚本返回：" + ret + "（期望 0 = 未处理）");
        System.out.println("  key 是否存在：" + exists + "（期望 false）");
        System.out.println("  值：" + value + "（期望 null）");
        System.out.println("  这样 seckill.lua 的 tonumber(get) 得到 nil 会立即报错，");
        System.out.println("  把故障暴露出来而不是继续静默少卖");
        System.out.println("========================================");

        assertEquals("无 DB 库存时脚本应返回 0", Long.valueOf(0L), ret);
        assertFalse("key 不应被创建", Boolean.TRUE.equals(exists));
        assertNull("值应为 null", value);

        stringRedisTemplate.delete(key);
    }

    /**
     * 场景四：核心验证 —— 自愈后 Redis 与 DB 是否一致。
     *
     * 模拟完整故障链路：D0=100 时 key 丢失，取消一单。
     * 修复后：DB=101，Redis=101，一致。
     * 修复前：DB=101，Redis=1，少报 100 件。
     */
    @Test
    public void testSelfHealMakesRedisMatchDb() {
        String key = testKey();
        stringRedisTemplate.delete(key);

        int d0 = 100;          // key 丢失时的 DB 库存
        int dbAfter = d0 + 1;  // 取消一单后 DB 变 101

        System.out.println("========================================");
        System.out.println("【场景四】完整故障链路：D0=" + d0 + " 时 key 丢失，然后取消一单");

        Long ret = executeRestoreScript(key, String.valueOf(dbAfter));
        String redisVal = stringRedisTemplate.opsForValue().get(key);

        System.out.println("  DB 库存：" + dbAfter);
        System.out.println("  Redis 库存：" + redisVal);
        System.out.println("  脚本返回：" + ret + "（-1 = 触发了自愈）");

        boolean consistent = String.valueOf(dbAfter).equals(redisVal);
        System.out.println("  一致性：" + (consistent ? "✅ 一致，库存未被冻结" : "❌ 不一致"));
        System.out.println("  （修复前：Redis=1，会冻结 " + (dbAfter - 1) + " 件库存）");
        System.out.println("========================================");

        assertEquals("自愈后 Redis 应与 DB 一致", String.valueOf(dbAfter), redisVal);

        stringRedisTemplate.delete(key);
    }

    // ==================== 辅助方法 ====================

    /**
     * 直接执行 restore_stock.lua，验证返回值语义。
     *
     * @param key          库存 key
     * @param dbStockArg   DB 库存参数，传 "" 模拟 null
     */
    private Long executeRestoreScript(String key, String dbStockArg) {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource("lua/restore_stock.lua"));
        script.setResultType(Long.class);
        return stringRedisTemplate.execute(script, Collections.singletonList(key), "1", dbStockArg);
    }
}
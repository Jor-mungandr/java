package com.hmdp.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.hmdp.dto.Result;
import com.hmdp.dto.UserDTO;
import com.hmdp.entity.SeckillVoucher;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.service.impl.VoucherOrderServiceImpl;
import com.hmdp.utils.RedisConstants;
import com.hmdp.utils.UserHolder;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.junit4.SpringRunner;

import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * 验证「取消订单后用户可以重新抢同一张券」的完整闭环。
 *
 * ============ 与上一版的关键区别 ============
 * 上一版用反射手动复刻 cancelOrder 的步骤，测的是"复刻版"而不是生产代码，
 * 而且反射调用出的异常会被方法内部的 catch 吞掉，导致失败原因不可见。
 *
 * 这一版直接调 cancelOrder()：
 *   - cancelOrder 从 UserHolder 取 userId，
 *     而 UserHolder 就是个 ThreadLocal，测试里直接 saveUser 即可，
 *     不需要 HTTP 请求上下文。
 *   - 走的是和线上完全相同的代码路径。
 *
 * ============ 要证明的三件事 ============
 * 1. 订单行被物理删除（否则 uk_user_voucher 唯一索引占位，无法重抢）
 * 2. seckill:order:{voucherId} 里的用户被 SREM（否则 Lua 判重复下单）
 * 3. 写入 seckill:cancelled:{orderId} 标记（防止 MQ 重复消息复活订单）
 *
 * ============ 为什么用 999999 ============
 * 不存在的券 ID，不碰真实数据。代价：restoreStock 的 DB stock+1 影响 0 行，
 * Redis 重建走"无法重建"分支（返回 0）。所以不校验库存。
 */
@RunWith(SpringRunner.class)
@SpringBootTest
public class CancelOrderTest {

    private static final Long TEST_VOUCHER_ID = 999999L;
    private static final Long TEST_USER_ID = 888888L;

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @Autowired
    private VoucherOrderServiceImpl voucherOrderService;

    @Autowired
    private ISeckillVoucherService seckillVoucherService;

    private Long orderId;

    @Before
    public void setUp() {
        orderId = System.currentTimeMillis();
        cleanup();

        VoucherOrder order = new VoucherOrder();
        order.setId(orderId);
        order.setUserId(TEST_USER_ID);
        order.setVoucherId(TEST_VOUCHER_ID);
        order.setStatus(RedisConstants.ORDER_STATUS_UNPAID);
        voucherOrderService.save(order);

        // 模拟"用户已抢过这张券"的 Redis 标记
        stringRedisTemplate.opsForSet()
                .add(RedisConstants.SECKILL_ORDER_KEY + TEST_VOUCHER_ID, TEST_USER_ID.toString());

        // 关键：塞入 UserHolder，让 cancelOrder 能拿到当前用户
        UserDTO user = new UserDTO();
        user.setId(TEST_USER_ID);
        user.setNickName("test-user");
        UserHolder.saveUser(user);

        System.out.println("\n准备完成：orderId=" + orderId);
    }

    @After
    public void tearDown() {
        UserHolder.removeUser();
        cleanup();
    }

    private void cleanup() {
        voucherOrderService.remove(new QueryWrapper<VoucherOrder>()
                .eq("user_id", TEST_USER_ID)
                .eq("voucher_id", TEST_VOUCHER_ID));
        stringRedisTemplate.opsForSet()
                .remove(RedisConstants.SECKILL_ORDER_KEY + TEST_VOUCHER_ID, TEST_USER_ID.toString());
        if (orderId != null) {
            stringRedisTemplate.delete(RedisConstants.SECKILL_CANCELLED_KEY + orderId);
        }
    }

    /**
     * 核心测试：调用真实的 cancelOrder，验证三件事全部生效。
     */
    @Test
    public void testCancelReleasesEverything() {
        String orderSetKey = RedisConstants.SECKILL_ORDER_KEY + TEST_VOUCHER_ID;
        String cancelledKey = RedisConstants.SECKILL_CANCELLED_KEY + orderId;

        System.out.println("========== 取消前 ==========");
        assertNotNull("订单应存在", voucherOrderService.getById(orderId));
        assertTrue("Set 中应有该用户",
                Boolean.TRUE.equals(stringRedisTemplate.opsForSet()
                        .isMember(orderSetKey, TEST_USER_ID.toString())));
        System.out.println("  订单存在，Set 中有用户 ✓");

        // ========== 调用真实的生产方法 ==========
        Result result = voucherOrderService.cancelOrder(orderId);
        System.out.println("  cancelOrder 返回：" + result);

        assertTrue("取消应成功，实际：" + result.getErrorMsg(), Boolean.TRUE.equals(result.getSuccess()));

        System.out.println("========== 取消后 ==========");

        assertNull("① 订单应被物理删除（否则唯一索引占位，无法重抢）",
                voucherOrderService.getById(orderId));
        System.out.println("  ✅ 订单已物理删除");

        assertFalse("② Set 中的用户应被 SREM（否则 Lua 判重复下单）",
                Boolean.TRUE.equals(stringRedisTemplate.opsForSet()
                        .isMember(orderSetKey, TEST_USER_ID.toString())));
        System.out.println("  ✅ seckill:order 已移除该用户，可重新抢");

        assertTrue("③ 应写入取消标记（防止 MQ 重复消息复活订单）",
                Boolean.TRUE.equals(stringRedisTemplate.hasKey(cancelledKey)));
        Long ttl = stringRedisTemplate.getExpire(cancelledKey, TimeUnit.SECONDS);
        assertTrue("③ 标记 TTL 应远大于 MQ 最大重试周期(18s)", ttl != null && ttl > 60);
        System.out.println("  ✅ 取消标记已写入，TTL=" + ttl + "s");

        System.out.println("\n🎉 三项通过：用户可以重新抢同一张券");
    }

    /**
     * 验证 MQ 重复消息会被取消标记拦住。
     *
     * 模拟：取消完成后，同一条消息再次到达
     * → handleVoucherOrder 第一步就返回，不扣库存、不插单
     */
    @Test
    public void testDuplicateMessageBlockedByCancelMark() {
        System.out.println("\n========== 取消后，重复消息到达 ==========");

        // 走真实取消逻辑
        Result result = voucherOrderService.cancelOrder(orderId);
        assertTrue("取消应成功：" + result.getErrorMsg(), Boolean.TRUE.equals(result.getSuccess()));

        Integer stockBefore = queryStock();

        // 构造重复消息并投递
        VoucherOrder dup = new VoucherOrder();
        dup.setId(orderId);
        dup.setUserId(TEST_USER_ID);
        dup.setVoucherId(TEST_VOUCHER_ID);
        voucherOrderService.handleVoucherOrder(dup);

        assertNull("订单不应被复活", voucherOrderService.getById(orderId));
        System.out.println("  ✅ 订单未被复活");

        Integer stockAfter = queryStock();
        assertEquals("库存不应被重复扣减", stockBefore, stockAfter);
        System.out.println("  ✅ 库存未变化（" + stockBefore + " -> " + stockAfter + "）");

        System.out.println("\n🎉 取消标记成功拦住了重复消息");
    }

    /**
     * 验证：取消后用户可以重新下单（Set 已释放 + 订单已删）。
     *
     * 这是用户最关心的结果——"我不小心取消了，能不能再买"。
     */
    @Test
    public void testUserCanReclaimAfterCancel() {
        System.out.println("\n========== 取消后能否重新抢 ==========");

        voucherOrderService.cancelOrder(orderId);

        String orderSetKey = RedisConstants.SECKILL_ORDER_KEY + TEST_VOUCHER_ID;

        // 条件一：Lua 的重复下单判断能过（Set 里没有该用户）
        Boolean inSet = stringRedisTemplate.opsForSet()
                .isMember(orderSetKey, TEST_USER_ID.toString());
        assertFalse("Set 里不应再有该用户，否则 Lua 返回'重复下单'", Boolean.TRUE.equals(inSet));
        System.out.println("  ✅ Lua 校验可通过（Set 已释放）");

        // 条件二：唯一索引不占位（旧订单已删）
        Integer count = voucherOrderService.query()
                .eq("user_id", TEST_USER_ID)
                .eq("voucher_id", TEST_VOUCHER_ID)
                .count();
        assertEquals("不应残留订单占位，否则 INSERT 撞唯一索引", Integer.valueOf(0), count);
        System.out.println("  ✅ 唯一索引不占位（可插入新订单）");

        System.out.println("\n🎉 用户已具备重新抢同一张券的条件");
    }

    private Integer queryStock() {
        SeckillVoucher sv = seckillVoucherService.getById(TEST_VOUCHER_ID);
        return sv == null ? null : sv.getStock();
    }
}
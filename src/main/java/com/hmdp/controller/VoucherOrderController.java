package com.hmdp.controller;

import com.hmdp.annotation.RateLimit;
import com.hmdp.dto.Result;
import com.hmdp.entity.SeckillVoucher;
import com.hmdp.service.ISeckillVoucherService;
import com.hmdp.service.IVoucherOrderService;
import org.springframework.data.redis.core.ReactiveRedisOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;

import static com.hmdp.utils.RedisConstants.SECKILL_STOCK_KEY;

/**
 * <p>
 *  前端控制器
 * </p>
 *
 * @author 虎哥
 * @since 2021-12-22
 */
@RestController
@RequestMapping("/voucher-order")
public class VoucherOrderController {
    @Resource
    private IVoucherOrderService voucherOrderService;
    @Resource
    private ISeckillVoucherService seckillVoucherService;
    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @PostMapping("seckill/{id}")
    @RateLimit(
            name = "seckill",
            limit = 50,        // 窗口内最多 50 次（原设计值）
            window = 120,      // 120 秒窗口
            dimension = {RateLimit.Dimension.USER, RateLimit.Dimension.IP, RateLimit.Dimension.GLOBAL},
            message = "抢券太频繁了，请稍后再试"
    )
    // 压测时不要改这里的数字，改 application.yaml 的 hmdp.rate-limit.enabled: false
    public Result seckillVoucher(@PathVariable("id") Long voucherId) {
        return voucherOrderService.seckillVoucher(voucherId);

    }
    @PostMapping("preheat/{voucherId}")
    public Result preheat(@PathVariable Long voucherId) {
        SeckillVoucher sv = seckillVoucherService.getById(voucherId);
        if (sv == null) return Result.fail("秒杀券不存在");

        stringRedisTemplate.opsForValue()
                .set(SECKILL_STOCK_KEY + voucherId, sv.getStock().toString());
        stringRedisTemplate.delete("seckill:order:" + voucherId);   // 同时清一人一单标记
        return Result.ok("预热完成，库存=" + sv.getStock());
    }

    /** 支付订单 */
    @PostMapping("pay/{id}")
    public Result payOrder(@PathVariable("id") Long orderId) {
        return voucherOrderService.payOrder(orderId);
    }

    /**
     * 【仅用于竞态测试】手动触发一次超时关单扫描。
     * 测试支付与关单并发冲突，用完可删除。
     */



    /** 用户主动取消订单 */
    @PostMapping("cancel/{id}")
    public Result cancelOrder(@PathVariable("id") Long orderId) {
        return voucherOrderService.cancelOrder(orderId);
    }
}
package com.hmdp.task;

import com.hmdp.service.IVoucherOrderService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import javax.annotation.Resource;

/**
 * 未支付订单超时自动关闭定时任务。
 *
 * 实现方式：Spring Task（@Scheduled），单机定时轮询。
 *
 * 选型说明（面试常问）：
 * 1. 为什么不用延迟队列（RabbitMQ TTL + DLX / Redisson DelayQueue）？
 *    延迟队列更精准、无轮询空转，但需要额外维护队列与死信配置；
 *    Spring Task 依赖最少，适合当前规模，是"够用且可控"的选择。
 * 2. 多实例部署时的风险：每个实例都会跑这个任务，同一批订单可能被
 *    多个实例同时扫到。这里靠 update ... WHERE status=未支付 的 CAS
 *    保证只有一次能成功，不会重复回补库存。若要求任务只执行一次，
 *    需引入分布式锁（Redisson）或调度中心（XXL-JOB）。
 * 3. 轮询间隔 1 分钟，配合 15 分钟超时，最坏延迟 16 分钟关单。
 */
@Slf4j
@Component
public class OrderTimeoutTask {

    @Resource
    private IVoucherOrderService voucherOrderService;

    /**
     * fixedDelay：上一次执行结束后再等 1 分钟，避免任务堆积。
     * initialDelay：启动 30 秒后开始，避开应用启动时的预热和连接建立。
     */
    @Scheduled(initialDelay = 30_000, fixedDelay = 60_000)
    public void closeTimeoutOrders() {
        try {
            int closed = voucherOrderService.closeTimeoutOrders();
            if (closed > 0) {
                log.info("[定时关单] 本轮共关闭 {} 笔超时订单", closed);
            }
        } catch (Exception e) {
            // 定时任务绝不能抛异常出去，否则后续轮次可能被中断
            log.error("[定时关单] 执行异常", e);
        }
    }
}
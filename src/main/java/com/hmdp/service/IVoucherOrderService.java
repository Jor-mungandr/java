package com.hmdp.service;

import com.hmdp.dto.Result;
import com.hmdp.entity.VoucherOrder;
import com.baomidou.mybatisplus.extension.service.IService;

/**
 * <p>
 *  服务类
 * </p>
 *
 * @author 虎哥
 * @since 2021-12-22
 */
public interface IVoucherOrderService extends IService<VoucherOrder> {

    Result seckillVoucher(Long voucherId);

    void createVoucherOrder(VoucherOrder voucherOrder);

    void handleVoucherOrder(VoucherOrder voucherOrder);

    /**
     * 支付订单：未支付(1) → 已支付(2)。
     * 使用状态 CAS 更新，天然防并发重复支付。
     */
    Result payOrder(Long orderId);

    /**
     * 取消订单：未支付(1) → 已取消(4)，并回补库存。
     * 已支付的订单不允许取消（后续退款是另一条流程）。
     */
    Result cancelOrder(Long orderId);

    /**
     * 关闭超时未支付订单（定时任务调用）。
     *
     * @return 本次关闭的订单数量
     */
    int closeTimeoutOrders();
}

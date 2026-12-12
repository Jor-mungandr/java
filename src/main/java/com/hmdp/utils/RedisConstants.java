package com.hmdp.utils;

public class RedisConstants {
    public static final String LOGIN_CODE_KEY = "login:code:";
    public static final Long LOGIN_CODE_TTL = 2L;
    public static final String LOGIN_USER_KEY = "login:token:";
    public static final Long LOGIN_USER_TTL = 36000L;

    public static final Long CACHE_NULL_TTL = 2L;

    public static final Long CACHE_SHOP_TTL = 30L;
    public static final String CACHE_SHOP_KEY = "cache:shop:";

    /** 商户 ID 布隆过滤器（Redisson RBloomFilter 的 key） */
    public static final String BLOOM_SHOP_FILTER = "bloom:shop";
    public static final long BLOOM_SHOP_EXPECTED_INSERTIONS = 10_000L;
    public static final double BLOOM_SHOP_FALSE_PROBABILITY = 0.01;

    public static final String CACHE_SHOP_TYPE_KEY = "cache:shop:type";
    public static final Long CACHE_SHOP_TYPE_TTL = 30L;

    public static final String CACHE_VOUCHER_KEY = "cache:voucher:";
    public static final Long CACHE_VOUCHER_TTL = 30L;

    public static final String LOCK_SHOP_KEY = "lock:shop:";
    public static final Long LOCK_SHOP_TTL = 10L;

    public static final String SECKILL_STOCK_KEY = "seckill:stock:";
    /** 已下单用户集合，与 seckill.lua 里的 orderKey 保持一致 */
    public static final String SECKILL_ORDER_KEY = "seckill:order:";
    /**
     * 已取消/超时关闭的订单标记，key = seckill:cancelled:{orderId}。
     *
     * 用途：取消订单是物理删除，订单行不复存在，导致 handleVoucherOrder
     * 的幂等判断（count user_id+voucher_id）失去依据。若此时同一条 MQ 消息
     * 因重试再次到达，会被误判为新订单，重新扣库存并插入订单行 ——
     * 用户以为取消了，库存却少一件，订单还"复活"了。
     *
     * TTL 覆盖 MQ 最大重试周期（3 次 × 6s ≈ 18s）并留足余量。
     */
    public static final String SECKILL_CANCELLED_KEY = "seckill:cancelled:";
    public static final Long SECKILL_CANCELLED_TTL_MINUTES = 10L;
    public static final String BLOG_LIKED_KEY = "blog:liked:";
    public static final String FEED_KEY = "feed:";
    public static final String SHOP_GEO_KEY = "shop:geo:";
    public static final String USER_SIGN_KEY = "sign:";

    /** 订单状态机：与 tb_voucher_order.status 字段注释保持一致 */
    public static final Integer ORDER_STATUS_UNPAID = 1;    // 未支付
    public static final Integer ORDER_STATUS_PAID = 2;      // 已支付
    public static final Integer ORDER_STATUS_USED = 3;      // 已核销
    public static final Integer ORDER_STATUS_CANCELLED = 4; // 已取消

    /** 未支付订单超时时长（分钟），超时后由定时任务自动关单并回补库存 */
    public static final Long ORDER_PAY_TIMEOUT_MINUTES = 15L;
}
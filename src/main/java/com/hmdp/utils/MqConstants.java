package com.hmdp.utils;

/**
 * RabbitMQ 秒杀链路常量。
 *
 * 链路：hmdianping.direct --(direct.seckill)--> direct.seckill.queue
 * 失败兜底：direct.seckill.queue --(x-dead-letter)--> hmdianping.dlx --> direct.seckill.dead.queue
 */
public class MqConstants {

    /** 秒杀业务主交换机 */
    public static final String SECKILL_EXCHANGE = "hmdianping.direct";

    /** 秒杀业务队列 */
    public static final String SECKILL_QUEUE = "direct.seckill.queue";

    /** 秒杀业务 routing key */
    public static final String SECKILL_ROUTING_KEY = "direct.seckill";

    /** 死信交换机 */
    public static final String DLX_EXCHANGE = "hmdianping.dlx";

    /** 死信队列 */
    public static final String DEAD_LETTER_QUEUE = "direct.seckill.dead.queue";

    /** 死信 routing key */
    public static final String DEAD_LETTER_ROUTING_KEY = "direct.seckill.dead";

    /** 消息头：已重试次数 */
    public static final String HEADER_RETRY_COUNT = "x-retry-count";

    /** 最多重试次数，超过则进入死信队列 */
    public static final int MAX_RETRY_COUNT = 3;

    /** 重试基础延迟（毫秒），第 n 次重试延迟 = n * RETRY_BASE_DELAY_MS（线性退避） */
    public static final long RETRY_BASE_DELAY_MS = 2000L;
}
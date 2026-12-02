package com.hmdp.config;

import com.hmdp.entity.VoucherOrder;
import com.hmdp.service.IVoucherOrderService;
import com.hmdp.utils.MqConstants;
import com.rabbitmq.client.Channel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DuplicateKeyException;

import javax.annotation.Resource;

/**
 * RabbitMQ 秒杀链路配置。
 *
 * ============ 可靠性设计 ============
 * 1. 幂等：消费前查 user_id + voucher_id 是否已存在订单，存在则跳过；
 *    数据库唯一索引 uk_user_voucher 作为最后防线。
 * 2. 重试：处理失败时不立即拒绝，而是带 x-retry-count 头重新投递，
 *    延迟线性递增（2s/4s/6s），最多 3 次。
 * 3. 死信：重试耗尽、消息体非法等「无法处理」的消息，NACK(requeue=false)
 *    后由 Broker 转入死信队列，供人工排查与重放。
 * 4. 确认：手动 ACK，业务成功后才确认，避免处理失败却已删消息。
 *
 * 链路：seckill 生产者 → hmdianping.direct → direct.seckill.queue
 *      失败 → hmdianping.dlx → direct.seckill.dead.queue
 */
@Slf4j
@Configuration
public class RabbitMQConfig {

    @Resource
    private IVoucherOrderService voucherOrderService;

    @Resource
    private MessageConverter messageConverter;

    @Resource
    private RabbitTemplate rabbitTemplate;

    // ==================== 队列声明 ====================

    /** 死信交换机：专门接收处理失败的消息 */
    @Bean
    public DirectExchange dlxExchange() {
        return new DirectExchange(MqConstants.DLX_EXCHANGE);
    }

    /** 死信队列：人工排查、修复后重放入主队列 */
    @Bean
    public Queue deadLetterQueue() {
        return QueueBuilder.durable(MqConstants.DEAD_LETTER_QUEUE).build();
    }

    @Bean
    public Binding deadLetterBinding() {
        return BindingBuilder.bind(deadLetterQueue())
                .to(dlxExchange())
                .with(MqConstants.DEAD_LETTER_ROUTING_KEY);
    }

    /**
     * 秒杀主队列，绑定死信交换机。
     * 消息被 NACK(requeue=false) 或 TTL 过期时，Broker 自动转发到 DLX。
     */
    @Bean
    public Queue seckillQueue() {
        return QueueBuilder.durable(MqConstants.SECKILL_QUEUE)
                .withArgument("x-dead-letter-exchange", MqConstants.DLX_EXCHANGE)
                .withArgument("x-dead-letter-routing-key", MqConstants.DEAD_LETTER_ROUTING_KEY)
                .build();
    }

    @Bean
    public DirectExchange seckillExchange() {
        return new DirectExchange(MqConstants.SECKILL_EXCHANGE);
    }

    @Bean
    public Binding seckillBinding() {
        return BindingBuilder.bind(seckillQueue())
                .to(seckillExchange())
                .with(MqConstants.SECKILL_ROUTING_KEY);
    }

    @Bean
    public MessageConverter messageConverter() {
        return new Jackson2JsonMessageConverter();
    }

    // ==================== 消费者 ====================

    @org.springframework.amqp.rabbit.annotation.RabbitListener(queues = MqConstants.SECKILL_QUEUE)
    public void receiveMessage(Message message, Channel channel) throws Exception {
        long deliveryTag = message.getMessageProperties().getDeliveryTag();

        VoucherOrder voucherOrder;
        try {
            Object obj = messageConverter.fromMessage(message);

            if (obj instanceof VoucherOrder) {
                voucherOrder = (VoucherOrder) obj;

            } else if (obj instanceof java.util.Map) {
                // 兼容场景：消息由管理台手工投递、或由其他未配置
                // Jackson2JsonMessageConverter 的服务发出时，缺少 __TypeId__ 头，
                // converter 无法得知目标类型，只会反序列化成 LinkedHashMap。
                // 这里显式转成 VoucherOrder，避免这类消息被误判为非法丢弃。
                @SuppressWarnings("unchecked")
                java.util.Map<String, Object> map = (java.util.Map<String, Object>) obj;
                voucherOrder = cn.hutool.core.bean.BeanUtil.fillBeanWithMap(
                        map, new VoucherOrder(), false);
                log.warn("===消息体为 Map，已手动转换为 VoucherOrder, orderId={}",
                        voucherOrder.getId());

            } else {
                // 真正的非法消息（null / 标量 / 数组等）：永远无法处理成功，直接进死信
                log.error("===消息体类型非法，转入死信, 实际类型={}",
                        obj == null ? "null" : obj.getClass().getName());
                channel.basicNack(deliveryTag, false, false);
                return;
            }

            if (voucherOrder.getId() == null || voucherOrder.getUserId() == null
                    || voucherOrder.getVoucherId() == null) {
                log.error("===消息体缺少必要字段(id/userId/voucherId)，转入死信, body={}", voucherOrder);
                channel.basicNack(deliveryTag, false, false);
                return;
            }
        } catch (Exception e) {
            // 反序列化失败：同样无法处理，进死信
            log.error("===消息反序列化失败，转入死信, deliveryTag={}", deliveryTag, e);
            channel.basicNack(deliveryTag, false, false);
            return;
        }

        try {
            voucherOrderService.handleVoucherOrder(voucherOrder);
            channel.basicAck(deliveryTag, false);
            log.info("===消费成功并ACK, orderId={}", voucherOrder.getId());

        } catch (DuplicateKeyException e) {
            // 唯一索引冲突 = 这条订单已经被处理过了（并发导致的重复消息）
            // 属于「幂等成功」，绝不能当失败重试，否则会白白重试 3 次再进死信
            log.warn("===重复消息，幂等跳过并ACK, orderId={}", voucherOrder.getId());
            channel.basicAck(deliveryTag, false);

        } catch (Exception e) {
            log.error("===消费异常, orderId={}, deliveryTag={}", voucherOrder.getId(), deliveryTag, e);
            retryOrDeadLetter(message, channel, deliveryTag, voucherOrder, e);
        }
    }

    /**
     * 应用内重试：带重试计数头重新投递到主队列，延迟线性递增。
     * 超过最大次数则 NACK，由 Broker 转入死信队列。
     */
    private void retryOrDeadLetter(Message message, Channel channel, long deliveryTag,
                                   VoucherOrder voucherOrder, Exception cause) throws Exception {
        Integer retryCount = message.getMessageProperties().getHeader(MqConstants.HEADER_RETRY_COUNT);
        int current = retryCount == null ? 0 : retryCount;

        if (current >= MqConstants.MAX_RETRY_COUNT) {
            log.error("===重试次数已达上限({})，转入死信队列, orderId={}",
                    MqConstants.MAX_RETRY_COUNT, voucherOrder.getId(), cause);
            channel.basicNack(deliveryTag, false, false);
            return;
        }

        int next = current + 1;
        long delayMs = next * MqConstants.RETRY_BASE_DELAY_MS;

        // 先把当前消息 ACK 掉，再异步投递重试消息，避免频繁重入队列造成风暴
        channel.basicAck(deliveryTag, false);

        // 用独立线程延迟投递，避免阻塞消费线程
        new Thread(() -> {
            try {
                Thread.sleep(delayMs);
                rabbitTemplate.convertAndSend(
                        MqConstants.SECKILL_EXCHANGE,
                        MqConstants.SECKILL_ROUTING_KEY,
                        voucherOrder,
                        msg -> {
                            msg.getMessageProperties()
                                    .setHeader(MqConstants.HEADER_RETRY_COUNT, next);
                            return msg;
                        });
                log.info("===第 {} 次重试已投递, orderId={}, 延迟 {}ms",
                        next, voucherOrder.getId(), delayMs);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                log.error("===重试投递被中断, orderId={}", voucherOrder.getId(), ie);
            } catch (Exception ex) {
                log.error("===重试投递失败, orderId={}", voucherOrder.getId(), ex);
            }
        }, "mq-retry-" + voucherOrder.getId()).start();
    }
}
package com.hmdp.service.impl;

import cn.hutool.core.bean.BeanUtil;
import com.hmdp.dto.Result;
import com.hmdp.entity.SeckillVoucher;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.mapper.VoucherOrderMapper;
import com.hmdp.service.ISeckillVoucherService;
import com.hmdp.service.IVoucherOrderService;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.utils.RedisIdWorker;
import com.hmdp.utils.UserHolder;
import com.hmdp.utils.MqConstants;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RAtomicDouble;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.aop.framework.AopContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.connection.stream.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.PostConstruct;
import javax.annotation.Resource;
import javax.print.DocFlavor;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

import static com.hmdp.utils.RedisConstants.*;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * <p>
 *  服务实现类
 * </p>
 *
 * @author 虎哥
 * @since 2021-12-22
 */
@Slf4j
@Service
public class VoucherOrderServiceImpl extends ServiceImpl<VoucherOrderMapper, VoucherOrder> implements IVoucherOrderService {


    @Resource
    private RedisIdWorker redisIdWorker;
    @Resource
    private ISeckillVoucherService seckillVoucherService;
    @Resource
    private StringRedisTemplate stringRedisTemplate;
    @Resource
    private RedissonClient redissonClient;
    @Resource
    private RabbitTemplate rabbitTemplate;
    private static final DefaultRedisScript<Long> SECKILL_SCRIPT ;
    static {
        SECKILL_SCRIPT = new DefaultRedisScript<>();
        SECKILL_SCRIPT.setLocation(new ClassPathResource("mapper/seckill.lua"));
        SECKILL_SCRIPT.setResultType(Long.class);
    }

    /** 回补库存脚本：仅当 key 存在时才 INCRBY，防止 INCR 凭空造出库存 */
    private static final DefaultRedisScript<Long> RESTORE_STOCK_SCRIPT;
    static {
        RESTORE_STOCK_SCRIPT = new DefaultRedisScript<>();
        RESTORE_STOCK_SCRIPT.setLocation(new ClassPathResource("lua/restore_stock.lua"));
        RESTORE_STOCK_SCRIPT.setResultType(Long.class);
    }
  //  private BlockingQueue<VoucherOrder> orderTasks = new ArrayBlockingQueue<>(1024*1024);
//    private static final ExecutorService SECKILL_ORDER_EXECUTOR = Executors.newSingleThreadExecutor();
//    @PostConstruct
//    private void init(){
//        SECKILL_ORDER_EXECUTOR.submit(new VoucherOrderHandler());
//    }

 //   private BlockingQueue<VoucherOrder> orderTasks = new ArrayBlockingQueue<>(1024*1024);
//
//    private class VoucherOrderHandler implements Runnable{
//        String queueName = "stream.orders";
//        @Override
//        public void run() {
//            while(true){
//
//                try {
//                    //1.获取消息队列订单
//                    List<MapRecord<String, Object, Object>> list = stringRedisTemplate.opsForStream().read(
//                            Consumer.from("g1", "c1"),
//                            StreamReadOptions.empty().count(1).block(Duration.ofSeconds(2)),
//                            StreamOffset.create(queueName, ReadOffset.lastConsumed())
//                    );
//                    //判断消息获取是否成功
//                    if (list == null || list.isEmpty()) {
//                        continue;
//                        //2.1获取失败，没有消息，下一次循环
//                    }
//                    //2.1.2解析消息中的订单
//                    MapRecord<String, Object, Object> record = list.get(0);
//                    Map<Object, Object> values = record.getValue();
//                    VoucherOrder voucherOrder = BeanUtil.fillBeanWithMap(values, new VoucherOrder(), true);
//                    //2.2有消息，可以下单
//                    handleVoucherOrder(voucherOrder);
//                    //2.3ACK确认
//                    stringRedisTemplate.opsForStream().acknowledge(queueName,"g1",record.getId());
//                    //2.创建
//
//
//                } catch (Exception e) {
//                    log.error("处理订单异常",e);
//                    handerPendingList();
//
//                }
//
//
//            }
//        }
//
//        private void handerPendingList() {
//
//            while(true){
//
//                try {
//                    //1.获取pendinglist订单
//                    List<MapRecord<String, Object, Object>> list = stringRedisTemplate.opsForStream().read(
//                            Consumer.from("g1", "c1"),
//                            StreamReadOptions.empty().count(1),
//                            StreamOffset.create(queueName, ReadOffset.from("0"))
//                    );
//                    //判断消息获取是否成功
//                    if (list == null || list.isEmpty()) {
//                        break;
//                        //2.1获取失败，没有消息，结束循环
//                    }
//                    //2.1.2解析消息中的订单
//                    MapRecord<String, Object, Object> record = list.get(0);
//                    Map<Object, Object> values = record.getValue();
//                    VoucherOrder voucherOrder = BeanUtil.fillBeanWithMap(values, new VoucherOrder(), true);
//                    //2.2有消息，可以下单
//                    handleVoucherOrder(voucherOrder);
//                    //2.3ACK确认
//                    stringRedisTemplate.opsForStream().acknowledge(queueName,"g1",record.getId());
//                    //2.创建
//
//
//                } catch (Exception e) {
//                    log.error("处理pendinglist异常",e);
//                    try {
//                        Thread.sleep(20);
//                    } catch (InterruptedException ex) {
//                        throw new RuntimeException(ex);
//                    }
//
//
//                }
//
//
//            }
//        }
//    }

//
//    private BlockingQueue<VoucherOrder> orderTasks = new ArrayBlockingQueue<>(1024*1024);
//
//    private class VoucherOrderHandler implements Runnable{
//
//        @Override
//        public void run() {
//            while(true){
//                //1.获取队列订单
//                try {
//                    VoucherOrder voucherOrder = orderTasks.take();
//                    //2.创建
//
//                    handleVoucherOrder(voucherOrder);
//                } catch (Exception e) {
//                    log.error("处理订单异常",e);
//                }
//
//
//            }
//        }
//    }

    @Transactional
    public void handleVoucherOrder(VoucherOrder voucherOrder) {
        //0. 已取消标记判断（必须在业务幂等判断之前）。
        //   取消/超时关单是物理删除，订单行已不存在，下面的 count 查不到任何东西，
        //   会把重复投递的消息误判为新订单，重新扣库存并插入订单行。
        //   结果就是：用户以为取消成功，库存却少一件，订单还"复活"了。
        //   取消时写一个短 TTL 标记覆盖 MQ 最大重试周期，在这里拦下。
        if (Boolean.TRUE.equals(
                stringRedisTemplate.hasKey(SECKILL_CANCELLED_KEY + voucherOrder.getId()))) {
            log.warn("===订单已取消，跳过重复消息，不扣库存不插入, orderId={}, userId={}, voucherId={}",
                    voucherOrder.getId(), voucherOrder.getUserId(), voucherOrder.getVoucherId());
            return;
        }

        //1. 幂等判断：该用户是否已持有这张券的订单。
        //   重复消息（MQ at-least-once 语义下的正常现象）在这里被拦下，
        //   直接返回不扣库存、不插入，消费者随后会 ACK。
        Integer exist = query()
                .eq("user_id", voucherOrder.getUserId())
                .eq("voucher_id", voucherOrder.getVoucherId())
                .count();
        if (exist != null && exist > 0) {
            log.info("===订单已存在，幂等跳过, orderId={}, userId={}, voucherId={}",
                    voucherOrder.getId(), voucherOrder.getUserId(), voucherOrder.getVoucherId());
            return;
        }

        //2. 扣减库存（带 stock>0 条件，防超卖）
        boolean success = seckillVoucherService.update()
                .setSql("stock=stock-1")
                .eq("voucher_id", voucherOrder.getVoucherId())
                .gt("stock", 0)
                .update();
        if (!success) {
            // 抛异常而不是静默返回：让消费者走重试/死信流程。
            // 静默返回会被 ACK，消息直接丢失，用户有 orderId 却永远查不到订单。
            throw new IllegalStateException(
                    "库存不足，订单未创建, orderId=" + voucherOrder.getId()
                            + ", voucherId=" + voucherOrder.getVoucherId());
        }

        //3. 创建订单。create_time 交给数据库 DEFAULT CURRENT_TIMESTAMP 写入，
        //   与定时关单任务的 NOW() 同源，避免应用时钟与库时钟不一致导致误判超时。
        //   status 同理走表默认值 1（未支付）。
        //   并发下若仍插入重复，唯一索引 uk_user_voucher 会抛 DuplicateKeyException，
        //   由消费者识别为「幂等成功」并 ACK。
        save(voucherOrder);
    }
    private IVoucherOrderService proxy;

    // ==================== 支付 / 取消 / 超时关单 ====================

    /**
     * 支付订单。
     *
     * 乐观锁实现：用 status 字段做 CAS（WHERE status = 未支付），
     * 只有真正把 1 改成 2 的那次更新才算成功。并发重复支付时，
     * 第二次 update 影响行数为 0，直接返回失败，无需加分布式锁。
     */
    @Override
    public Result payOrder(Long orderId) {
        // 数据归属校验：只能支付自己的订单。
        // 登录鉴权（LoginInterceptor）只验证「你是谁」，不验证「这单是不是你的」，
        // 所以这里必须显式带上 user_id 条件，避免越权操作他人订单。
        // 该条件与 status CAS 合并成一条 SQL，不影响原子性。
        Long currentUserId = UserHolder.getUser() == null ? null : UserHolder.getUser().getId();
        if (currentUserId == null) {
            return Result.fail("请先登录");
        }

        boolean updated = update()
                .set("status", ORDER_STATUS_PAID)
                .set("pay_time", LocalDateTime.now())
                .eq("id", orderId)
                .eq("user_id", currentUserId)        // ← 归属校验
                .eq("status", ORDER_STATUS_UNPAID)   // ← 状态 CAS
                .update();
        if (!updated) {
            // 不区分「订单不存在」「不是你的」「状态已变更」，统一提示，
            // 避免通过错误信息探测他人订单是否存在
            return Result.fail("订单不存在或状态已变更（可能已支付/已取消）");
        }
        log.info("[支付] 订单支付成功, orderId={}, userId={}", orderId, currentUserId);
        return Result.ok();
    }

    /**
     * 用户主动取消订单：未支付 → 物理删除，回补库存，并释放「一人一单」标记。
     *
     * ============ 为什么是物理删除而不是改成 status=4 ============
     * 两个原因：
     *
     * 1. 唯一索引 uk_user_voucher (user_id, voucher_id) 不看状态。
     *    如果只改 status=4 保留订单行，用户重新抢券时插入会撞唯一索引，
     *    抛 DuplicateKeyException，MQ 重试 3 次后进死信，
     *    用户拿到 orderId 却永远查不到订单 —— 比不让重抢更糟。
     *
     * 2. 一人一单标记 seckill:order:{voucherId} 里的成员不会被 restoreStock 清掉，
     *    不 SREM 的话用户重新抢会被 Lua 判为「重复下单」。
     *
     * 所以「改状态」这条路走不通，必须物理删除 + SREM。
     *
     * ============ 代价（已与需求方确认）============
     * 取消的订单不留痕，用户查不到自己的取消记录。
     * 如果要保留历史，需要另建归档表，不在此次范围内。
     *
     * ============ 并发安全 ============
     * DELETE 同样带 status=UNPAID 条件（CAS），
     * 保证并发下只有一次删除生效，且绝不会删掉已支付的订单。
     *
     * ============ 事务边界说明 ============
     * 这里的 Redis 操作（写标记、SREM、补库存）不参与 @Transactional 事务。
     * 当前实现下 remove() 之后没有任何可能抛异常的 DB 操作，
     * 所以事务不会回滚，Redis 与 DB 不会出现"DB 回滚了但 Redis 已改"的情况。
     * 若将来在 remove() 之后增加 DB 写操作，需要重新考虑这个顺序。
     */
    @Override
    @Transactional
    public Result cancelOrder(Long orderId) {
        Long currentUserId = UserHolder.getUser() == null ? null : UserHolder.getUser().getId();
        if (currentUserId == null) {
            return Result.fail("请先登录");
        }

        VoucherOrder order = getById(orderId);
        if (order == null) {
            return Result.fail("订单不存在");
        }
        // 归属校验：不能取消别人的订单
        if (!currentUserId.equals(order.getUserId())) {
            log.warn("[取消] 越权访问, orderId={}, 当前用户={}, 订单所属={}",
                    orderId, currentUserId, order.getUserId());
            return Result.fail("订单不存在");
        }
        // 已支付的订单不允许取消（退款是另一条流程）
        if (!ORDER_STATUS_UNPAID.equals(order.getStatus())) {
            return Result.fail("订单状态不允许取消（可能已支付）");
        }

        Long voucherId = order.getVoucherId();

        // 1. CAS 删除：带 status=UNPAID 条件，并发下只有一次生效
        boolean removed = remove(new QueryWrapper<VoucherOrder>()
                .eq("id", orderId)
                .eq("user_id", currentUserId)
                .eq("status", ORDER_STATUS_UNPAID));
        if (!removed) {
            // 查询与实际删除之间被其他操作抢先（已支付/已取消）
            return Result.fail("订单状态不允许取消（可能已支付）");
        }

        // 2. 立即标记已取消（删完马上写，把 MQ 重复消息的窗口压到最小）
        markOrderCancelled(orderId);

        // 3. 释放一人一单标记，让用户可以重新抢同一张券
        releaseSeckillOrderMark(voucherId, currentUserId);

        // 4. 回补库存（DB + Redis）
        restoreStock(voucherId);

        log.info("[取消] 订单已删除并回补库存, orderId={}, userId={}, voucherId={}",
                orderId, currentUserId, voucherId);
        return Result.ok();
    }

    /**
     * 从 seckill:order:{voucherId} 移除用户标记，允许其重新下单。
     *
     * 顺序上放在 restoreStock 之前：先让用户有资格抢，再补库存。
     * 反过来也行（两者不在同一事务里），但先放资格更符合语义。
     * 失败只记日志，不回滚删除 —— 订单已经删了，
     * 若 SREM 失败会导致用户无法重抢，需要人工在 Redis 里补 SREM。
     */
    private void releaseSeckillOrderMark(Long voucherId, Long userId) {
        if (voucherId == null || userId == null) {
            return;
        }
        try {
            stringRedisTemplate.opsForSet()
                    .remove(SECKILL_ORDER_KEY + voucherId, userId.toString());
        } catch (Exception e) {
            log.error("[取消] 释放一人一单标记失败，用户暂时无法重抢，"
                    + "需人工 SREM seckill:order:{} {}。cause={}",
                    voucherId, userId, e.getMessage(), e);
        }
    }

    /**
     * 标记订单已取消/已关闭，供 MQ 消费端幂等判断使用。
     *
     * 必须写在物理删除之后调用（或同一事务内），且 TTL 要覆盖
     * MQ 的最大重试周期，否则重试消息会在标记过期后"复活"订单。
     * 失败只记日志：最坏情况是丢掉这层保护，回到"订单可能复活"的老问题，
     * 但不应该因此让整个取消操作失败（用户已经成功取消了）。
     */
    private void markOrderCancelled(Long orderId) {
        if (orderId == null) {
            return;
        }
        try {
            stringRedisTemplate.opsForValue().set(
                    SECKILL_CANCELLED_KEY + orderId,
                    "1",
                    SECKILL_CANCELLED_TTL_MINUTES,
                    TimeUnit.MINUTES);
        } catch (Exception e) {
            log.error("[取消] 写入已取消标记失败，重复消息可能导致订单复活, orderId={}", orderId, e);
        }
    }

    /**
     * 定时任务调用：关闭超时未支付订单。
     *
     * 逐单处理而不是批量 UPDATE，是为了在每单成功关单后立即回补库存、
     * 且单条失败不影响其他订单。单量小（黑马点评场景）完全够用；
     * 若订单量很大，应改为分批拉取 + 批量处理。
     */
    @Override
    public int closeTimeoutOrders() {
        // 时间比较完全交给 MySQL，不用 Java 的 LocalDateTime.now()。
        // 原因：create_time 由数据库写入、若再拿应用进程的时钟去比较，
        // 两者时区不一致（如容器 UTC vs 应用 UTC+8）会把刚下的单误判为超时。
        // 用 NOW() 与 create_time 同源比较，从根上消除这个问题。
        List<VoucherOrder> timeoutOrders = query()
                .eq("status", ORDER_STATUS_UNPAID)
                .apply("create_time < DATE_SUB(NOW(), INTERVAL {0} MINUTE)", ORDER_PAY_TIMEOUT_MINUTES)
                .last("LIMIT 200")   // 单次最多处理 200 单，避免长事务
                .list();
        if (timeoutOrders.isEmpty()) {
            return 0;
        }

        int closed = 0;
        for (VoucherOrder order : timeoutOrders) {
            // CAS 删除：带 status=UNPAID 条件，防止查询与删除之间用户刚好支付成功。
            // 与 cancelOrder 保持一致 —— 物理删除 + 释放一人一单标记，
            // 否则用户超时后就永远无法再抢同一张券（唯一索引占位 + Set 未清）。
            boolean removed = remove(new QueryWrapper<VoucherOrder>()
                    .eq("id", order.getId())
                    .eq("status", ORDER_STATUS_UNPAID));
            if (removed) {
                // 先标记已取消，再释放标记与补库存
                markOrderCancelled(order.getId());
                // 超时关单同样释放标记，语义与主动取消一致
                releaseSeckillOrderMark(order.getVoucherId(), order.getUserId());
                restoreStock(order.getVoucherId());
                closed++;
                log.info("[定时关单] 订单超时已删除并回补库存, orderId={}, userId={}, voucherId={}, createTime={}",
                        order.getId(), order.getUserId(), order.getVoucherId(), order.getCreateTime());
            }
        }
        return closed;
    }

    /**
     * 回补库存：DB 库存 +1，同时 Redis 预扣库存 +1。
     *
     * 两者都要补，否则会出现「DB 有库存但 Redis 显示已抢光」的不一致。
     *
     * ============ Redis 侧为什么用 Lua 而不是 INCR ============
     * INCR 在 key 不存在时会先置 0 再加 1，凭空造出一个「库存=1」的 key。
     *
     * 危害不是超卖 —— DB 的 gt("stock",0) 保证库存不会减成负数。
     * 真正的危害是「静默少卖」：设 key 丢失时 DB 库存为 D0，
     * 此后恒有 R = D - D0。只要 D0 > 0，Redis 就长期少报库存，
     * 那些真实库存永远卖不出去，直到应用重启从 DB 重新预热。
     * 而且全程无报错，故障被完全掩盖；D0 == 0 时更是 R == D 看似正常。
     *
     * ============ 自愈策略 ============
     * key 不存在说明 Redis 状态已丢失，DB 是权威数据源，直接重建：
     *   - 不存在 → 用 DB 当前库存 SET 重建，脚本返回 -1
     *   - 存在   → INCRBY 正常回补，脚本返回 1
     * 调用顺序必须是「先 DB +1，再取 DB 最新值传给脚本」，
     * 这样重建出来的值才与 DB 一致。
     */
    private void restoreStock(Long voucherId) {
        if (voucherId == null) {
            return;
        }
        // 1. DB 库存 +1
        seckillVoucherService.update()
                .setSql("stock = stock + 1")
                .eq("voucher_id", voucherId)
                .update();

        // 2. 取 DB 最新库存，作为 Redis 重建的兜底值
        Long dbStock = null;
        try {
            SeckillVoucher sv = seckillVoucherService.getById(voucherId);
            if (sv != null && sv.getStock() != null) {
                dbStock = sv.getStock().longValue();
            }
        } catch (Exception e) {
            log.warn("[回补库存] 查询 DB 库存失败，Redis 将无法重建, voucherId={}", voucherId, e);
        }

        // 3. 执行脚本：key 在则 +1，key 不在则用 DB 值重建（自愈）
        try {
            Long result = stringRedisTemplate.execute(
                    RESTORE_STOCK_SCRIPT,
                    Collections.singletonList(SECKILL_STOCK_KEY + voucherId),
                    "1",
                    dbStock == null ? "" : dbStock.toString());

            if (result != null && result == -1L) {
                // 自愈发生：说明 Redis 库存 key 曾经丢失
                log.warn("[回补库存] Redis 库存 key 缺失，已按 DB 库存重建。"
                                + "voucherId={}, 重建值={}", voucherId, dbStock);
            } else if (result == null || result == 0L) {
                // 无法重建，保持缺失，让 seckill.lua 立即报错而不是继续少卖
                log.error("[回补库存] Redis 库存 key 缺失且无法从 DB 重建，"
                        + "秒杀接口将报错直到人工介入。voucherId={}", voucherId);
            }
        } catch (Exception e) {
            log.error("[回补库存] Redis 库存回补失败, voucherId={}", voucherId, e);
        }
    }

    @Override
    public Result seckillVoucher(Long voucherId) {

        Long userId = UserHolder.getUser().getId();
        //订单id
        long orderId = redisIdWorker.nextId("order");

        //1.执行lua
        Long result = stringRedisTemplate.execute(SECKILL_SCRIPT, Collections.emptyList(), voucherId.toString(), userId.toString());

        //2.判断结果是否为0
        int r = result.intValue();
        //2.1不为0，没有购买资格
        if (r!=0) {
            return Result.fail(r==1?"库存不足":"重复下单");
        }

        //有购买资格，订单消息存入消息队列
        VoucherOrder voucherorder = new VoucherOrder();
        //存订单数据
        voucherorder.setId(orderId);
        voucherorder.setUserId(userId);
        voucherorder.setVoucherId(voucherId);
        //存入队列
        rabbitTemplate.convertAndSend(MqConstants.SECKILL_EXCHANGE, MqConstants.SECKILL_ROUTING_KEY, voucherorder);
        log.info("===消息已发送到RabbitMQ, orderId={}, voucherId={}, userId={}", orderId, voucherId, userId);


       // proxy = (IVoucherOrderService)AopContext.currentProxy();
        //3.返回订单id

        return Result.ok(orderId);
    }


//    @Override
//    public Result seckillVoucher(Long voucherId) {
//
//        Long userId = UserHolder.getUser().getId();
//
//        //1.执行lua
//        Long result = stringRedisTemplate.execute(SECKILL_SCRIPT, Collections.emptyList(), voucherId.toString(), userId.toString());
//
//        //2.判断结果是否为0
//        int r = result.intValue();
//        //2.1不为0，没有购买资格
//        if (r!=0) {
//            return Result.fail(r==1?"库存不足":"重复下单");
//        }
//        //2.2为0，有购买资格，下单信息保存到阻塞队列
//        ///6.创建订单
//        VoucherOrder voucherOrder = new VoucherOrder();
//        //订单id
//        long orderId = redisIdWorker.nextId("order");
//        voucherOrder.setId(orderId);
//
//        //用户id
//        voucherOrder.setUserId(userId);
//        //优惠券id
//        voucherOrder.setVoucherId(voucherId);
//        //创建阻塞队列
//        orderTasks.add(voucherOrder);
//        //获取代理对象
//        proxy = (IVoucherOrderService)AopContext.currentProxy();
//        //3.返回订单id
//
//        return Result.ok(orderId);
//    }
        //    @Override
//
//    public Result seckillVoucher(Long voucherId) {
//
//        //1.查询
//        SeckillVoucher voucher = seckillVoucherService.getById(voucherId);
//        //2.判断秒杀是否开始
//        if (voucher.getBeginTime().isAfter(LocalDateTime.now())) {
//            return Result.fail("尚未开始");
//        }
//        //3.判断秒杀是否结束
//        if (voucher.getEndTime().isBefore(LocalDateTime.now())) {
//            return Result.fail("秒杀已经结束");
//        }
//
//        //4.判断库存是否充足
//        if (voucher.getStock() < 1) {
//            return Result.fail("库存不足");
//        }
//
//        Long userId = UserHolder.getUser().getId();
//        //1.创建锁
//        //SimpleRedisLock simpleRedisLock = new SimpleRedisLock("order:" + userId, stringRedisTemplate);
//        RLock lock = redissonClient.getLock("lock:order:" + userId);
//
//        //获取锁
//        boolean isLock = lock.tryLock();
//        if (!isLock) {
//            return Result.fail("一人只允许一单");
//        }
//
//        //获取代理对象
//        try {
//            IVoucherOrderService proxy = (IVoucherOrderService)AopContext.currentProxy();
//            return proxy.createVoucherOrder(voucherId);
//        }finally {
//            lock.unlock();
//        }
//
//
//    }
//
    @Transactional
    public void createVoucherOrder(VoucherOrder voucherOrder) {
        //6.一人一单子
        Long userId = voucherOrder.getUserId();
            //6.1查询订单
        Integer count = query().eq("user_id", userId).eq("voucher_id", voucherOrder.getVoucherId()).count();
        //6.2判断是否存在
        if (count > 0) {
            log.error("不允许重复购买");
            return ;
        }
        //5.扣减库存
        boolean success = seckillVoucherService.update()
                .setSql("stock = stock - 1")
                .eq("voucher_id", voucherOrder.getVoucherId()).gt("stock", 0)
                .update();
        if (!success) {
            log.error("库存不足");
            return;
        }

        save(voucherOrder);



    }
}
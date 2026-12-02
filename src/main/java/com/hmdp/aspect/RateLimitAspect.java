package com.hmdp.aspect;

import com.hmdp.annotation.RateLimit;
import com.hmdp.dto.Result;
import com.hmdp.utils.UserHolder;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import javax.annotation.Resource;
import javax.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 滑动窗口限流切面。
 *
 * 在标注了 @RateLimit 的方法执行前拦截，按维度逐一校验，
 * 任一维度超限即直接返回，不进入业务逻辑。
 *
 * 为什么在业务前拦截：被拒绝的请求不应消耗 Redis 库存扣减、
 * 数据库查询等任何后端资源。限流的价值就在于「在最便宜的地方
 * 挡住最多的请求」。
 */
@Slf4j
@Aspect
@Component
public class RateLimitAspect {

    private static final String KEY_PREFIX = "rate:";

    private static final DefaultRedisScript<Long> RATE_LIMIT_SCRIPT;

    static {
        RATE_LIMIT_SCRIPT = new DefaultRedisScript<>();
        RATE_LIMIT_SCRIPT.setLocation(new ClassPathResource("lua/rate_limit.lua"));
        RATE_LIMIT_SCRIPT.setResultType(Long.class);
    }

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    /**
     * 限流总开关。
     *
     * 默认 true（生产行为不变）。压测时改成 false 可整体跳过限流，
     * 不用去改注解上的 limit 数字 —— 那样很容易忘记改回来，
     * 而且改注解要重新编译，开关只要改 yaml 再重启。
     *
     * 配置：hmdp.rate-limit.enabled
     *
     * ============ 使用边界 ============
     * 只在压「非限流场景」时关掉（缓存对照、秒杀全链路、N+1 分析等）。
     * 验证限流本身时（100 并发原子性）必须开着，否则测的是空跑。
     */
    @Value("${hmdp.rate-limit.enabled:true}")
    private boolean rateLimitEnabled;

    @Around("@annotation(rateLimit)")
    public Object around(ProceedingJoinPoint joinPoint, RateLimit rateLimit) throws Throwable {
        // 开关关闭 → 直接放行，不碰 Redis。
        // 放在最前面而不是环绕 Lua，是为了让压测时彻底不产生 rate:* 的 key，
        // 避免限流 ZSet 成为额外的 Redis 写压力干扰测量。
        if (!rateLimitEnabled) {
            return joinPoint.proceed();
        }

        // 业务标识：注解没写就用「类名.方法名」
        String bizName = rateLimit.name();
        if (bizName.isEmpty()) {
            MethodSignature signature = (MethodSignature) joinPoint.getSignature();
            bizName = signature.getDeclaringType().getSimpleName()
                    + "." + signature.getName();
        }

        // 收集所有可用维度的 key，并记录每个 key 对应的维度（用于日志）
        List<String> keys = new ArrayList<>();
        List<RateLimit.Dimension> dims = new ArrayList<>();
        for (RateLimit.Dimension dimension : rateLimit.dimension()) {
            String key = buildKey(dimension, bizName);

            // 取不到维度标识（如未登录时的 USER 维度）→ 跳过该维度
            if (key == null) {
                log.debug("[限流] 维度 {} 无法获取标识，跳过", dimension);
                continue;
            }
            keys.add(key);
            dims.add(dimension);
        }

        if (keys.isEmpty()) {
            return joinPoint.proceed();
        }

        // 一次性提交所有维度：Lua 内部「先全查、再全写」。
        // 若逐维度提交，会出现「USER 已通过并写入、GLOBAL 拒绝」的情况，
        // 用户会为一次被系统拒绝的请求白白消耗自己的配额。
        int rejectedIndex = tryAcquireAll(keys, rateLimit.limit(), rateLimit.window());
        if (rejectedIndex > 0) {
            RateLimit.Dimension dim = dims.get(rejectedIndex - 1);
            String key = keys.get(rejectedIndex - 1);
            log.warn("[限流] 触发, dimension={}, key={}, limit={}/{}s",
                    dim, key, rateLimit.limit(), rateLimit.window());
            return Result.fail(rateLimit.message());
        }

        return joinPoint.proceed();
    }

    /**
     * 按维度构造限流 key。
     * 返回 null 表示当前维度不可用（如未登录），应跳过。
     */
    private String buildKey(RateLimit.Dimension dimension, String bizName) {
        switch (dimension) {
            case USER: {
                if (UserHolder.getUser() == null) {
                    return null;      // 未登录，用户维度不可用
                }
                return KEY_PREFIX + "user:" + UserHolder.getUser().getId();
            }
            case IP: {
                String ip = clientIp();
                return ip == null ? null : KEY_PREFIX + "ip:" + ip;
            }
            case GLOBAL:
            default:
                return KEY_PREFIX + "global:" + bizName;
        }
    }

    /**
     * 对全部维度执行一次滑动窗口限流校验。
     * 整个「清理 + 逐维检查 + 统一写入」在 Redis 内原子完成。
     *
     * @return 0 表示全部通过；i 表示第 i 个维度（1-based）超限
     */
    private int tryAcquireAll(List<String> keys, int limit, int windowSeconds) {
        long now = System.currentTimeMillis();
        long windowMs = windowSeconds * 1000L;
        // member 必须唯一：同一毫秒的多个请求若用纯时间戳会互相覆盖
        String member = now + "-" + UUID.randomUUID();

        Long result = stringRedisTemplate.execute(
                RATE_LIMIT_SCRIPT,
                keys,
                String.valueOf(now),
                String.valueOf(windowMs),
                String.valueOf(limit),
                member);

        return result == null ? 0 : result.intValue();
    }

    /** 获取客户端真实 IP，兼容常见反向代理头 */
    private String clientIp() {
        ServletRequestAttributes attrs =
                (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        if (attrs == null) {
            return null;
        }
        HttpServletRequest request = attrs.getRequest();
        String[] headers = {"X-Forwarded-For", "X-Real-IP"};
        for (String header : headers) {
            String value = request.getHeader(header);
            if (value != null && !value.trim().isEmpty()) {
                // X-Forwarded-For 可能是 "client, proxy1, proxy2"，取第一个
                return value.split(",")[0].trim();
            }
        }
        return request.getRemoteAddr();
    }
}
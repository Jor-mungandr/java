package com.hmdp.agent;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.junit4.SpringRunner;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Redis 会话记忆验证。
 *
 * 分三组：
 *   A. 记忆写入 Redis（可查 key）
 *   B. 多轮上下文在 Redis 版下依然生效
 *   C. 模拟重启——新进程首次请求就能读到历史（用直接读 Redis 证明）
 */
@RunWith(SpringRunner.class)
@SpringBootTest
public class RedisMemoryTest {

    @Autowired
    private CustomerServiceAssistant assistant;

    @Autowired
    private StringRedisTemplate redis;

    private static final long USER = 8888L;

    /**
     * 测试1：对话后 Redis 里应出现 chat:memory:8888
     */
    @Test
    public void test1_memoryPersistedToRedis() {
        System.out.println("\n===== 测试1：记忆写入 Redis =====");

        // 先清干净
        redis.delete("chat:memory:" + USER);

        assistant.chat(USER, "有什么火锅店推荐吗？");

        String key = "chat:memory:" + USER;
        String json = redis.opsForValue().get(key);

        System.out.println("key = " + key);
        System.out.println("存在 = " + (json != null));
        if (json != null) {
            System.out.println("长度 = " + json.length());
            System.out.println("包含「火锅」= " + json.contains("火锅"));
            Long ttl = redis.getExpire(key, java.util.concurrent.TimeUnit.SECONDS);
            System.out.println("TTL(秒) = " + ttl);
        }

        assertNotNull("记忆应已写入 Redis", json);
        assertTrue("记忆内容应包含用户问题", json.contains("火锅"));
    }

    /**
     * 测试2：多轮上下文在 Redis 版下依然生效
     */
    @Test
    public void test2_multiTurnWithRedis() {
        System.out.println("\n===== 测试2：Redis 版多轮上下文 =====");
        redis.delete("chat:memory:" + USER);

        System.out.println("第1轮: " + assistant.chat(USER, "有什么火锅店推荐吗？"));
        System.out.println("第2轮: " + assistant.chat(USER, "最便宜的是哪家？"));
        System.out.println("第3轮: " + assistant.chat(USER, "刚才第一家店叫什么？"));
    }

    /**
     * 测试3：模拟"重启后仍在"——清掉本地 memory 实例，但保留 Redis
     *
     * 注意：真实重启需要手动操作。这里用"直接读 Redis 验证内容完整"来间接证明：
     * 只要 Redis 里存着完整的消息列表，新进程启动后 getMessages() 就能读到。
     */
    @Test
    public void test3_survivesRestartSimulation() {
        System.out.println("\n===== 测试3：模拟重启（Redis 中有完整历史）=====");
        redis.delete("chat:memory:" + USER);

        assistant.chat(USER, "1号店怎么样？");
        assistant.chat(USER, "它有什么优惠券？");

        String json = redis.opsForValue().get("chat:memory:" + USER);
        assertNotNull(json);

        System.out.println("Redis 中的消息条数（粗估按 user/ai 关键字）:");
        System.out.println("  含 user 标记: " + (json.contains("\"user\"") || json.contains("USER")));
        System.out.println("  含 ai 标记:   " + (json.contains("\"ai\"") || json.contains("AI")));
        System.out.println("完整内容 = " + (json.length() > 500 ? json.substring(0, 500) + "..." : json));

        // 真实验证方式：重启应用后，再跑下面这行，如果模型能答出上下文说明持久化生效
        System.out.println("\n（手动验证：重启应用后执行 test4，应能记得上面的对话）");
    }

    /**
     * 测试4：重启后手动跑这个，验证能否记得重启前的对话
     *
     * 使用方式：先跑 test3，然后重启应用，再单独跑本方法。
     */
    @Test
    public void test4_afterRestart() {
        System.out.println("\n===== 测试4：重启后回忆 =====");
        String reply = assistant.chat(USER, "我刚才问过你哪家店？");
        System.out.println("回答: " + reply);
        System.out.println("（若回答中提到 1号店，说明 Redis 持久化生效）");
    }
}
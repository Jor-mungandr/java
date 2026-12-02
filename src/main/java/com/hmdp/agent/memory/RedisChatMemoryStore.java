package com.hmdp.agent.memory;

import cn.hutool.core.util.StrUtil;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ChatMessageDeserializer;
import dev.langchain4j.data.message.ChatMessageSerializer;
import dev.langchain4j.store.memory.chat.ChatMemoryStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import javax.annotation.Resource;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 基于 Redis 的会话记忆存储。
 *
 * ============ 为什么需要它 ============
 * MessageWindowChatMemory 默认把消息存在 JVM 堆里（SingleSlotChatMemoryStore），
 * 应用一重启所有用户的对话历史就没了。实现这个接口接入 Redis 即可持久化。
 *
 * ============ 存的是什么 ============
 * 完整的 List<ChatMessage> 序列化后的 JSON，其中包含：
 *   - SystemMessage（系统提示词，通常内存里不含，因为由框架每次注入）
 *   - UserMessage（用户说的话）
 *   - AiMessage（模型回复，可能带 toolExecutionRequests）
 *   - ToolExecutionResultMessage（工具执行结果）
 *
 * 工具调用记录必须一起存：下一轮模型需要知道"我上一轮查过什么"，
 * 否则会重复调用工具，或者无法回答"刚才第一家店叫什么"。
 *
 * ============ 为什么用官方的序列化工具 ============
 * ChatMessage 是接口，有十几种实现（UserMessage / AiMessage /
 * ToolExecutionRequestMessage / ToolExecutionResultMessage ...），
 * 用普通 Jackson 反序列化不知道该实例化成哪个具体类，必然失败。
 * ChatMessageSerializer / ChatMessageDeserializer 内部按 type 字段分派，
 * 是唯一可靠的方案。
 */
@Slf4j
@Component
public class RedisChatMemoryStore implements ChatMemoryStore {

    /** Redis key 前缀：chat:memory:{userId} */
    private static final String KEY_PREFIX = "chat:memory:";

    /** 记忆保留时长（分钟）。太短用户觉得"你忘了"，太长占内存 */
    private static final long TTL_MINUTES = 30L;

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Override
    public List<ChatMessage> getMessages(Object memoryId) {
        String key = buildKey(memoryId);
        String json = stringRedisTemplate.opsForValue().get(key);

        if (StrUtil.isBlank(json)) {
            // 首次对话，返回空列表（不能返回 null，框架会 NPE）
            return new ArrayList<>();
        }
        try {
            return ChatMessageDeserializer.messagesFromJson(json);
        } catch (Exception e) {
            // 反序列化失败（如版本升级导致结构变化）：清掉脏数据，让对话重新开始，
            // 而不是让整个请求 500
            log.error("[记忆] 反序列化失败，已清除脏数据, memoryId={}", memoryId, e);
            stringRedisTemplate.delete(key);
            return new ArrayList<>();
        }
    }

    @Override
    public void updateMessages(Object memoryId, List<ChatMessage> messages) {
        if (messages == null || messages.isEmpty()) {
            return;
        }
        String key = buildKey(memoryId);
        try {
            String json = ChatMessageSerializer.messagesToJson(messages);
            // 每次写入都刷新 TTL：活跃对话持续保留，久不说话的自动过期
            stringRedisTemplate.opsForValue().set(key, json, TTL_MINUTES, TimeUnit.MINUTES);
            log.debug("[记忆] 已保存 {} 条消息, memoryId={}", messages.size(), memoryId);
        } catch (Exception e) {
            // 保存失败不能让对话中断，但要能发现
            log.error("[记忆] 保存失败, memoryId={}", memoryId, e);
        }
    }

    @Override
    public void deleteMessages(Object memoryId) {
        String key = buildKey(memoryId);
        stringRedisTemplate.delete(key);
        log.info("[记忆] 已清除, memoryId={}", memoryId);
    }

    private String buildKey(Object memoryId) {
        return KEY_PREFIX + memoryId;
    }
}
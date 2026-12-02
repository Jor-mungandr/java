package com.hmdp.config;

import com.hmdp.agent.CustomerServiceAssistant;
import com.hmdp.agent.memory.RedisChatMemoryStore;
import com.hmdp.agent.tools.ShopTools;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatLanguageModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.service.AiServices;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * LangChain4j 相关装配。
 *
 * 注意版本约束：项目是 SpringBoot 2.3 + Java 8，
 * 只能用 LangChain4j 0.35.0（0.36+ 要求 JDK 17）。
 *
 * 依赖冲突说明（已在 pom 的 properties 中解决）：
 * Spring Boot 2.3 的 dependencyManagement 会把 jackson(2.11.4)、
 * okhttp(3.14.9)、kotlin(1.3.72) 强制降级，而 openai4j 需要
 * jackson 2.17.2 / okhttp 4.12.0 / kotlin 1.9.10，
 * 否则运行时会报 NoSuchMethodError 或 Unable to create @Body converter。
 */
@Slf4j
@Configuration
public class LangChain4jConfig {

    @Value("${hmdp.ai.base-url}")
    private String baseUrl;

    @Value("${hmdp.ai.api-key}")
    private String apiKey;

    @Value("${hmdp.ai.model-name:qwen-plus}")
    private String modelName;

    @Bean
    public ChatLanguageModel chatLanguageModel() {
        log.info("[LangChain4j] 初始化模型: baseUrl={}, model={}", baseUrl, modelName);

        return OpenAiChatModel.builder()
                .baseUrl(baseUrl)
                .apiKey(apiKey)
                .modelName(modelName)
                .timeout(Duration.ofSeconds(60))
                // 打开日志：调试 Function Calling 时靠它看清模型传了什么参数
                .logRequests(true)
                .logResponses(true)
                .build();
    }

    @Bean
    public CustomerServiceAssistant customerServiceAssistant(ChatLanguageModel model,
                                                             ShopTools shopTools,
                                                             RedisChatMemoryStore memoryStore) {
        return AiServices.builder(CustomerServiceAssistant.class)
                .chatLanguageModel(model)
                .tools(shopTools)      // 注册工具：模型能看到并调用 ShopTools 里所有 @Tool 方法
                // 会话记忆：每个 memoryId 一份独立历史，避免不同用户之间串话。
                // ⚠️ 绝不能用 .chatMemory(单个实例)——那会让所有用户共用一份上下文。
                // 存储接入 Redis（RedisChatMemoryStore），应用重启后记忆不丢失。
                // withMaxMessages(10) 只保留最近 10 条，防止上下文超限与成本平方级增长。
                .chatMemoryProvider(memoryId -> MessageWindowChatMemory.builder()
                        .id(memoryId)
                        .maxMessages(10)
                        .chatMemoryStore(memoryStore)
                        .build())
                .build();
    }
}
package com.hmdp.agent;

import dev.langchain4j.model.chat.ChatLanguageModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import org.junit.Test;

import java.time.Duration;

/**
 * 临时冒烟测试：验证百炼 API 能否调通。
 *
 * 目的是在写任何业务代码之前，先确认「Key + 网络 + 服务」三者是通的。
 * 跑通后本类可以删除。
 *
 * 运行方式：IDEA 里右键方法 → Run
 */
public class LlmSmokeTest {

    private static final String API_KEY = "sk-ws-H.YYPYPEX.vCAL.MEUCIQCnJCNqUUXS89KsxiI-byNxfj2ELiHLNNK7VZS17E6bMgIgK_2daPqO6JUCtdIbwk-LyiophIWodn112QXk90drAfQ";
    private static final String BASE_URL = "https://llm-7vx5c6oh9sx42y23.cn-beijing.maas.aliyuncs.com/compatible-mode/v1";
    private static final String MODEL_NAME = "glm-5.3";

    @Test
    public void testBasicChat() {
        ChatLanguageModel model = OpenAiChatModel.builder()
                .baseUrl(BASE_URL)
                .apiKey(API_KEY)
                .modelName(MODEL_NAME)
                .timeout(Duration.ofSeconds(60))
                // 打开后能在控制台看到完整请求和响应，排查问题极其有用
                .logRequests(true)
                .logResponses(true)
                .build();

        String reply = model.generate("用一句话介绍你自己");
        System.out.println("=== 模型回复 ===\n" + reply);

        assert reply != null && !reply.trim().isEmpty() : "模型返回为空";
    }
}
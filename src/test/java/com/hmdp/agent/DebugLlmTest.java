package com.hmdp.agent;

import dev.langchain4j.model.chat.ChatLanguageModel;
import dev.langchain4j.service.AiServices;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.junit4.SpringRunner;

/**
 * 诊断用临时测试：把 OpenAiHttpException 被吞掉的真实错误信息挖出来。
 *
 * 背景：LangChain4j 0.35.0 的 OpenAiHttpException 有时候 message 是空的，
 * 需要用 getCause() 或打印堆栈才能看到服务端的真实响应体。
 */
@RunWith(SpringRunner.class)
@SpringBootTest
public class DebugLlmTest {

    @Autowired
    private ChatLanguageModel model;

    @Autowired
    private CustomerServiceAssistant assistant;

    /** 场景A：不带工具，验证基础调用是否正常 */
    @Test
    public void testWithoutTools() {
        System.out.println("\n===== A. 不带工具的纯对话 =====");
        try {
            String reply = model.generate("你好，请回复一个字：好");
            System.out.println("✅ 不带工具成功: " + reply);
        } catch (Exception e) {
            printFullError(e);
        }
    }

    /** 场景B：带工具，这是出问题的场景 */
    @Test
    public void testWithTools() {
        System.out.println("\n===== B. 带工具的对话 =====");
        try {
            String reply = assistant.chat(901L, "1号店怎么样？");
            System.out.println("✅ 带工具成功: " + reply);
        } catch (Exception e) {
            printFullError(e);
        }
    }

    /** 场景C：手工构造一个带工具的模型（不经过 AiServices），排除框架干扰 */
    @Test
    public void testRawModelWithToolSpec() {
        System.out.println("\n===== C. 检查异常链完整信息 =====");
        try {
            assistant.chat(902L, "查询1号店");
        } catch (Exception e) {
            printFullError(e);
        }
    }

    private void printFullError(Throwable e) {
        System.out.println("\n❌ 异常类型: " + e.getClass().getName());
        System.out.println("❌ 异常消息: [" + e.getMessage() + "]");

        Throwable cause = e.getCause();
        int depth = 0;
        while (cause != null && depth < 10) {
            System.out.println("  └─ Caused by [" + depth + "]: " + cause.getClass().getName());
            System.out.println("     message: [" + cause.getMessage() + "]");
            // 有些实现把响应体放在 message 里，有些放在 toString
            System.out.println("     toString: " + cause);
            cause = cause.getCause();
            depth++;
        }

        if (e.getMessage() == null || e.getMessage().trim().isEmpty()) {
            System.out.println("\n⚠️ 异常消息为空，这是 LangChain4j 0.35.0 的已知问题。");
            System.out.println("⚠️ 请用 curl 直接调用 endpoint 查看服务端真实响应。");
        }
    }
}
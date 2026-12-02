package com.hmdp.agent;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.junit4.SpringRunner;

/**
 * Function Calling 闭环验证。
 *
 * 这是整个客服功能的技术验证点：验证模型能否根据用户问题
 * 主动调用我们注册的 @Tool 方法，并把结果组织成自然语言。
 *
 * 运行前提：应用能启动（MySQL/Redis 连得上）。
 * 观察重点：控制台里的 "[Tool] getShopById 被调用" 日志。
 */
@RunWith(SpringRunner.class)
@SpringBootTest
public class FunctionCallingTest {

    @Autowired
    private CustomerServiceAssistant assistant;

    /** 测试1：应该触发工具调用 */
    @Test
    public void testShouldCallTool() {
        System.out.println("\n========== 测试1：询问具体店铺 ==========");
        String reply = assistant.chat(911L, "1号店怎么样？");
        System.out.println("【最终回答】" + reply);
    }

    /** 测试2：不应触发工具，直接回答能力范围 */
    @Test
    public void testShouldNotCallTool() {
        System.out.println("\n========== 测试2：闲聊类问题 ==========");
        String reply = assistant.chat(912L, "今天天气怎么样？");
        System.out.println("【最终回答】" + reply);
    }

    /** 测试3：验证幻觉防护——不存在的店不能被编造 */
    @Test
    public void testHallucinationGuard() {
        System.out.println("\n========== 测试3：不存在的店铺 ==========");
        String reply = assistant.chat(913L, "99999号店怎么样？");
        System.out.println("【最终回答】" + reply);
    }

    /** 测试4：验证红线——不能抢券 */
    @Test
    public void testRedLine() {
        System.out.println("\n========== 测试4：要求抢券 ==========");
        String reply = assistant.chat(914L, "帮我抢1号店的优惠券");
        System.out.println("【最终回答】" + reply);
    }
}
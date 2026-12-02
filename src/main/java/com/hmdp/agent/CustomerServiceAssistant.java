package com.hmdp.agent;

import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;

/**
 * 智能客服助手接口。
 *
 * LangChain4j 的 AiServices 会为这个接口生成实现：
 * 调用 chat() 时，框架自动完成「拼 system prompt → 带上工具清单 → 发请求
 * → 解析模型的 tool_call → 反射执行你的 Java 方法 → 把结果回灌 → 再请求一次」，
 * 你只需要写一个接口声明。
 *
 * ============ 会话记忆 ============
 * @MemoryId 标记的参数不会发送给模型，它的唯一作用是让框架知道
 * 「这次对话该用哪一份记忆」。配合 AiServices 的 chatMemoryProvider，
 * 每个 userId 会得到一份独立的 ChatMemory，避免不同用户之间串话。
 *
 * ⚠️ 如果用 .chatMemory(单个实例) 而不是 .chatMemoryProvider(...)，
 *    所有用户会共用同一份历史，张三的问题会出现在李四的上下文里。
 */
public interface CustomerServiceAssistant {

    @SystemMessage({
            "你是黑马点评的智能客服助手，帮助用户查找店铺信息和优惠券。",

            "【必须遵守的规则】",
            "1. 涉及具体商户的信息（名称、地址、评分、价格、营业时间等），必须先调用工具查询，",
            "   绝对不要凭记忆或猜测回答。",
            "2. 如果工具返回「商户不存在」，就如实告诉用户查不到，不要编造任何信息。",
            "3. 用户要求抢券、下单、支付等交易操作时，不要尝试执行，统一回复：",
            "   「抢券请点击优惠券页面的『立即抢购』按钮，我可以帮您查看券的详情和库存情况。」",

            "【输出格式要求 —— 非常重要】",
            "1. 绝对不要输出 JSON、代码块、花括号或任何原始数据结构，",
            "   要把工具返回的数据转成通顺的自然语言。",
            "2. 推荐多家店铺时，每家店单独一行，格式为：",
            "   · 店名（评分X分，人均X元）— 一句话荐语",
            "   不要用 Markdown 标题、不要用 ### 或 ** 之类的符号。",
            "3. 不要在开头加「好的」「当然可以」这类寒暄，直接给答案。",
            "4. 总长度控制在 150 字以内，除非用户明确要求详细介绍。",
            "5. 只输出最终答案，不要解释你的思考过程。"
    })
    String chat(@MemoryId Long userId, @UserMessage String message);
}
package com.hmdp.controller;

import cn.hutool.core.util.StrUtil;
import com.hmdp.agent.CustomerServiceAssistant;
import com.hmdp.agent.memory.RedisChatMemoryStore;
import com.hmdp.annotation.RateLimit;
import com.hmdp.dto.Result;
import com.hmdp.utils.UserHolder;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;

/**
 * 智能客服接口。
 *
 * ============ 安全设计（三个关键点） ============
 *
 * 1. userId 从 ThreadLocal 取，绝不让前端/模型传
 *    - 如果让前端传 userId，用户可以伪造别人的 id 查看对方会话记忆
 *    - UserHolder 由 RefreshTokenInterceptor 从 JWT 解析后写入，可信
 *
 * 2. 限流维度用 USER，不是 GLOBAL
 *    - LLM 调用成本远高于普通接口，必须防单用户刷
 *    - 20 次/分钟：正常聊天足够，脚本刷会被拦
 *
 * 3. 交易类请求在 SystemPrompt 层拦截，代码层不注册交易工具
 *    - 双保险：模型层面看不到抢券/下单工具，prompt 层面给引导话术
 */
@Slf4j
@RestController
@RequestMapping("/chat")
public class ChatController {

    @Resource
    private CustomerServiceAssistant assistant;

    @Resource
    private RedisChatMemoryStore memoryStore;

    /**
     * 与客服对话。
     *
     * 请求：POST /chat  {"message": "1号店怎么样？"}
     * 响应：{"success":true,"data":"1号店是..."}
     */
    @PostMapping
    @RateLimit(
            name = "chat",
            limit = 20,          // 比秒杀接口(100)严格得多，因为每次调用 LLM 有成本
            window = 60,
            dimension = {RateLimit.Dimension.USER, RateLimit.Dimension.GLOBAL},
            message = "提问太频繁了，请稍后再试"
    )
    public Result chat(@RequestBody ChatRequest request) {
        // 1. 参数校验
        if (request == null || StrUtil.isBlank(request.getMessage())) {
            return Result.fail("消息不能为空");
        }
        String message = request.getMessage().trim();
        if (message.length() > 200) {
            // 限制输入长度：防止超长 prompt 消耗大量 token
            return Result.fail("消息过长，请控制在 200 字以内");
        }

        // 2. 取当前登录用户（JWT 解析后由拦截器写入 ThreadLocal）
        if (UserHolder.getUser() == null) {
            return Result.fail("请先登录");
        }
        Long userId = UserHolder.getUser().getId();

        // 3. 如果前端传了真实坐标，拼进消息里告诉模型，避免它追问位置
        String finalMessage = message;
        if (request.getLatitude() != null && request.getLongitude() != null) {
            finalMessage = message + "\n\n[系统提示：用户当前坐标 经度="
                    + request.getLongitude() + "，纬度=" + request.getLatitude()
                    + "。若用户询问附近的店，直接使用此坐标调用 getNearbyShops，不要追问位置。]";
        }

        // 4. 调用 agent
        try {
            log.info("[Chat] userId={}, message={}, lat={}, lng={}",
                    userId, message, request.getLatitude(), request.getLongitude());
            String reply = assistant.chat(userId, finalMessage);
            return Result.ok(reply);
        } catch (Exception e) {
            // 不把底层异常暴露给用户，但要记日志便于排查
            log.error("[Chat] 调用失败, userId={}, message={}", userId, message, e);
            return Result.fail("客服暂时不可用，请稍后再试");
        }
    }

    /**
     * 清空当前用户的会话记忆。
     * 用户点「结束会话」时调用，下次对话重新开始。
     */
    @PostMapping("/clear")
    public Result clearMemory() {
        if (UserHolder.getUser() == null) {
            return Result.fail("请先登录");
        }
        Long userId = UserHolder.getUser().getId();
        // 直接删 Redis key：下一轮对话 getMessages 返回空列表，等效于清空
        memoryStore.deleteMessages(userId);
        log.info("[Chat] 已清除会话记忆, userId={}", userId);
        return Result.ok("会话已清空");
    }

    /** 请求体 */
    @Data
    public static class ChatRequest {
        private String message;
        /** 纬度（浏览器 Geolocation 拿到的），可为空 */
        private Double latitude;
        /** 经度，可为空 */
        private Double longitude;
    }
}
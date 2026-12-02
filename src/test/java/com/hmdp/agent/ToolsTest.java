package com.hmdp.agent;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.junit4.SpringRunner;

/**
 * 四个工具的端到端验证。
 *
 * 每个测试的核心观察点：控制台是否出现对应的 "[Tool] xxx" 日志，
 * 以及最终回答是否基于真实数据而非模型编造。
 */
@RunWith(SpringRunner.class)
@SpringBootTest
public class ToolsTest {

    @Autowired
    private CustomerServiceAssistant assistant;

    /** 工具1：店铺详情（用真实店名，验证名称查询） */
    @Test
    public void test1_getShopInfo() {
        System.out.println("\n===== 工具1：店铺详情（按名称）=====");
        System.out.println("【问】海底捞火锅在哪里？");
        System.out.println("【答】" + assistant.chat(921L, "海底捞火锅在哪里？"));
    }

    /** 工具2：按类型查店铺 */
    @Test
    public void test2_queryShopsByType() {
        System.out.println("\n===== 工具2：按类型查店铺 =====");
        System.out.println(assistant.chat(922L, "有什么火锅店推荐吗？"));
    }

    /** 工具2 的边界：类型不存在时能否给出可用列表 */
    @Test
    public void test2b_typeNotFound() {
        System.out.println("\n===== 工具2边界：不存在的类型 =====");
        System.out.println(assistant.chat(923L, "有什么火星料理店？"));
    }

    /** 工具3：附近店铺（需要传坐标） */
    @Test
    public void test3_getNearbyShops() {
        System.out.println("\n===== 工具3：附近店铺 =====");
        System.out.println(assistant.chat(924L, 
                "我在经度121.499、纬度31.239附近，帮我找找附近的店"));
    }

    /** 工具3 的边界：用户没给坐标时应该追问 */
    @Test
    public void test3b_noCoordinate() {
        System.out.println("\n===== 工具3边界：用户没给坐标 =====");
        System.out.println(assistant.chat(925L, "我附近有什么店？"));
    }

    /** 工具4：店铺优惠券 */
    @Test
    public void test4_queryVoucher() {
        System.out.println("JDK版本: " + System.getProperty("java.version"));
        System.out.println("JDK厂商: " + System.getProperty("java.vendor"));
        System.out.println("JDK路径: " + System.getProperty("java.home"));
        System.out.println("\n===== 工具4：优惠券查询 =====");
        System.out.println(assistant.chat(926L, "1号店有什么优惠券吗？"));
    }

    /** 多轮上下文：第二轮应该记得"火锅" */
    @Test
    public void test5_multiTurnContext() {
        System.out.println("\n===== 多轮上下文（验证会话记忆）=====");
        // 关键：两轮必须用同一个 memoryId，否则记忆不共享，第二轮必然答不上来
        long userId = 927L;
        System.out.println("第1轮: " + assistant.chat(userId, "有什么火锅店推荐吗？"));
        System.out.println("第2轮: " + assistant.chat(userId, "最便宜的是哪家？"));
        System.out.println("第3轮: " + assistant.chat(userId, "刚才第一家店叫什么？"));
    }
}
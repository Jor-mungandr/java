package com.hmdp.agent;

import com.hmdp.agent.tools.ShopTools;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.junit4.SpringRunner;

/**
 * 直接调用工具方法，完全绕开 LLM 和 Function Calling。
 *
 * 目的：区分「工具方法本身有问题」还是「LangChain4j 传参/包装有问题」。
 * - 如果这里全部正常 → 问题在 LangChain4j 的参数映射
 * - 如果这里也返回空/抛异常 → 问题在我的工具实现
 */
@RunWith(SpringRunner.class)
@SpringBootTest
public class DirectToolTest {

    @Autowired
    private ShopTools shopTools;

    private void print(String name, String result) {
        System.out.println("\n--- " + name + " ---");
        if (result == null) {
            System.out.println("❌ 返回 null");
        } else if (result.trim().isEmpty()) {
            System.out.println("❌ 返回空字符串");
        } else {
            System.out.println("✅ 长度=" + result.length() + " 内容="
                    + (result.length() > 200 ? result.substring(0, 200) + "..." : result));
        }
    }

    @Test
    public void testAllToolsDirectly() {
        // 1a. 店铺详情 - 按名称（真实用法）
        try {
            print("getShopInfo(name=海底捞)", shopTools.getShopInfo("海底捞", null));
        } catch (Exception e) {
            System.out.println("❌ getShopInfo(名称) 抛异常: " + e.getClass().getName()
                    + " | message=" + e.getMessage());
        }

        // 1b. 店铺详情 - 按ID（兼容旧用法）
        try {
            print("getShopInfo(id=1)", shopTools.getShopInfo(null, "1"));
        } catch (Exception e) {
            System.out.println("❌ getShopInfo(ID) 抛异常: " + e.getClass().getName()
                    + " | message=" + e.getMessage());
        }

        // 1c. 店铺详情 - 名称查不到
        try {
            print("getShopInfo(name=全聚德)", shopTools.getShopInfo("全聚德", null));
        } catch (Exception e) {
            System.out.println("❌ getShopInfo(不存在) 抛异常: " + e.getClass().getName()
                    + " | message=" + e.getMessage());
        }

        // 2. 按类型查（这是出问题的那个）
        try {
            print("queryShopsByType(\"火锅\", 5)", shopTools.queryShopsByType("火锅", "5"));
        } catch (Exception e) {
            System.out.println("❌ queryShopsByType 抛异常: " + e.getClass().getName()
                    + " | message=" + e.getMessage());
            e.printStackTrace();
        }

        // 2b. limit 传 null（模拟模型不传这个参数）
        try {
            print("queryShopsByType(\"火锅\", null)", shopTools.queryShopsByType("火锅", null));
        } catch (Exception e) {
            System.out.println("❌ queryShopsByType(null limit) 抛异常: "
                    + e.getClass().getName() + " | message=" + e.getMessage());
            e.printStackTrace();
        }

        // 2c. 类型不存在
        try {
            print("queryShopsByType(\"火星料理\", 5)", shopTools.queryShopsByType("火星料理", "5"));
        } catch (Exception e) {
            System.out.println("❌ queryShopsByType(不存在) 抛异常: "
                    + e.getClass().getName() + " | message=" + e.getMessage());
        }

        // 3. 附近店铺
        try {
            print("getNearbyShops", shopTools.getNearbyShops("121.499", "31.239", "3000"));
        } catch (Exception e) {
            System.out.println("❌ getNearbyShops 抛异常: " + e.getClass().getName()
                    + " | message=" + e.getMessage());
            e.printStackTrace();
        }

        // 4. 优惠券
        try {
            print("queryVoucherOfShop(1)", shopTools.queryVoucherOfShop("1"));
        } catch (Exception e) {
            System.out.println("❌ queryVoucherOfShop 抛异常: " + e.getClass().getName()
                    + " | message=" + e.getMessage());
            e.printStackTrace();
        }
    }
}
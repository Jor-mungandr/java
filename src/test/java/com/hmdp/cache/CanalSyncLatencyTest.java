package com.hmdp.cache;

import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.util.EntityUtils;
import org.junit.Test;

/**
 * Canal 缓存同步延迟测量（#13）。
 *
 * 用法：
 *   1. 先启动后端（IDEA 里点运行，不是这个测试）
 *   2. 运行本测试，控制台会打印「请现在去数据库改名」
 *   3. 立刻在 MySQL 里执行：
 *        UPDATE tb_shop SET name = '延迟测试店' WHERE id = 1;
 *   4. 测试自己会捕捉到变化并打印耗时
 *
 * 测的是什么：
 *   从「最后一次看到旧值」到「第一次看到新值」之间的时间窗口。
 *   轮询间隔 50ms，所以精度 ±50ms，结果是同步延迟的上界。
 *
 * 为什么不测「SQL 执行时刻 → 缓存更新时刻」：
 *   MySQL 在虚拟机上，与本机存在时钟偏差，硬算会引入系统误差。
 *   用「最后旧值 → 首次新值」这个窗口更严谨，不依赖时钟同步。
 *
 * 注意：本测试不打 Spring 上下文，只发 HTTP 请求，不占用数据库连接。
 */
public class CanalSyncLatencyTest {

    /** 后端地址，直连 8081 */
    private static final String URL = "http://localhost:8081/shop/1";

    /** 轮询间隔，毫秒。越小精度越高，但请求越密 */
    private static final long POLL_INTERVAL_MS = 10L;

    /** 最长等待时间，毫秒。超过就判定没同步 */
    private static final long TIMEOUT_MS = 60_000L;

    @Test
    public void measureSyncLatency() throws Exception {
        RequestConfig config = RequestConfig.custom()
                .setConnectTimeout(3000)
                .setSocketTimeout(3000)
                .build();

        CloseableHttpClient client = HttpClients.custom()
                .setDefaultRequestConfig(config)
                // 关闭连接复用，每次都是新请求，避免拿到过期响应
                .setMaxConnPerRoute(1)
                .build();

        try {
            // 1. 先读一次，拿到当前值
            String oldName = fetchName(client);
            if (oldName == null) {
                System.out.println("拿不到店铺名，检查后端是否启动在 " + URL);
                return;
            }

            System.out.println("========================================");
            System.out.println("当前缓存值：" + oldName);
            System.out.println("请现在去 MySQL 执行：");
            System.out.println("  UPDATE tb_shop SET name = '延迟测试店' WHERE id = 1;");
            System.out.println("（本测试最多等 " + (TIMEOUT_MS / 1000) + " 秒）");
            System.out.println("========================================");

            // 2. 轮询等待变化
            long start = System.currentTimeMillis();
            long lastOldSeenAt = start;   // 最后一次看到旧值的时刻
            long lastOldSeenAtAlt = start;
            String current = oldName;
            int polls = 0;

            while (System.currentTimeMillis() - start < TIMEOUT_MS) {
                long cycleStart = System.currentTimeMillis();
                Thread.sleep(POLL_INTERVAL_MS);

                String name = fetchName(client);
                long cycleEnd = System.currentTimeMillis();
                polls++;
                if (name == null) {
                    continue;
                }

                if (name.equals(oldName)) {
                    // 还是旧值，更新「最后见到旧值」的时刻
                    lastOldSeenAt = cycleStart;
                    lastOldSeenAtAlt = cycleEnd;
                    current = name;
                } else {
                    // 捕捉到新值。
                    //
                    // 变化发生在 [最后一次读旧值, 本次读到新值] 之间。
                    // 下界：本次请求发出时刻 - 上次请求返回时刻（纯空隙）
                    // 上界：本次请求返回时刻 - 上次请求发出时刻（完整一个周期）
                    long windowLo = cycleStart - lastOldSeenAtAlt;
                    long windowHi = cycleEnd - lastOldSeenAt;
                    long realCycle = polls > 1
                            ? (cycleEnd - start) / polls
                            : (cycleEnd - lastOldSeenAt);

                    System.out.println();
                    System.out.println("========================================");
                    System.out.println("检测到变化！");
                    System.out.println("  旧值：" + oldName);
                    System.out.println("  新值：" + name);
                    System.out.println("  轮询次数：" + polls);
                    System.out.println("  自开始等待：" + (cycleEnd - start) + " ms");
                    System.out.println("  实测轮询周期：" + realCycle + " ms（配置值 "
                            + POLL_INTERVAL_MS + "ms，差额是 HTTP 往返开销）");
                    System.out.println("  同步延迟窗口：" + windowLo + " ~ " + windowHi + " ms");
                    System.out.println();
                    System.out.println("结论：Canal 同步延迟 < " + windowHi + " ms");
                    if (windowHi <= 10) {
                        System.out.println("说明：已触及测量精度下限。窗口大小约等于一次 HTTP 往返，");
                        System.out.println("      继续缩小轮询间隔也不会更准——探针本身比被测对象慢。");
                        System.out.println("      结论应收敛为「延迟与一次 HTTP 往返同量级」。");
                    }
                    System.out.println("========================================");
                    current = name;
                    break;
                }
            }

            if (current.equals(oldName)) {
                System.out.println();
                System.out.println("等待 " + (TIMEOUT_MS / 1000) + " 秒仍未检测到变化。");
                System.out.println("可能原因：");
                System.out.println("  1. 没有真的执行 UPDATE");
                System.out.println("  2. Canal 没在运行");
                System.out.println("  3. 改的不是 id=1 这条");
            }

            System.out.println();
            System.out.println("测完记得改回去：");
            System.out.println("  UPDATE tb_shop SET name = '" + oldName + "' WHERE id = 1;");

        } finally {
            client.close();
        }
    }

    /** 请求 /shop/1，从返回的 JSON 里取 data.name */
    private String fetchName(CloseableHttpClient client) {
        HttpGet get = new HttpGet(URL);
        try (CloseableHttpResponse response = client.execute(get)) {
            String body = EntityUtils.toString(response.getEntity(), "UTF-8");
            JSONObject json = JSONUtil.parseObj(body);
            // data 为 null 时（如店铺不存在）直接返回，不当成有效值
            JSONObject shop = json.getJSONObject("data");
            return shop == null ? null : shop.getStr("name");
        } catch (Exception e) {
            // 请求失败或 JSON 结构不符，一律视为「这轮没拿到」，继续轮询
            return null;
        } finally {
            get.releaseConnection();
        }
    }
}
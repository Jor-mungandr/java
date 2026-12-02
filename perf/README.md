# 压测操作手册

> 从环境准备到出数据的完整流程。按顺序执行即可。
> 设计说明和指标含义见 `docs/压测方案.md`，本文只讲「怎么做」。

---

## 0. 文件清单

| 文件 | 用途 |
|---|---|
| `perf/seckill.jmx` | 秒杀下单压测计划（支持次数模式 / 时长模式） |
| `perf/seckill-run.sh` | 一键跑：检查 → 造券 → 预热 → 压测 → 提示核验 |
| `perf/bench.jmx` | 三级缓存对照压测（`GET /shop/{id}`） |
| `perf/tokens.csv` | 用户 token 池，由 `UserLoginBatch` 生成 |
| `perf/结果记录.md` | 历史压测结果 |
| `docs/压测方案.md` | 场景矩阵、每个场景的配置细节与指标判读 |

---

## 1. 一次性准备

### 1.1 后端配置（改完必须重启）

```yaml
server:
  port: 8081
  tomcat:
    threads: { max: 200, min: 20 }
    max-connections: 1000
    accept-count: 300        # 关键：默认 100，500 并发会在这里溢出

spring:
  datasource:
    hikari:
      maximum-pool-size: 40  # 默认 10，仅查库路径的瓶颈在这
  redis:
    lettuce:
      pool:
        max-active: 64       # 默认 10，秒杀场景的瓶颈在这
        max-idle: 32
        min-idle: 8

logging:
  level:
    com.hmdp: info           # 千万不要 debug，会毁掉压测
    com.zaxxer.hikari: DEBUG # 只在调连接池时开，平时关掉

hmdp:
  rate-limit:
    enabled: false           # 压测时关；验证限流时改回 true
```

**`rate-limit.enabled` 最容易忘。** 关掉后切面在方法入口直接放行，不产生任何 `rate:*` key。

### 1.2 施压端

```bash
# 端口范围扩大，否则 4 万 QPS 下施压端先耗尽端口
netsh int ipv4 set dynamicport tcp start=10000 num=55535
netsh int ipv4 show dynamicport tcp

# JMeter 堆内存：改 bin/jmeter.bat（Windows）里的 set HEAP=
set HEAP=-Xms1g -Xmx2g -XX:+UseG1GC
```

### 1.3 每次开跑前

```bash
# 删掉上一轮的产物，JMeter 的 -l/-o 都是追加/拒绝已存在目录
rm -rf perf/*.jtl perf/report-*
```

GUI 里的聚合报告也要 Ctrl+E 清空（跨轮次会累加）。

---

## 2. 扩用户 + 生成 token

目标：让 `tb_user` 有 5000 条，`perf/tokens.csv` 有 5000 个 token。

### 2.1 判断当前状态

```sql
SELECT COUNT(*) FROM tb_user;
```

现在是 1005 条左右。`tokens.csv` 有 1019 行（含表头）= 1018 个 token。

**如果只报 1000 用户，跳过 2.2 直接执行 2.3。**

### 2.2 补到 5000 用户

```sql
-- 插 4000 条，手机号按 139 + 8 位序号生成，保证唯一
INSERT INTO tb_user (phone, password, nick_name, icon)
SELECT CONCAT('139', LPAD(n, 8, '0')), '', CONCAT('压测用户', n), '/imgs/icons/blog1.jpg'
FROM (SELECT @r := @r + 1 AS n
        FROM information_schema.columns a, information_schema.columns b,
             (SELECT @r := 0) t
       LIMIT 4000) x;

SELECT COUNT(*) FROM tb_user;   -- 应为 5000 左右
```

### 2.3 生成 token

在 IDEA 里运行 `src/test/java/com/hmdp/utils/UserLoginBatch.java` 的 `function()`。

它做的是**进程内签发**：查 `tb_user` → 生成 JWT → 写 Redis 的 `login:token:{userId}` Hash。
不走 HTTP 登录接口，所以不需要验证码（登录接口要求验证码，脚本拿不到）。

产出两个文件：
- `tokens.txt` —— 每行一个 JWT
- `perf/tokens.csv` —— 带表头 `token`，给 JMeter 用

`UserLoginBatch` 里的 `LIMIT = 5000` 控制上限，按需改。

**JWT 有效期 2 小时**（`hmdp.jwt.user-ttl: 7200000`），生成完尽快压。过期了重跑一遍即可。

### 2.4 验证 token 有效

```bash
curl -s http://127.0.0.1:8081/user/me -H "authorization: $(sed -n '2p' perf/tokens.csv)"
```

返回 `{"success":true,...}` 才算有效。返回 401 说明 token 过期或格式不对。

---

## 3. 跑秒杀压测

### 3.1 标准流程（次数模式）

```bash
cd /e/dianping/hm-dianping          # Git Bash，必须在项目根目录
VOUCHER_ID=20 THREADS=500 RAMPUP=10 bash perf/seckill-run.sh
```

脚本会依次：
1. 检查 jmeter / tokens.csv / 后端可达 / token 有效
2. 造券（传了 `VOUCHER_ID` 则跳过）
3. 预热 Redis（重置库存 + 清一人一单标记）
4. 跑 JMeter
5. 打印核验 SQL

**`RAMPUP=10` 不要省。** Ramp-Up=0 意味着 500 个连接同一瞬间建立，Windows 内核的 backlog 接不住会直接回 RST，表现为 `Connection refused`。这个已经踩过一次。

### 3.2 参数说明

| 变量 | 默认 | 说明 |
|---|---|---|
| `VOUCHER_ID` | 空 | 传了就复用这张券，不造新的 |
| `USERS` | 1000 | 目标用户数（决定 LOOPS = ceil(USERS/THREADS)） |
| `THREADS` | 500 | 并发线程数 |
| `STOCK` | = USERS | 券库存 |
| `RAMPUP` | 0 | 线程启动耗时，高并发建议 10~30 |
| `DURATION` | 0 | 非 0 则切时长模式。**脚本内部会把 0 转成 3600 再传给 JMeter** |
| `BASE` | `http://127.0.0.1:8081` | 后端地址，分机压测时改成局域网 IP |

### 3.3 两种模式的区别

**次数模式（默认）**：`THREADS × LOOPS` 个请求，跑完就停。
用途是**验证终态一致性**——N 个独立用户下单，订单数/库存/一人一单全对得上。简历里"5,000 用户下单"用这个。

**时长模式**：`DURATION=60`，线程无限循环跑满 60 秒。
用途是**测稳态吞吐和 P99**。但注意 token 不复用（`recycle=false`），所以实际只能发到 token 数的请求量。要跑满 60 秒得先有足够多的 token。

> **坑**：JMeter 5.6 在 `scheduler=true` 时拒绝 `duration=0`，会报
> `Invalid duration 0 set in Thread Group`，线程组直接不启动，一条样本都不发。
> 所以次数模式下也必须传一个正数（脚本里统一转成 3600 兜底）。

### 3.4 复用同一张券连跑多轮

每轮开跑前必须重置数据库，否则上一轮的订单会累加、库存会从 0 开始：

```sql
DELETE FROM tb_voucher_order WHERE voucher_id = 20;
UPDATE tb_seckill_voucher SET stock = 1000 WHERE voucher_id = 20;
```

Redis 侧不用手动清——`preheat` 接口会 `SET seckill:stock` 并 `DEL seckill:order`。

---

## 4. 等队列归零再核验

**这一步不能跳过。** 消费端是单线程（`concurrency: 1` + `prefetch: 1`），压测几十秒跑完，但队列要几分钟才消化完。压完立刻查 DB 会看到订单少了一大半，误以为失败。

打开 http://localhost:15672 → Queues，等 `direct.seckill.queue` 的 **Ready 归 0**。

### 核验 SQL

```sql
-- 1. 订单数 = 库存消耗量（不超卖、不少卖）
SELECT COUNT(*) FROM tb_voucher_order WHERE voucher_id = 20;
SELECT stock FROM tb_seckill_voucher WHERE voucher_id = 20;

-- 2. 一人一单：结果集必须为空
SELECT user_id, COUNT(*) c FROM tb_voucher_order
 WHERE voucher_id = 20 GROUP BY user_id HAVING c > 1;

-- 3. 没有孤儿单
SELECT COUNT(*) FROM tb_voucher_order o
  LEFT JOIN tb_user u ON o.user_id = u.id WHERE u.id IS NULL;

-- 4. 死信队列必须为 0（管理台看，或）
--    Get Messages → direct.seckill.dead.queue
```

### 核验 Redis

```bash
redis-cli -h 192.168.100.128 -a 1234 GET   seckill:stock:20   # 应为 0
redis-cli -h 192.168.100.128 -a 1234 SCARD seckill:order:20   # 应等于初始库存
```

### 五条通过判据

订单数 = 初始库存、库存非负、无重复下单、死信为 0、Redis 与 DB 一致。
任一条不成立都是 bug，不是"压测波动"。

---

## 5. 读报告

HTML 报告在 `perf/report-seckill/index.html`。

| 看什么 | 位置 | 判据 |
|---|---|---|
| `#Samples` | Statistics 表 | 必须等于 THREADS × LOOPS |
| `Error%` | Statistics 表 | 应为 0.00%（业务拒绝已被断言判为通过） |
| `Throughput` | Statistics 表 | 受理 QPS |
| `99th pct` | Statistics 表 | P99 |
| Errors 表 | 底部 | **先看这里**，失败原因决定排查方向 |

### 错误分类与对策

| 错误信息 | 含义 | 怎么修 |
|---|---|---|
| `Connection refused` | 连接层被拒，请求没进业务 | 降低并发 / 加 Ramp-Up / 调 `accept-count` |
| `Connection reset` | 同上，Windows 主动 RST | 同上 |
| `Address already in use` | 施压端端口耗尽 | `netsh` 扩端口范围 |
| 断言失败但 HTTP 200 | 业务异常（非预期 errorMsg） | 看 `.jtl` 里的 failureMessage |
| 大量「库存不足」 | 库存不够或没 reset | 检查 STOCK 和 DB 库存 |

**错误率异常时先看失败发生在哪一层。** 错误堆栈全在 `org.apache.jmeter.*` 或 `HttpHostConnectException`，就是施压端/连接层问题，跟业务代码无关。这个教训已经踩过两次。

---

## 6. 缓存对照压测（另一个场景）

```bash
jmeter -n -t perf/bench.jmx -l perf/cache.jtl -e -o perf/report-cache \
  -Jthreads=60

# 三组通过改 application.yaml 切换，每次都要重启
# A 仅 DB      ：enable-local: false  enable-redis: false
# B DB + Redis ：enable-local: false  enable-redis: true
# C 三级全开    ：enable-local: true   enable-redis: true
```

跑前确认 `cache:shop:*` 有 14 个 key（缓存是热的）。C 组要在启动预热后 60 秒内开跑——`expireAfterWrite(120s)` 是固定值，14 个 key 会同时失效。

---

## 7. 常见坑（都踩过）

1. **`com.hmdp: debug` 会毁掉压测** —— 每次缓存命中打一行日志，4 万 QPS 下瓶颈变成磁盘 IO。
2. **JMeter 监听器跨轮次累加** —— 跑前 Ctrl+E，或者干脆只留 CLI 出的 HTML 报告。
3. **`.jtl` / `-o` 目录必须不存在** —— `rm -rf perf/*.jtl perf/report-*` 不能省。
4. **`intProp` 里不能写变量** —— XStream 反序列化阶段就 `parseInt`，会炸。必须用 `stringProp`。
5. **Git Bash 传中文参数会乱码** —— 命令行参数按 GBK 重编码，后端收到非法 UTF-8。用 `--data-binary @file`。
6. **CSV 的 `recycle` 必须 false** —— 设 true 会让同一 token 被复用，全变"重复下单"。
7. **token 里可能带 `\r`** —— Windows 换行的 CSV，读出来要 `tr -d '\r'`，否则 header 里混进回车，JWT 解析失败静默当未登录。
8. **限流开关忘记关** —— IP/GLOBAL 维度 50 次/120 秒，99% 请求会被拦，跑出来全是"抢券太频繁"。
9. **频繁变的券占库存** —— 每次跑都造新券会堆积，建议固定用一张 `VOUCHER_ID`。

---

## 8. 简历模板（数据跑出来后填）

> **完成 JMeter 性能压测与全链路验证**：商户详情三级缓存对照（60 并发，QPS
> 4,155 → 41,051，P99 34ms → 9ms），用 Little's Law 反推定位到仅查库路径的瓶颈
> 是 Hikari 连接池 10 而非 SQL；模拟 **N** 个独立用户秒杀下单，受理约 **X** QPS、
> P99 **Y** ms，对"库存不足/重复下单/被限流"与真异常做分层断言，真异常率 0%；
> 核验订单数 = 库存消耗量、库存非负、无重复下单、死信为 0、DB 与 Redis 库存一致；
> 并验证滑动窗口限流在 100 并发下通过数精确等于阈值、ZSet 计数不被拒绝请求污染。

**四个比数字更有价值的深度点：**

1. A 组瓶颈是 Hikari 10 连接而非 SQL —— 60 ÷ 0.013s ≈ 4,615 理论值，实测 4,155，吻合 90%。
2. 3% 错误率源自施压端 TIME_WAIT 端口耗尽 —— 堆栈全在 `org.apache.jmeter.*`，`netstat` 查到 18,097 条 TIME_WAIT。
3. 业务失败也是 HTTP 200 —— 必须用 JSON 断言分层，否则 0% 错误率毫无意义。
4. 受理与落库差一个数量级 —— MQ 削峰的代价是终态延迟，所以必须等队列归零再核验。

---

## 9. 分机压测（JMeter 放另一台机器）

1. 后端机器 `ipconfig` 记下 WLAN IP
2. 管理员 PowerShell 放行端口（**`-Profile Private`，不要对 Public 开放**）：
   ```powershell
   New-NetFirewallRule -DisplayName "hmdp-backend-8081" `
     -Direction Inbound -Protocol TCP -LocalPort 8081 `
     -Action Allow -Profile Private
   ```
3. 另一台机器验证连通：`Test-NetConnection -ComputerName <IP> -Port 8081`
4. 施压机也要扩端口范围、改 `jmeter.bat` 的 HEAP
5. 传 `BASE=http://<IP>:8081` 跑脚本

**注意**：走 WiFi 的话网络往返会进入响应时间（2~10ms 抖动）。三组的相对关系仍可信，但绝对数字不能和单机的直接比。要干净数字就用网线直连。
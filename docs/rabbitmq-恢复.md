# RabbitMQ 恢复手册（hmdianping）

> 场景：旧镜像/容器/配置全丢，重新拉镜像后需要把 RabbitMQ 恢复到
> 项目能跑的状态。本文覆盖「容器已跑起来」和「从零起容器」两种情况。

---

## 1. 结论先行：只需要配三样东西

项目对 RabbitMQ 的依赖只有这些（来自 `MqConstants` + `application.yaml`）：

| 配置项 | 值 | 谁在用 |
|---|---|---|
| 端口 | `5672`（AMQP）、`15672`（管理台） | `spring.rabbitmq` |
| 用户名 / 密码 | `hmdianping` / `123456` | 同上 |
| virtual-host | `/hmdianping` | 同上 |
| 用户权限 | `/hmdianping` 上 `configure/write/read` 全开 | 声明队列需要 configure |
| 用户标签 | `management` | 要登管理台的话 |

**交换机、队列、绑定一个都不用手动建。**

它们全在 `src/main/java/com/hmdp/config/RabbitMQConfig.java` 里用 `@Bean` 声明，
Spring Boot 启动时 `RabbitAdmin` 会自动下发 `exchange.declare` / `queue.declare` / `queue.bind`。

手动建反而有害：一旦参数对不上（比如忘了 `x-dead-letter-exchange`），
应用启动时会抛 `PRECONDITION_FAILED - inequivalent arg`，而且因为队列已存在，
应用不会自动修复，只能删队列重建。**所以不要手动建队列。**

---

## 2. 情况 A：容器已经跑起来，只差配置（你的情况）

在项目根目录执行：

```bash
bash deploy/init-rabbitmq.sh
bash deploy/verify-rabbitmq.sh
```

第一条是幂等的，可以反复跑，做三件事：建 vhost、建用户（已存在则重置密码）、授权。

> **如果你的容器名不是 `hmdp-rabbitmq`**（你是自己 `docker run` 起的），先看一眼：
>
> ```bash
> docker ps --format '{{.Names}}\t{{.Image}}\t{{.Ports}}'
> ```
>
> 然后用环境变量传进去：
>
> ```bash
> CONTAINER=你的容器名 bash deploy/init-rabbitmq.sh
> CONTAINER=你的容器名 bash deploy/verify-rabbitmq.sh
> ```

`verify` 会分四层检查：容器与端口 → 用户/vhost/权限 → 拓扑 → 端到端投递。
前两层是现在能过的；第三层（交换机/队列）要等 Spring Boot 启动一次才会出现，
所以第一次跑看到 `[INFO] 交换机不存在` 是正常的。

---

## 3. 情况 B：从零起容器（下次重装用）

```bash
docker compose -f deploy/docker-compose.yml up -d
bash deploy/init-rabbitmq.sh
bash deploy/verify-rabbitmq.sh
```

compose 已经把 `RABBITMQ_DEFAULT_USER/PASS/VHOST` 都设好了，所以 `init` 脚本
大部分步骤会显示「已存在，跳过」——这是预期行为，脚本的作用是保证最终状态一致，
而不是每次都从零创建。

**关键点是那个命名卷 `hmdp-rabbitmq-data`。** 容器删了数据不会丢。
真要彻底清空（比如想重新开始）才执行：

```bash
docker compose -f deploy/docker-compose.yml down -v
```

`-v` 会删卷，**队列积压的消息、用户、vhost、权限全部清空**，需要重跑 `init`。

---

## 4. 为什么不能用 guest 登录

`guest` 用户默认只能从 **localhost** 连接。你从 Windows 宿主机连 `localhost:5672`，
经过 Docker 端口映射进到容器里，来源 IP 已经不是容器的 localhost 了，
broker 会直接拒绝：

```
ACCESS_REFUSED - Login was refused using authentication mechanism PLAIN.
For details see the broker logfile.
```

所以必须建专用用户 `hmdianping`。这不是可选项，是硬性要求。

（只有一种情况需要开 `loopback_users.guest = false`：你想用 guest 调管理台的 HTTP API。
`deploy/rabbitmq.conf` 里留了这行注释，需要时取消注释。）

---

## 5. 应用侧配置（不用改，但要知道每一项为什么）

`src/main/resources/application.yaml`：

```yaml
spring:
  rabbitmq:
    host: 127.0.0.1
    port: 5672
    username: hmdianping
    virtual-host: /hmdianping
    password: 123456
    listener:
      simple:
        concurrency: 1
        max-concurrency: 1
        acknowledge-mode: manual
        prefetch: 1
```

| 配置 | 为什么是这个值 |
|---|---|
| `acknowledge-mode: manual` | 默认 `auto` 是框架收到就 ACK，业务处理失败消息也丢了。改成 manual 后必须代码里显式 `basicAck` |
| `prefetch: 1` | 一次只预取一条。设大了以后，一条处理失败时后续消息全堆在客户端内存，出问题不好恢复 |
| `concurrency: 1` | 单消费者。**这是压测时「受理 QPS 远高于落库速度」的直接原因**，见第 7 节 |

`host: 127.0.0.1` 是对的（RabbitMQ 在本机，MySQL/Redis/Canal 在虚拟机）。
如果哪天把 RabbitMQ 也挪进虚拟机，这里要改成 `192.168.100.128`。

---

## 6. 启动顺序与验收

### 正确顺序

1. 虚拟机：MySQL → Redis → Canal
2. 本机：RabbitMQ 容器
3. 本机：后端（IDEA）

**Canal 必须在后端启动前起好**，否则后端起不来会一直重连。

### 启动日志里要看到

```
[预热] 完成，共加载 14 条商户缓存
[预热] GEO 数据导入完成，共 14 个商户坐标
[预热] 完成，共加载 1 条优惠券缓存
[预热] 秒杀库存同步完成，共 1 条
```

RabbitMQ 相关没有专门日志（`RabbitAdmin` 声明是静默的）。要确认声明成功，
开管理台 http://localhost:15672 → Queues，应该看到：

| 队列 | 类型 | 参数 |
|---|---|---|
| `direct.seckill.queue` | classic | `x-dead-letter-exchange: hmdianping.dlx`、`x-dead-letter-routing-key: direct.seckill.dead` |
| `direct.seckill.dead.queue` | classic | — |

Exchanges 页应该看到 `hmdianping.direct` 和 `hmdianping.dlx`，类型都是 `direct`。

### 秒杀链路冒烟测试

```bash
# 1. 确认 Redis 有库存（没有先预热，否则秒杀直接 500）
redis-cli -h 192.168.100.128 -a 1234 GET seckill:stock:1

# 2. 抢一张
curl -X POST http://127.0.0.1:8081/voucher-order/seckill/1 \
  -H "authorization: <你的 token>"

# 3. 管理台看 direct.seckill.queue：Should be 0（消费者立刻消费掉）
#    看 direct.seckill.dead.queue：Should be 0（没有死信）

# 4. 确认订单落库
SELECT * FROM tb_voucher_order WHERE voucher_id = 1 ORDER BY id DESC LIMIT 1;
```

第 3 步如果主队列一直大于 0，说明消费者没起来（`@RabbitListener` 没注册成功，
通常是 `spring.rabbitmq` 连不上静默失败），看后端日志有没有
`Attempting to connect to: [127.0.0.1:5672]` 和后续的报错。

---

## 7. 排查表

| 现象 | 根因 | 怎么查 / 怎么修 |
|---|---|---|
| `ACCESS_REFUSED ... PLAIN` | 用了 guest，或密码不对 | `docker exec 容器 rabbitmqctl list_users user tags`，重跑 init 脚本 |
| `NOT_ALLOWED - vhost /hmdianping not found` | vhost 没建 | `rabbitmqctl list_vhosts`，重跑 init |
| `ACCESS_REFUSED - access to vhost '/hmdianping' refused for user 'hmdianping'` | 权限没配 | `rabbitmqctl list_permissions -p /hmdianping`，重跑 init |
| 启动报 `PRECONDITION_FAILED - inequivalent arg 'x-dead-letter-exchange'` | 之前手动建过队列，参数不一致 | 管理台删掉 `direct.seckill.queue` 再启动，让它自动重建 |
| 主队列积压不降 | 消费者没注册 / 消费卡住 | 后端日志搜 `Consumer`；管理台 Consumers 页应有 1 个消费者 |
| 死信队列有消息 | 消费反复失败 | 看后端日志 `重试次数已达上限(3)`，再顺着 orderId 查 DB |
| 管理台打不开 | 15672 没映射 / 容器没起 | `docker port 容器`、`docker logs --tail 50 容器` |
| 压测时受理 QPS 突然掉到 0，无异常日志 | broker 内存水位触发流控（blocking） | 管理台 Connections 显示 `blocking`；调高 `vm_memory_high_watermark` 或清理积压 |
| 应用起来但秒杀报 500 | `seckill:stock:{id}` 不存在 → Lua 里 `tonumber(false)` 报错 | 重启应用（`VoucherRedisHandler` 会同步），或 `SET seckill:stock:{id} <库存>` |

---

## 8. 与压测方案的衔接（重要）

`docs/压测方案.md` 的场景 5（秒杀全链路）依赖 RabbitMQ，有两个必须先知道的事实：

**① 消费端是单线程**（`concurrency: 1` + `prefetch: 1`）。
受理侧只做「Lua 预扣 + 发 MQ」，可能是每秒几百单；
落库侧单消费者每秒几十单。两者差一个数量级，所以压测中会看到主队列积压几千条。

**这不是 bug，是设计的取舍**（削峰填谷）。但核验终态时必须：

> **等 `direct.seckill.queue` 的 Ready 归 0 再查 DB**，不能压完立刻查。

**② 内存水位会干扰 result。**
消息大量堆积时，broker 可能触发流控，表现为受理 QPS 突然归零、日志无异常。
排查方法：管理台 → Connections，看连接是否标了 `blocking`。
压测期间要么调高水位（`deploy/rabbitmq.conf` 里有注释掉的配置），
要么在压测报告里把这条列为变量。

---

## 9. 文件清单

| 文件 | 作用 |
|---|---|
| `deploy/docker-compose.yml` | 容器定义（3.13-management、命名卷、healthcheck） |
| `deploy/rabbitmq.conf` | 补充配置，默认全注释，按需开 |
| `deploy/init-rabbitmq.sh` | 建 vhost / 用户 / 权限，幂等 |
| `deploy/verify-rabbitmq.sh` | 四层验证，失败项会指出具体修法 |
| `docs/rabbitmq-恢复.md` | 本文 |

**不要提交的是**：容器里的数据（在 Docker 卷里，不在项目目录）。

---

## 10. 一句话记住

> RabbitMQ 恢复 = **建 vhost + 建用户 + 授权** 三步，队列交给 Spring 声明。
> 不能用 guest，因为端口映射后来源不是 localhost。
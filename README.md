# 黑马点评（hm-dianping）

## 项目简介

黑马点评是一个基于 Spring Boot 的本地生活服务平台（商户点评 + 优惠券秒杀），在经典单体项目基础上做了系统的后端强化：用 Redis + Caffeine 构建多级缓存解决缓存穿透/击穿/雪崩，用 Redis Lua 脚本 + RabbitMQ 实现高并发秒杀的原子预扣与异步落库，用 Redisson 分布式锁、布隆过滤器、Canal binlog 同步、JWT 双 Token 认证等手段强化一致性、安全性与并发能力，并接入 LangChain4j 大模型实现带 Function Calling 的智能客服助手。项目配套 JMeter 压测与竞态测试，是一套面向面试与工程实践的后端强化项目。

## 技术栈

| 层次 | 技术 | 用途 |
| --- | --- | --- |
| 基础框架 | Spring Boot 2.3.12、Spring MVC、MyBatis-Plus 3.4.3、Lombok、Hutool | 单体应用骨架、ORM、通用工具 |
| 数据存储 | MySQL 5.7、Redis（Lettuce 连接池） | 业务主库、缓存/分布式结构 |
| 多级缓存 | Caffeine 2.9.2（L1 进程内）+ Redis（L2 分布式）、Canal 1.1.7（binlog 同步） | 热点数据加速、多实例本地缓存一致性 |
| 分布式锁 | Redisson 3.13.6（看门狗自动续期） | 一人一单、全局锁 |
| 消息队列 | RabbitMQ（spring-boot-starter-amqp） | 秒杀下单异步化、失败重试与死信队列 |
| 安全认证 | JWT（jjwt 0.11.2）、ThreadLocal（UserHolder）、Redis Hash 会话 | 免状态登录、用户上下文隔离 |
| 缓存防护 | 布隆过滤器（Redisson RBloomFilter）、逻辑过期 + 互斥锁 | 防缓存穿透、防击穿 |
| AI 能力 | LangChain4j 0.35.0 + OpenAI 兼容协议、Redis 会话记忆 | 智能客服、Function Calling 工具调用 |
| 工程化 | AOP（限流切面）、JMeter 压测、Docker Compose（RabbitMQ 部署） | 限流、压测验证、中间件编排 |

## 项目功能

### 1. 用户与认证
- 短信验证码登录、JWT 令牌签发与校验、ThreadLocal 保存当前用户上下文；
- 令牌刷新与黑名单注销方案、Redis 会话存储、签到与连续签到统计。

### 2. 商户浏览与多级缓存
- 商户详情查询：Redis + Caffeine 两级缓存、布隆过滤器防穿透、逻辑过期 + 互斥锁防击穿、TTL 随机打散防雪崩；
- 按类型/名称查店、基于 Redis GEO 的附近商户搜索；
- Canal 监听 binlog 同步多实例本地缓存，保证最终一致。

### 3. 优惠券与秒杀
- 优惠券列表、详情与库存查询；
- 秒杀链路：Lua 脚本原子完成库存预扣与一人一单判重 → RabbitMQ 异步落库 → 消费者事务内扣库存 + 插单；
- 幂等四层防护（Lua 判重、前置状态检查、唯一索引、条件更新）、失败重试 3 次后进死信队列；
- 订单支付（status CAS）、取消、15 分钟超时自动关单与库存回补。

### 4. 社交互动
- 博客发布、点赞（Sorted Set）、按关注流拉取、热门博客；
- 关注/取关、共同关注、关注状态判断；
- 博客评论、图片上传。

### 5. 智能客服（Agent）
- 基于 LangChain4j 的对话助手，Redis 存储会话记忆、按用户隔离；
- Function Calling 注册 5 个只读查询工具：店铺详情、按类型查店、按名称搜店、附近店铺、店铺优惠券；
- 只读边界 + 非空收口 + 参数 String 化，保证工具调用稳定可靠。

### 6. 工程与可观测
- AOP 滑动窗口限流切面（可开关）；
- JMeter 压测方案与结果记录（缓存对照、限流、Canal 延迟等）；
- RabbitMQ 死信队列与 Docker Compose 一键部署脚本。

## 目录结构

```
src/main/java/com/hmdp/
├── agent/          # 智能客服：对话接口、工具集、Redis 会话记忆
├── aspect/         # AOP 限流切面
├── cache/          # 缓存处理器（商户/优惠券）
├── config/         # Redis、Redisson、RabbitMQ、Caffeine、MVC、LangChain4j 等配置
├── controller/     # REST 接口层
├── entity/ dto/    # 实体与传输对象
├── mapper/ service/# 数据访问与业务层
├── task/           # 定时任务（超时关单）
└── utils/          # 缓存客户端、JWT、ID 生成器、ThreadLocal 工具等
```

## 启动说明

1. 准备 MySQL、Redis、RabbitMQ 环境，按需启动 Canal（本地缓存同步依赖）；
2. 修改 `src/main/resources/application.yaml` 中的数据库、Redis、RabbitMQ 连接信息及 AI 密钥；
3. 执行 `src/main/resources/db/hmdp.sql` 初始化数据库；
4. 运行 `HmDianPingApplication`，服务默认端口 `8081`。

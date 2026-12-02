# #17 支付 vs 关单 竞态测试 · 存档（2026-11-18 暂停）

## 状态

**暂停，未执行。** 用户判断步骤过多，决定先跳过，转向 #8 缓存压测。

## 结论（已完成的部分：代码审阅）

代码是**正确**的，并发下不会出现「既支付又取消」。理论依据：

- `payOrder` 落点：`UPDATE ... SET status=2 WHERE id=? AND user_id=? AND status=1`
- `closeTimeoutOrders` 落点：`UPDATE ... SET status=4 WHERE id=? AND status=1`
- 两者条件都含 `status=1`，InnoDB 行锁串行化，后执行者匹配 0 行
- `restoreStock` 只在关单 CAS 成功时调用，支付赢了就永远走不到

所以简历上可以直接写这个设计，不跑测试也站得住。跑测试只是为了留证据。

## 已准备好的文件（未使用，可直接复用）

- `01-reset.sql` — 查基线 / 查干扰单 / 造单（59 秒前，留 3 秒余量）
- `race.sh` — 两个 curl 后台进程 + wait，微秒级并发启动
- `02-verify.sql` — 订单状态 + 库存差值 + 判定矩阵
- `README.md` — 完整流程与恢复清单

## 若将来重启此测试，必须注意

1. `RedisConstants.ORDER_PAY_TIMEOUT_MINUTES` 当前源码值是 **1L**，不是文档里的 15L。跑完必须改回 **15L**（1 分钟关单是线上事故级配置）
2. 跑前临时注掉 `OrderTimeoutTask` 的 `@Scheduled`，否则定时任务会抢先关单
3. `/voucher-order/**` 不在拦截器白名单，两个请求都要带 `authorization` 头
4. 测试数据不扣库存，关单赢了会让库存净涨 1，跑完 DB 和 Redis 都要减回去
5. `seckill:order:1` Set 里残留的 userId 1029 要 `SREM`，否则后续抢券被判重复下单
6. `restoreStock` 的 `INCR` 会在键不存在时造出库存=1 的键（见项目记忆 restore-stock-incr-bug，未修复）

## 测试参数备忘

- 订单号：661488395955994625
- userId：1029
- 券 id：1
- 后端端口：8081（直连，绕过 nginx）
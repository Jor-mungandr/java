# #17 支付 vs 关单 竞态测试

## 为什么不用 Apifox

Apifox 的测试场景中，步骤是**串行执行**的。就算用「性能测试」设并发数 2，
每个并发用户也是各自把整个场景从头跑到尾，pay 和 close 永远不会同时落到同一张订单上。
「性能测试」能并行的只是**同一个接口打 N 次**（所以那个限流测试能做），
不是两个不同接口同时打一次。

本目录用两个 curl 后台进程 + `wait`，两个请求的启动间隔在微秒级。

## 前置条件

1. 后端已启动（`server.port: 8081`）
2. **临时注掉 `OrderTimeoutTask` 上的 `@Scheduled`**
   否则定时任务每 60 秒扫一次，会抢先关掉你的测试单，
   `test/close-timeout` 返回「关闭订单数=0」，误判成失败
3. 拿到 JWT：

   ```bash
   redis-cli -h 192.168.100.128 -p 6379 -a 1234 hget login:token:1029 jwttoken
   ```

   `/voucher-order/**` 不在拦截器白名单里，没 token 直接 401。

## 单轮流程

```bash
# 1. 造单（每轮都跑一次，因为上一轮跑完订单状态就变了）
mysql -h 192.168.100.128 -uroot -p123456 heima < 01-reset.sql

# 记下这里输出的 db_stock_before，稍后填进 02-verify.sql
redis-cli -h 192.168.100.128 -p 6379 -a 1234 GET seckill:stock:1   # 记下 Redis 基线

# 2. 等 3 秒，让订单真正超过 60 秒阈值
sleep 3

# 3. 并发打两个接口
export TOKEN='<你的 JWT>'
bash race.sh

# 4. 校验
#    把 01 里查到的 stock 填进 02-verify.sql 第 1 行，然后
mysql -h 192.168.100.128 -uroot -p123456 heima < 02-verify.sql
redis-cli -h 192.168.100.128 -p 6379 -a 1234 GET seckill:stock:1
```

连跑 5 轮：每轮从第 1 步开始，不要跳过造单。
每轮结束后库存会涨 1（如果关单赢），所以每轮的 `db_stock_before` 都要重新查。

## 判定标准

| status | DB 库存差值 | 判定 |
|---|---|---|
| 2 | 0 | 合格：支付赢 |
| 4 | +1 | 合格：关单赢 |
| 2 | +1 | 不合格：既支付又补库存 |
| 4 | 0 | 不合格：取消但没回补 |
| 其他 | 任意 | 需人工确认 |

5 轮应该 5 轮都合格。理论依据：pay 和 close 的落点都是
`UPDATE ... WHERE id=? AND status=1`，InnoDB 行锁串行化，
后执行的一定匹配 0 行，`restoreStock` 只在关单 CAS 成功时才会调用。

## 跑完必须恢复

1. `RedisConstants.ORDER_PAY_TIMEOUT_MINUTES` 改回 `15L`
   （现在源码里是 `1L`，这是线上事故级配置，不能留）
2. 恢复 `OrderTimeoutTask` 的 `@Scheduled` 注解
3. 删除 `VoucherOrderController.testCloseTimeout()` 临时接口
4. 删测试单：

   ```sql
   DELETE FROM tb_voucher_order WHERE id = 661488395955994625;
   ```

5. 把库存减回去（DB 和 Redis 都要减，减多少看累计涨了多少）：

   ```sql
   UPDATE tb_seckill_voucher SET stock = stock - 5 WHERE voucher_id = 1;  -- 5 轮
   ```

   ```bash
   redis-cli -h 192.168.100.128 -p 6379 -a 1234 DECRBY seckill:stock:1 5
   ```

   另外 `seckill:order:1` 这个 Set 里可能残留 userId 1029，
   不删的话该用户后续抢券会被判「重复下单」：

   ```bash
   redis-cli -h 192.168.100.128 -p 6379 -a 1234 SREM seckill:order:1 1029
   ```
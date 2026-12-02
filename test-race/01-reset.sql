-- ============================================================
-- #17 支付 vs 关单 竞态测试 · 造单前准备
-- 每跑一轮前都要执行一次（脚本只做单轮，避免连跑时库存校验错位）
-- 执行方式：mysql -h 192.168.100.128 -uroot -p123456 heima < 01-reset.sql
-- 或在 MySQL 客户端里整段粘贴执行
-- ============================================================

-- ------------------------------------------------------------
-- 1. 基线：把 db_stock_before 记下来，跑完要比对
-- ------------------------------------------------------------
SELECT voucher_id, stock AS db_stock_before
FROM tb_seckill_voucher
WHERE voucher_id = 1;

-- Redis 侧基线（在 redis-cli 里执行）：
--   GET seckill:stock:1
--   记下这个值，跑完要比对

-- ------------------------------------------------------------
-- 2. 干扰排查：除本次测试单外，不应有其他陈旧未支付单
--    这个数必须是 0。不是 0 说明库里有别超时单，
--    它们会被 test/close-timeout 一起关掉并补库存，库存差值就乱了
-- ------------------------------------------------------------
SELECT COUNT(*) AS other_stale_orders
FROM tb_voucher_order
WHERE status = 1
  AND create_time < DATE_SUB(NOW(), INTERVAL 1 MINUTE)
  AND id <> 661488395955994625;

-- ------------------------------------------------------------
-- 3. 造单
--    create_time 设为 59 秒前 —— 等 3 秒后就真正超过 1 分钟阈值
--    status=1 未支付，pay_type=1 余额支付
--    先删掉同 id 的残留行，以及 1029 对券 1 的其他订单
--    （uk_user_voucher 唯一索引不允许同一 user+voucher 有两行）
-- ------------------------------------------------------------
DELETE FROM tb_voucher_order
 WHERE id = 661488395955994625
    OR (user_id = 1029 AND voucher_id = 1);

INSERT INTO tb_voucher_order (id, user_id, voucher_id, pay_type, status, create_time)
VALUES (661488395955994625, 1029, 1, 1, 1, DATE_SUB(NOW(), INTERVAL 59 SECOND));

-- ------------------------------------------------------------
-- 4. 确认造单成功：status 必须是 1，create_time 必须是 59 秒前左右
-- ------------------------------------------------------------
SELECT id, user_id, voucher_id, status, create_time
FROM tb_voucher_order
WHERE id = 661488395955994625;

-- 看到 status=1 后，等 3 秒，再执行 race.sh
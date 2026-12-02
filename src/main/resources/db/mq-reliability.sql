-- ============================================================
-- 方案 B · MQ 可靠性改造 —— 数据库变更
-- 执行前请务必先跑第 1 步的检查，有重复数据必须先清理！
-- ============================================================

-- ------------------------------------------------------------
-- 第 1 步：检查是否已存在重复订单（一人多单）
-- 如果有结果，必须先清理，否则第 2 步的 ALTER 会失败
-- ------------------------------------------------------------
SELECT user_id, voucher_id, COUNT(*) AS cnt
FROM tb_voucher_order
GROUP BY user_id, voucher_id
HAVING cnt > 1;

-- 如果上面查出了重复，用下面这条保留每个 (user_id, voucher_id)
-- 组合里 id 最小的一条，其余删除（执行前请备份！）
-- DELETE o1 FROM tb_voucher_order o1
-- INNER JOIN tb_voucher_order o2
--   ON o1.user_id = o2.user_id
--  AND o1.voucher_id = o2.voucher_id
--  AND o1.id > o2.id;

-- ------------------------------------------------------------
-- 第 2 步：加唯一索引（幂等的最后一道防线）
-- 作用：
--   1. 防一人多单（业务规则）
--   2. 并发下重复插入时抛 DuplicateKeyException，
--      消费者捕获后按「幂等成功」处理并 ACK
-- ------------------------------------------------------------
ALTER TABLE tb_voucher_order
    ADD UNIQUE KEY uk_user_voucher (user_id, voucher_id);

-- ------------------------------------------------------------
-- 第 3 步：验证索引已创建
-- ------------------------------------------------------------
SHOW INDEX FROM tb_voucher_order WHERE Key_name = 'uk_user_voucher';
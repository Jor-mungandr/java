-- ============================================================
-- #17 竞态测试 · 结果校验
-- 在 01-reset.sql 里查到的 db_stock_before 填进下面第 1 行
-- ============================================================

SET @db_stock_before = 100;   -- ← 改成 01-reset.sql 查到的值

-- ------------------------------------------------------------
-- 1. 订单最终状态
-- ------------------------------------------------------------
SELECT id,
       status,
       CASE status
           WHEN 2 THEN '已支付（支付赢）'
           WHEN 4 THEN '已取消（关单赢）'
           ELSE    '异常状态'
       END AS status_desc,
       pay_time,
       create_time
FROM tb_voucher_order
WHERE id = 661488395955994625;

-- ------------------------------------------------------------
-- 2. DB 库存差值
--    期望：status=2 → 差 0（没补）
--          status=4 → 差 +1（补了一次）
-- ------------------------------------------------------------
SELECT stock AS db_stock_after,
       stock - @db_stock_before AS db_delta,
       CASE
           WHEN stock - @db_stock_before = 0 THEN '未补库存'
           WHEN stock - @db_stock_before = 1 THEN '补了 1 次'
           WHEN stock - @db_stock_before > 1 THEN '【错误】补了多次'
           ELSE '【错误】库存减少'
       END AS db_delta_desc
FROM tb_seckill_voucher
WHERE voucher_id = 1;

-- ------------------------------------------------------------
-- 3. 判定表
--    status=2 且 db_delta=0  → 支付赢，合格
--    status=4 且 db_delta=1  → 关单赢，合格
--    status=2 且 db_delta=1  → 不合格（既支付又补库存）
--    status=4 且 db_delta=0  → 不合格（取消了但库存没回）
--    其他                    → 需人工看
-- ------------------------------------------------------------
SELECT o.status,
       o.status AS s,
       v.stock - @db_stock_before AS d,
       CASE
           WHEN o.status = 2 AND v.stock - @db_stock_before = 0
               THEN '✅ 合格：支付赢，库存未变'
           WHEN o.status = 4 AND v.stock - @db_stock_before = 1
               THEN '✅ 合格：关单赢，库存 +1'
           WHEN o.status = 2 AND v.stock - @db_stock_before = 1
               THEN '❌ 不合格：既支付又补了库存'
           WHEN o.status = 4 AND v.stock - @db_stock_before = 0
               THEN '❌ 不合格：取消了但库存没回补'
           WHEN v.stock - @db_stock_before > 1
               THEN '❌ 不合格：库存被重复补了多次'
           ELSE '⚠️ 需人工确认'
       END AS verdict
FROM tb_voucher_order o
JOIN tb_seckill_voucher v ON v.voucher_id = o.voucher_id
WHERE o.id = 661488395955994625;

-- ------------------------------------------------------------
-- 4. Redis 库存（在 redis-cli 里执行，手工比对）
--    GET seckill:stock:1
--    期望：与 DB 镜像一致（status=2 时不增；status=4 时 +1）
--    注意：若这个 key 跑之前不存在，INCR 会造出值=1 的键，
--          那是 restoreStock 的已知隐患，见项目记忆
-- ------------------------------------------------------------
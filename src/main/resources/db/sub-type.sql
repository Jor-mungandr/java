-- ============================================================
-- 二级分类改造（B 方案）
--
-- 背景：现有 tb_shop_type 只有一级分类（美食/KTV/美容...），
-- 用户说"火锅"时无法匹配。本脚本新增二级分类能力。
--
-- 设计：
--   tb_shop_type 增加 parent_id 字段（0 = 一级分类）
--   tb_shop 增加 sub_type_id 字段（指向二级分类，可空）
--   一级分类查询逻辑不受影响，二级分类是新增能力
--
-- 分类依据：按现有商户名称中明确出现的品类打标，不主观臆断
-- ============================================================

-- ---------- 1. 加字段 ----------
ALTER TABLE tb_shop_type
    ADD COLUMN parent_id BIGINT(20) UNSIGNED NOT NULL DEFAULT 0 COMMENT '父分类id，0表示一级分类' AFTER sort;

ALTER TABLE tb_shop
    ADD COLUMN sub_type_id BIGINT(20) UNSIGNED NULL DEFAULT NULL COMMENT '二级分类id' AFTER type_id;

-- ---------- 2. 插入二级分类（parent_id=1，即「美食」下） ----------
-- id 从 100 起，避免和一级分类（1-10）冲突
INSERT INTO tb_shop_type (id, name, icon, sort, parent_id, create_time, update_time) VALUES
(101, '火锅',   '/types/hg.png',  1, 1, NOW(), NOW()),
(102, '烧烤',   '/types/sk.png',  2, 1, NOW(), NOW()),
(103, '日料',   '/types/rl.png',  3, 1, NOW(), NOW()),
(104, '烤鱼',   '/types/ky.png',  4, 1, NOW(), NOW()),
(105, '茶餐厅', '/types/ccy.png', 5, 1, NOW(), NOW()),
(106, '江浙菜', '/types/jzc.png', 6, 1, NOW(), NOW()),
(107, '西餐',   '/types/xc.png',  7, 1, NOW(), NOW());

-- ---------- 3. 给现有商户打标 ----------
-- 依据：商户名称中明确出现的品类
UPDATE tb_shop SET sub_type_id = 105 WHERE id = 1;  -- 103茶餐厅      → 茶餐厅
UPDATE tb_shop SET sub_type_id = 101 WHERE id = 2;  -- 蔡馬洪涛…铜锅涮羊肉 → 火锅（涮肉属火锅）
UPDATE tb_shop SET sub_type_id = 106 WHERE id = 3;  -- 新白鹿餐厅      → 江浙菜
UPDATE tb_shop SET sub_type_id = 107 WHERE id = 4;  -- Mamala         → 西餐
UPDATE tb_shop SET sub_type_id = 101 WHERE id = 5;  -- 海底捞火锅      → 火锅
UPDATE tb_shop SET sub_type_id = 101 WHERE id = 6;  -- 幸福里老北京涮锅 → 火锅
UPDATE tb_shop SET sub_type_id = 104 WHERE id = 7;  -- 炉鱼           → 烤鱼
UPDATE tb_shop SET sub_type_id = 103 WHERE id = 8;  -- 浅草屋寿司      → 日料
UPDATE tb_shop SET sub_type_id = 101 WHERE id = 9;  -- 羊老三羊蝎子火锅 → 火锅

-- KTV 类（10-14）无二级细分，sub_type_id 保持 NULL

-- ---------- 4. 验证 ----------
-- 查看分类树
-- SELECT * FROM tb_shop_type ORDER BY parent_id, sort;
-- 查看打标结果
-- SELECT s.id, s.name, t1.name AS 一级分类, t2.name AS 二级分类
-- FROM tb_shop s
-- LEFT JOIN tb_shop_type t1 ON s.type_id = t1.id
-- LEFT JOIN tb_shop_type t2 ON s.sub_type_id = t2.id;
-- 回补秒杀库存（自愈式）
--
-- ============ 为什么需要这个脚本 ============
-- 原实现用 Redis 的 INCR 回补库存。INCR 在 key 不存在时会先置 0 再加 1，
-- 凭空造出一个「库存=1」的 key。
--
-- 危害不是超卖（DB 的 gt("stock",0) 保证了不会减成负数），而是：
--   设 key 丢失时 DB 库存为 D0，则此后恒有 R = D - D0。
--   只要 D0 > 0，Redis 就会长期少报库存 —— 那些真实库存永远卖不出去，
--   直到应用重启从 DB 重新预热。而且整个过程没有任何报错，故障被完全掩盖。
--   特例：D0 == 0 时 R == D 完全一致，看似正常，最危险。
--
-- ============ 自愈策略 ============
-- key 不存在说明 Redis 状态已丢失。DB 是权威数据源，直接用它重建：
--   - 不存在 → SET 成 DB 当前库存，返回 -1（表示"已重建"）
--   - 存在   → INCRBY 回补，返回 1
--
-- 调用方必须在「DB 已经 +1 之后」再调用本脚本，并传入 DB 的最新库存，
-- 这样重建出来的值才与 DB 一致。
--
-- KEYS[1] : seckill:stock:{voucherId}
-- ARGV[1] : 回补数量（通常为 1）
-- ARGV[2] : DB 当前库存（重建时使用）
--
-- 返回：1 = 正常回补；-1 = key 缺失，已用 DB 值重建；0 = DB 库存未知，未处理

if redis.call('EXISTS', KEYS[1]) == 0 then
    local dbStock = tonumber(ARGV[2])
    if dbStock == nil then
        -- 调用方没提供 DB 库存，无法重建。保持 key 不存在，
        -- 让 seckill.lua 里的 tonumber(get) 得到 nil 并立即报错，
        -- 把故障暴露出来而不是继续静默下去。
        return 0
    end
    redis.call('SET', KEYS[1], dbStock)
    return -1
end

redis.call('INCRBY', KEYS[1], tonumber(ARGV[1]))
return 1
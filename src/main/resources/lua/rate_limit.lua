-- 多维度滑动窗口限流（Redis ZSet 实现）
--
-- KEYS[1..n] : 各维度限流 key（如 rate:global:seckill, rate:user:123, rate:ip:1.2.3.4）
-- ARGV[1]    : 当前时间戳（毫秒）
-- ARGV[2]    : 窗口大小（毫秒）
-- ARGV[3]    : 窗口内允许的最大请求数
-- ARGV[4]    : 本次请求唯一成员标识（时间戳-uuid）
--
-- 返回：0 = 全部通过放行；i = 第 i 个维度超限（1-based）
--
-- ============ 为什么必须两阶段 ============
-- 如果逐维度「检查+写入」，那么当 USER 通过、GLOBAL 拒绝时，
-- USER 的 ZADD 已经发生了 —— 用户会为一次「因系统繁忙被拒」
-- 的请求白白消耗自己的配额，最终比应得的更早触发个人限流。
-- 因此必须：先对所有维度做只读检查，全部通过后才统一写入。
--
-- 注意：阶段一里的 ZREMRANGEBYSCORE 是清理过期记录，不消耗配额，
-- 放在检查阶段执行是安全的（幂等，且只删窗口外的数据）。

local now    = tonumber(ARGV[1])
local window = tonumber(ARGV[2])
local limit  = tonumber(ARGV[3])
local member = ARGV[4]

-- 阶段一：逐维度只读检查
for i = 1, #KEYS do
    local key = KEYS[i]
    -- 清理滑出窗口的旧记录（不消耗配额，可安全放在检查阶段）
    redis.call('ZREMRANGEBYSCORE', key, 0, now - window)
    local count = redis.call('ZCARD', key)
    if count >= limit then
        return i      -- 该维度超限，直接返回，不写入任何 key
    end
end

-- 阶段二：全部通过，统一写入
for i = 1, #KEYS do
    local key = KEYS[i]
    redis.call('ZADD', key, now, member)
    redis.call('PEXPIRE', key, window)
end

return 0
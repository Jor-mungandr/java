#!/usr/bin/env bash
# ============================================================
# 秒杀压测一键准备 + 执行
#
# 做的事（按顺序）：
#   1. 检查依赖：后端可达、tokens.csv 行数够、限流已关
#   2. 造一张秒杀券（库存 = 用户数）—— 传了 VOUCHER_ID 则跳过，复用旧券
#   3. 预热 Redis 库存（同时清 seckill:order，等于重置一人一单标记）
#   4. 跑 JMeter
#   5. 提示核验 SQL
#
# 用法：
#   bash perf/seckill-run.sh                    # 默认 1000 用户，每次造新券
#   USERS=5000 bash perf/seckill-run.sh         # 5000 用户
#   VOUCHER_ID=20 bash perf/seckill-run.sh      # 复用 20 号券，不造新券
#
# 两种压测模式：
#   次数模式（默认）：THREADS x LOOPS，跑完就停。用来验证终态一致性
#                     （N 个独立用户下单 -> 订单数/库存/一人一单全对得上）
#   时长模式：DURATION=60，线程无限循环跑满 60 秒。用来测稳态吞吐和 P99
#             必须配 REUSE=1，否则 token 会被耗光
#
# 反复压同一张券：传 VOUCHER_ID 即可。每次 preheat 会把 Redis 库存重置回
# 数据库里的 stock，并清空 seckill:order 标记 —— 但**数据库里的订单和库存不会
# 自动回滚**。要连跑多轮，每轮之前先执行 seckill-run.sh 第 5 步打印的 reset SQL。
#
# 环境变量：
#   BASE        后端地址，默认 http://127.0.0.1:8081
#   TOKEN       调预热接口用的 token（默认取 tokens.csv 第 2 行）
#   USERS       用户数 / 库存数，默认 1000
#   THREADS     并发线程数，默认 500
#   STOCK       库存，默认等于 USERS
#   VOUCHER_ID  复用已存在的券；不传则新建
#   DURATION    时长模式秒数；传了则忽略 USERS/LOOPS（默认 0 = 次数模式）
#   RAMPUP      线程启动耗时（秒），默认 0 = 同时启动。高并发下建议设 10~30
#               避免瞬时 500 个 TCP 建连被内核拒绝（Windows 会回 RST）
# ============================================================
set -uo pipefail

BASE="${BASE:-http://127.0.0.1:8081}"
USERS="${USERS:-1000}"
THREADS="${THREADS:-500}"
STOCK="${STOCK:-$USERS}"
VOUCHER_ID="${VOUCHER_ID:-}"
DURATION="${DURATION:-0}"
RAMPUP="${RAMPUP:-0}"
CSV="perf/tokens.csv"

fail() { echo "[FAIL] $*"; exit 1; }
warn() { echo "[WARN] $*"; }
info() { echo "[INFO] $*"; }

# ---------- 1. 前置检查 ----------
echo "===== 1/5 前置检查 ====="
command -v jmeter >/dev/null 2>&1 || fail "jmeter 不在 PATH 里"
[ -f "$CSV" ] || fail "$CSV 不存在，先在 IDEA 里跑 UserLoginBatch"
[ "$(wc -l < "$CSV")" -gt 1 ] || fail "$CSV 只有表头，没有 token"

TOKEN_ROWS=$(( $(wc -l < "$CSV") - 1 ))

if [ "$DURATION" != "0" ]; then
    # 时长模式：线程无限循环，token 会被反复消耗。
    # CSV 设的是 recycle=false + stopThread=true，token 用完线程就退出了，
    # 所以时长模式下实际能跑多久取决于 token 数量。
    LOOPS=-1
    NEED=$TOKEN_ROWS
    info "【时长模式】${THREADS} 线程跑 ${DURATION} 秒，Ramp-Up ${RAMPUP}s"
    info "tokens.csv 有 $TOKEN_ROWS 个 token，最多发 $TOKEN_ROWS 个请求"
    warn "时长模式下 token 不复用，跑完 $TOKEN_ROWS 个就停，可能跑不满 $DURATION 秒"
else
    # 次数模式：用 loops 精确控制总量，验证终态一致性
    LOOPS=$(( (USERS + THREADS - 1) / THREADS ))
    NEED=$(( THREADS * LOOPS ))
    info "【次数模式】$THREADS 线程 x $LOOPS 次 = $NEED 个请求，Ramp-Up ${RAMPUP}s"
    [ "$TOKEN_ROWS" -ge "$NEED" ] || fail "token 不够。要么扩 tb_user 重跑 UserLoginBatch，要么调小 USERS/THREADS"
fi

TOKEN="${TOKEN:-$(sed -n '2p' "$CSV" | tr -d '\r')}"
CODE=$(curl -s -o /dev/null -w '%{http_code}' "$BASE/user/me" -H "authorization: $TOKEN")
[ "$CODE" = "200" ] || fail "后端不可达或 token 失效（/user/me 返回 $CODE）。检查后端是否起来、token 是否过期"
info "后端可达，token 有效"

# 限流必须关掉，否则 IP/GLOBAL 维度会拦掉 99% 请求，跑出来的全是「抢券太频繁」
warn "确认 application.yaml 里 hmdp.rate-limit.enabled: false 且【已重启后端】"
read -r -p "已确认？按回车继续，Ctrl+C 退出: " _

# ---------- 2. 造券 ----------
echo
if [ -n "$VOUCHER_ID" ]; then
    echo "===== 2/5 复用已有秒杀券 ====="
    info "VOUCHER_ID=$VOUCHER_ID（跳过造券）"
    # 复用时要确认券真的存在，否则后面预热会拿到「秒杀券不存在」
    CHECK=$(curl -s "$BASE/voucher/list/1" -H "authorization: $TOKEN")
    echo "$CHECK" | grep -q "\"id\":$VOUCHER_ID[^0-9]" \
        || warn "在 shop 1 的券列表里没找到 $VOUCHER_ID，若预热失败请确认券所属店铺"
    warn "注意：复用旧券时，数据库里的历史订单不会自动清理"
    warn "     每轮开跑前先执行第 5 步打印的 reset SQL，否则订单数会累加"
else
    echo "===== 2/5 造秒杀券 ====="
    # 不要把 JSON 直接写在 -d 后面：Git Bash 在 Windows 上会把命令行里的中文
    # 按 GBK(936) 重新编码，后端收到非法 UTF-8 字节，Jackson/MySQL 直接抛异常，
    # 被 WebExceptionAdvice 包成「服务器异常」。
    # 写进临时文件再用 -d @file，字节原样传输，绕开命令行代码页。
    BODY_FILE="$(mktemp)"
    trap 'rm -f "$BODY_FILE"' EXIT
    cat > "$BODY_FILE" <<JSON
{"shopId":1,"title":"loadtest","subTitle":"${STOCK}","rules":"",
 "payValue":100,"actualValue":1000,"type":1,"stock":${STOCK},
 "beginTime":"2026-01-01T00:00:00","endTime":"2030-12-31T23:59:59"}
JSON

    RESP=$(curl -s -X POST "$BASE/voucher/seckill" \
      -H "Content-Type: application/json; charset=UTF-8" \
      -H "authorization: $TOKEN" \
      --data-binary "@$BODY_FILE")
    echo "  $RESP"
    VOUCHER_ID=$(echo "$RESP" | sed -n 's/.*"data":\([0-9]*\).*/\1/p')
    [ -n "$VOUCHER_ID" ] || fail "造券失败，响应里没有 data 字段。看后端控制台的异常堆栈"
fi
info "voucherId = $VOUCHER_ID"

# ---------- 3. 预热 ----------
echo
echo "===== 3/5 预热 Redis 库存 ====="
PRE=$(curl -s -X POST "$BASE/voucher-order/preheat/$VOUCHER_ID" -H "authorization: $TOKEN")
echo "  $PRE"
# 以接口返回的 success 为准，不匹配中文文案（Windows 下编码可能不一致）。
# 注意 data 里也可能出现 "true"，所以必须锚定 "success" 这个 key。
echo "$PRE" | grep -q '"success":true' || fail "预热失败，后端返回：$PRE"

# redis-cli 只作辅助校验：本机不一定装了，或连不上虚拟机，
# 那种情况下不能让脚本中断 —— 预热成功与否已由上面的接口返回值判定。
if command -v redis-cli >/dev/null 2>&1; then
    R_STOCK=$(redis-cli -h 192.168.100.128 -p 6379 -a 1234 --no-auth-warning \
              GET "seckill:stock:$VOUCHER_ID" 2>/dev/null | tr -d '\r')
    if [ -n "$R_STOCK" ]; then
        info "Redis 库存 = $R_STOCK"
        [ "$R_STOCK" = "$STOCK" ] || warn "Redis 库存($R_STOCK) 与预期($STOCK) 不一致"
    else
        warn "redis-cli 连不上 192.168.100.128:6379，跳过库存校验（不影响压测）"
    fi
else
    warn "本机没有 redis-cli，跳过库存校验（不影响压测）"
fi

# ---------- 4. 跑压测 ----------
echo
echo "===== 4/5 执行压测 ====="
rm -rf perf/seckill.jtl perf/report-seckill
# 次数模式必须显式传 3600，不能传 0：
# JMeter 里 duration=0 语义含糊，某些版本会当作「无限等待」，
# 现象是压测永不结束、jtl 只有表头（踩过一次，卡了 5 分钟样本数为 0）。
JM_DURATION="$DURATION"
[ "$JM_DURATION" = "0" ] && JM_DURATION=3600
# 旧 tty 下 jmeter 读不到参数时给个兜底，避免 ${loops} 原样进 JMeter
[ -z "$LOOPS" ] && LOOPS=10
info "JMeter 参数：threads=$THREADS loops=$LOOPS rampup=$RAMPUP duration=$JM_DURATION"

jmeter -n -t perf/seckill.jmx \
  -l perf/seckill.jtl \
  -e -o perf/report-seckill \
  -Jhost="$(echo "$BASE" | sed 's|http://||;s|:.*||')" \
  -Jport="$(echo "$BASE" | sed 's|.*:||')" \
  -JvoucherId="$VOUCHER_ID" \
  -Jthreads="$THREADS" \
  -Jloops="$LOOPS" \
  -Jduration="$JM_DURATION" \
  -Jrampup="$RAMPUP" \
  || fail "JMeter 执行失败"

# 跑完立刻检查样本数，样本为 0 说明线程没起来，比等报告强
SAMPLES=$(( $(wc -l < perf/seckill.jtl) - 1 ))
[ "$SAMPLES" -gt 0 ] || fail "样本数为 0，线程没有真正发起请求。检查上面的 JMeter 参数行"

# ---------- 5. 核验提示 ----------
echo
echo "===== 5/5 下一步：等队列归零后核验 ====="
cat <<EOF
  1. 管理台 http://localhost:15672 → Queues，
     等 direct.seckill.queue 的 Ready 归 0（消费是单线程，可能要几十秒）

  2. 执行核验 SQL（voucherId=$VOUCHER_ID）：
     SELECT COUNT(*) FROM tb_voucher_order WHERE voucher_id=$VOUCHER_ID;
     SELECT stock FROM tb_seckill_voucher WHERE voucher_id=$VOUCHER_ID;
     SELECT user_id, COUNT(*) c FROM tb_voucher_order
       WHERE voucher_id=$VOUCHER_ID GROUP BY user_id HAVING c>1;

  3. Redis 侧：
     redis-cli -h 192.168.100.128 -a 1234 GET seckill:stock:$VOUCHER_ID
     redis-cli -h 192.168.100.128 -a 1234 SCARD seckill:order:$VOUCHER_ID

  4. HTML 报告：perf/report-seckill/index.html

  5. 想用同一张券再压一轮，先执行这段 reset：
     DELETE FROM tb_voucher_order WHERE voucher_id=$VOUCHER_ID;
     UPDATE tb_seckill_voucher SET stock=$STOCK WHERE voucher_id=$VOUCHER_ID;
     -- 然后：VOUCHER_ID=$VOUCHER_ID bash perf/seckill-run.sh
     （preheat 会自动重置 Redis 库存和 seckill:order 标记）
EOF
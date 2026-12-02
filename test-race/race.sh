#!/usr/bin/env bash
# ============================================================
# #17 支付 vs 关单 竞态测试
#
# 用法（Git Bash / WSL）：
#   cd E:/dianping/hm-dianping/test-race
#   export TOKEN='<你的 JWT>'
#   bash race.sh
#
# 可选环境变量：
#   BASE   默认 http://localhost:8081   （后端端口，见 application.yaml）
#   ORDER  默认 661488395955994625
#   TOKEN  必填
#
# 每跑一轮前，先执行一遍 01-reset.sql 重新造单。
# 跑完执行 02-verify.sql 看结果。
# ============================================================
set -u

BASE="${BASE:-http://localhost:8081}"
TOKEN="${TOKEN:?请先 export TOKEN=<jwt，从 Redis login:token:1029 的 jwttoken 字段取>}"
ORDER="${ORDER:-661488395955994625}"

OUT="$(cd "$(dirname "$0")" && pwd)"

echo "目标：$BASE  订单：$ORDER"
echo "----------------------------------------"

# 两个 curl 进程先后 fork，间隔在微秒级；
# wait 等两个都结束。这是最接近「同时」的纯命令行做法。
start=$(date +%s%3N)

curl -s -X POST "$BASE/voucher-order/pay/$ORDER" \
     -H "authorization: $TOKEN" \
     -w '%{http_code} %{time_total}s' \
     -o "$OUT/tmp-pay.json" > "$OUT/tmp-pay.meta" &

curl -s -X POST "$BASE/voucher-order/test/close-timeout" \
     -H "authorization: $TOKEN" \
     -w '%{http_code} %{time_total}s' \
     -o "$OUT/tmp-close.json" > "$OUT/tmp-close.meta" &

wait
end=$(date +%s%3N)

echo "pay    -> $(cat "$OUT/tmp-pay.json")"
echo "          [$(cat "$OUT/tmp-pay.meta")]"
echo
echo "close  -> $(cat "$OUT/tmp-close.json")"
echo "          [$(cat "$OUT/tmp-close.meta")]"
echo
echo "总耗时：$((end - start)) ms"
echo "----------------------------------------"
echo "接着执行 02-verify.sql 看 status 和库存"
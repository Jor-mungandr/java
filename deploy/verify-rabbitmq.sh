#!/usr/bin/env bash
# ============================================================
# hmdianping RabbitMQ 验证
#
# 检查四层，从底到顶：
#   L1 容器 & 端口
#   L2 用户 / vhost / 权限
#   L3 拓扑（交换机、队列、绑定、死信参数）——由 Spring 启动时声明
#   L4 端到端（发一条消息能收到）
#
# 用法：
#   bash deploy/verify-rabbitmq.sh
#
# 可选环境变量：
#   CONTAINER   默认 hmdp-rabbitmq
#   BASE        管理台地址，默认 http://localhost:15672
#   RABBIT_USER / RABBIT_PASS  默认 hmdianping / 123456
# ============================================================
set -uo pipefail

CONTAINER="${CONTAINER:-hmdp-rabbitmq}"
BASE="${BASE:-http://localhost:15672}"
RABBIT_USER="${RABBIT_USER:-hmdianping}"
RABBIT_PASS="${RABBIT_PASS:-123456}"
VHOST="%2Fhmdianping"          # URL 里 / 要编码成 %2F

PASS=0; FAIL=0
ok()   { echo "  [PASS] $*"; PASS=$((PASS+1)); }
bad()  { echo "  [FAIL] $*"; FAIL=$((FAIL+1)); }
info() { echo "  [INFO] $*"; }

echo "========== L1 容器与端口 =========="
if docker ps --format '{{.Names}}' | grep -qx "$CONTAINER"; then
    ok "容器 $CONTAINER 运行中"
else
    bad "容器 $CONTAINER 未运行（docker ps 查实际名字，或用 CONTAINER=xxx 重跑）"
    echo; echo "后续检查跳过。"; exit 1
fi

# 端口映射
PORTS=$(docker port "$CONTAINER" 2>/dev/null || true)
echo "$PORTS" | grep -q "5672"  && ok "AMQP 5672 已映射：$(echo "$PORTS" | grep 5672 | tr -d ' ')" \
                                || bad "AMQP 5672 未映射，应用连不上"
echo "$PORTS" | grep -q "15672" && ok "管理台 15672 已映射" \
                                || bad "管理台 15672 未映射，浏览器打不开"

# 宿主机侧端口是否真的在听（Windows 上 netstat 更可靠，但这里用 nc 兜底）
if command -v nc >/dev/null 2>&1; then
    nc -z 127.0.0.1 5672 2>/dev/null && ok "宿主机 127.0.0.1:5672 可连接" \
                                     || bad "宿主机 127.0.0.1:5672 连不上（端口映射或防火墙）"
fi

echo
echo "========== L2 用户 / vhost / 权限 =========="
if docker exec "$CONTAINER" rabbitmqctl -q list_vhosts name 2>/dev/null | grep -qx "/hmdianping"; then
    ok "vhost /hmdianping 存在"
else
    bad "vhost /hmdianping 不存在 —— 执行 bash deploy/init-rabbitmq.sh"
fi

if docker exec "$CONTAINER" rabbitmqctl -q list_users user 2>/dev/null | grep -qx "hmdianping"; then
    ok "用户 hmdianping 存在"
    TAGS=$(docker exec "$CONTAINER" rabbitmqctl -q list_users user tags 2>/dev/null | awk '$1=="hmdianping"{print $2}')
    echo "$TAGS" | grep -q management && ok "带 management 标签（可登管理台）" \
                                       || bad "缺 management 标签，管理台登不进去"
else
    bad "用户 hmdianping 不存在 —— 执行 bash deploy/init-rabbitmq.sh"
fi

PERM=$(docker exec "$CONTAINER" rabbitmqctl -q list_permissions -p /hmdianping 2>/dev/null | awk '$1=="hmdianping"{print $2, $3, $4}')
if [ -n "$PERM" ]; then
    ok "权限已配置：$PERM"
    [ "$PERM" = ".* .* .*" ] || info "权限不是 .* .* .*，若声明队列报 ACCESS_REFUSED 就改成全开"
else
    bad "用户 hmdianping 在 /hmdianping 上没有权限"
fi

echo
echo "========== L3 拓扑（需先启动过 Spring Boot） =========="
# 用管理台 HTTP API 查，比 rabbitmqctl 输出好解析
api() { curl -s -u "$RABBIT_USER:$RABBIT_PASS" "$BASE/api/$1"; }

EX=$(api "exchanges/$VHOST/hmdianping.direct" | grep -o '"name":"[^"]*"' | head -1)
if [ -n "$EX" ]; then
    ok "交换机 hmdianping.direct 已声明"
else
    info "交换机 hmdianping.direct 不存在 —— 启动一次 Spring Boot 会自动声明"
fi

EX2=$(api "exchanges/$VHOST/hmdianping.dlx" | grep -o '"name":"[^"]*"' | head -1)
[ -n "$EX2" ] && ok "死信交换机 hmdianping.dlx 已声明" \
              || info "死信交换机不存在（同上，启动应用即可）"

Q=$(api "queues/$VHOST/direct.seckill.queue")
if echo "$Q" | grep -q '"name"'; then
    ok "主队列 direct.seckill.queue 已声明"
    # 死信参数是关键，配错了失败消息会静默丢失
    echo "$Q" | grep -q 'x-dead-letter-exchange' \
        && ok "  └ x-dead-letter-exchange 已配置" \
        || bad "  └ 缺 x-dead-letter-exchange，消费失败的消息会丢"
    echo "$Q" | grep -q 'x-dead-letter-routing-key' \
        && ok "  └ x-dead-letter-routing-key 已配置" \
        || bad "  └ 缺 x-dead-letter-routing-key"
    QD=$(echo "$Q" | grep -o '"messages":[0-9]*' | head -1 | cut -d: -f2)
    [ -n "$QD" ] && info "  当前积压消息数：$QD"
else
    info "主队列 direct.seckill.queue 不存在（启动应用后自动创建）"
fi

QD2=$(api "queues/$VHOST/direct.seckill.dead.queue" | grep -o '"name":"[^"]*"' | head -1)
[ -n "$QD2" ] && ok "死信队列 direct.seckill.dead.queue 已声明" \
             || info "死信队列不存在（同上）"

echo
echo "========== L4 端到端投递 =========="
if docker exec "$CONTAINER" rabbitmqctl -q list_queues -p /hmdianping name 2>/dev/null | grep -qx "direct.seckill.dead.queue"; then
    # 往死信队列直接发一条再取出来，验证 AMQP 信道本身是通的。
    # 用死信队列而不是主队列，避免污染业务消息、被消费者误消费。
    docker exec "$CONTAINER" rabbitmqadmin -u "$RABBIT_USER" -p "$RABBIT_PASS" \
        -V /hmdianping publish exchange=amq.default routing_key=direct.seckill.dead.queue \
        payload='{"probe":"verify"}' >/dev/null 2>&1
    sleep 1
    CNT=$(api "queues/$VHOST/direct.seckill.dead.queue" | grep -o '"messages":[0-9]*' | head -1 | cut -d: -f2)
    if [ "${CNT:-0}" -ge 1 ] 2>/dev/null; then
        ok "投递探测成功，死信队列现有 $CNT 条"
        # 清掉探测消息，别让死信队列里躺着垃圾
        docker exec "$CONTAINER" rabbitmqctl -q purge_queue -p /hmdianping direct.seckill.dead.queue >/dev/null 2>&1 \
            && info "已清空死信队列中的探测消息"
    else
        bad "投递后队列计数未增加，AMQP 层可能不通"
    fi
else
    info "死信队列未声明，跳过端到端测试"
fi

echo
echo "================ 汇总 ================"
echo "  通过 $PASS 项，失败 $FAIL 项"
if [ "$FAIL" -eq 0 ]; then
    echo "  结论：RabbitMQ 配置完整，可以启动 Spring Boot 跑秒杀。"
else
    echo "  结论：有 $FAIL 项失败，按上面 [FAIL] 逐条修。"
    echo "        多数情况重跑 bash deploy/init-rabbitmq.sh 即可。"
fi
echo "======================================"
exit "$FAIL"
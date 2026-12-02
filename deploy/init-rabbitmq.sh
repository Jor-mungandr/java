#!/usr/bin/env bash
# ============================================================
# hmdianping RabbitMQ 初始化（幂等，可以反复执行）
#
# 做的事只有三件：
#   1. 建 vhost  /hmdianping
#   2. 建用户  hmdianping / 123456，打上 management 标签（能登管理台）
#   3. 给该用户配 /hmdianping 上的全部权限（configure/write/read）
#
# 不建队列和交换机——那些是 RabbitMQConfig 里的 @Bean，
# 应用启动时由 RabbitAdmin 自动声明。手动建反而容易参数对不上
# 导致 PRECONDITION_FAILED（比如忘了 x-dead-letter-exchange）。
#
# 用法（Git Bash / WSL / Linux）：
#   bash deploy/init-rabbitmq.sh
#
# 可选环境变量：
#   CONTAINER   容器名，默认 hmdp-rabbitmq
#   VHOST       vhost 名，默认 /hmdianping
#   RABBIT_USER 用户名，默认 hmdianping
#   RABBIT_PASS 密码，默认 123456
# ============================================================
set -euo pipefail

CONTAINER="${CONTAINER:-rabbitmq}"
VHOST="${VHOST:-/hmdianping}"
RABBIT_USER="${RABBIT_USER:-hmdianping}"
RABBIT_PASS="${RABBIT_PASS:-123456}"

# ------- 前置检查 -------
if ! docker ps --format '{{.Names}}' | grep -qx "$CONTAINER"; then
    echo "[FAIL] 容器 '$CONTAINER' 没在跑。"
    echo "       先确认容器名：docker ps"
    echo "       或改名重试：  CONTAINER=你的容器名 bash deploy/init-rabbitmq.sh"
    exit 1
fi

# 等到 broker 真正就绪（容器 up 不等于 AMQP 可用）
echo "[1/4] 等待 broker 就绪..."
for i in $(seq 1 30); do
    if docker exec "$CONTAINER" rabbitmq-diagnostics -q ping >/dev/null 2>&1; then
        echo "      broker 就绪"
        break
    fi
    if [ "$i" -eq 30 ]; then
        echo "[FAIL] 60 秒内 broker 未就绪，看日志：docker logs --tail 50 $CONTAINER"
        exit 1
    fi
    sleep 2
done

# ------- 版本提示 -------
VER=$(docker exec "$CONTAINER" rabbitmqctl -q version 2>/dev/null || echo "unknown")
echo "      版本: $VER"
case "$VER" in
    4.*)
        echo "[WARN] 检测到 RabbitMQ 4.x。项目是 Spring Boot 2.3.12（amqp-client 5.9），"
        echo "       4.x 对老客户端支持有边界，若后面连接异常建议换 3.13-management 镜像。"
        ;;
esac

# ------- vhost -------
echo "[2/4] 创建 vhost $VHOST"
if docker exec "$CONTAINER" rabbitmqctl -q list_vhosts name 2>/dev/null | grep -qx "$VHOST"; then
    echo "      已存在，跳过"
else
    docker exec "$CONTAINER" rabbitmqctl add_vhost "$VHOST"
    echo "      已创建"
fi

# ------- 用户 -------
echo "[3/4] 创建用户 $RABBIT_USER"
if docker exec "$CONTAINER" rabbitmqctl -q list_users user 2>/dev/null | grep -qx "$RABBIT_USER"; then
    # 用户已存在时重置密码，保证和 application.yaml 里的值一致。
    # 这一步是"配置丢了但用户还在"的常见情况——密码可能不是 123456。
    docker exec "$CONTAINER" rabbitmqctl change_password "$RABBIT_USER" "$RABBIT_PASS"
    echo "      已存在，密码已重置"
else
    docker exec "$CONTAINER" rabbitmqctl add_user "$RABBIT_USER" "$RABBIT_PASS"
    echo "      已创建"
fi

# management 标签：允许登录 15672 管理台、可以调 HTTP API。
# 不加这个标签，用户只能在 AMQP 层工作，管理台登不进去。
docker exec "$CONTAINER" rabbitmqctl set_user_tags "$RABBIT_USER" management
echo "      已打 management 标签"

# ------- 权限 -------
echo "[4/4] 授权 $RABBIT_USER 在 $VHOST 上的 configure/write/read"
# 三个正则都写 ".*"：需要声明队列（configure）、发消息（write）、消费（read）。
# 少配任何一个的表现：声明队列报 ACCESS_REFUSED，或消费时报 403。
docker exec "$CONTAINER" rabbitmqctl set_permissions -p "$VHOST" "$RABBIT_USER" ".*" ".*" ".*"

# ------- 汇总 -------
echo
echo "================ 当前状态 ================"
echo "--- 用户 ---"
docker exec "$CONTAINER" rabbitmqctl -q list_users user tags
echo "--- vhost ---"
docker exec "$CONTAINER" rabbitmqctl -q list_vhosts name
echo "--- 权限 ---"
docker exec "$CONTAINER" rabbitmqctl -q list_permissions -p "$VHOST"
echo "=========================================="
echo
echo "[OK] 初始化完成。"
echo "     管理台：http://localhost:15672  账号 $RABBIT_USER / $RABBIT_PASS"
echo "     下一步：bash deploy/verify-rabbitmq.sh 验证连通性"
echo "     然后启动 Spring Boot，队列/交换机会被自动声明。"
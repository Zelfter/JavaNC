#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
LOG_DIR="$ROOT_DIR/logs"
PID_FILE="$LOG_DIR/services.pids"
JAVA_OPTS="${JAVA_OPTS:--Xms64m -Xmx256m}"

mkdir -p "$LOG_DIR"
: > "$PID_FILE"

cd "$ROOT_DIR"

if [[ "${SKIP_BUILD:-0}" != "1" ]]; then
  echo "==> Đang build toàn bộ Go Foody Microservices..."
  mvn -B package -DskipTests
fi

IDENTITY_PORT="${IDENTITY_PORT:-8081}"
CATALOG_PORT="${CATALOG_PORT:-8082}"
ORDER_PORT="${ORDER_PORT:-8083}"
REVIEW_PORT="${REVIEW_PORT:-8084}"
CHATBOT_PORT="${CHATBOT_PORT:-8085}"
WEBUI_PORT="${WEBUI_PORT:-8086}"
GATEWAY_PORT="${GATEWAY_PORT:-8080}"

export IDENTITY_SERVICE_URL="http://localhost:$IDENTITY_PORT"
export CATALOG_SERVICE_URL="http://localhost:$CATALOG_PORT"
export ORDER_SERVICE_URL="http://localhost:$ORDER_PORT"
export REVIEW_SERVICE_URL="http://localhost:$REVIEW_PORT"
export CHATBOT_SERVICE_URL="http://localhost:$CHATBOT_PORT"
export WEB_UI_URL="http://localhost:$WEBUI_PORT"
export WEBUI_GATEWAY_URL="http://localhost:$GATEWAY_PORT"

start_svc() {
  local svc="$1"
  local port="$2"
  local jar="$ROOT_DIR/$svc/target/quarkus-app/quarkus-run.jar"
  echo "==> Khởi động $svc (port $port)..."
  PORT="$port" nohup java $JAVA_OPTS -jar "$jar" > "$LOG_DIR/$svc.log" 2>&1 &
  echo "$svc:$!" >> "$PID_FILE"
}

start_svc "identity-service" "$IDENTITY_PORT"
start_svc "catalog-service"  "$CATALOG_PORT"
sleep 2
start_svc "review-service"   "$REVIEW_PORT"
start_svc "order-service"    "$ORDER_PORT"
sleep 2
start_svc "chatbot-service"  "$CHATBOT_PORT"
start_svc "web-ui"           "$WEBUI_PORT"
start_svc "api-gateway"      "$GATEWAY_PORT"

echo ""
echo "✅ Đã khởi động 7 microservices!"
echo "   • Website & API Gateway : http://localhost:$GATEWAY_PORT"
echo "   • Cluster Health        : http://localhost:$GATEWAY_PORT/api/gateway/health"
echo "   • Logs                  : $LOG_DIR/*.log"
echo "   • Dừng tất cả           : ./scripts/stop-all.sh"

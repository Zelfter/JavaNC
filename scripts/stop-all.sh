#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PID_FILE="$ROOT_DIR/logs/services.pids"

if [[ ! -f "$PID_FILE" ]]; then
  echo "Không tìm thấy $PID_FILE (không có service nào được start bằng start-all.sh)."
  exit 0
fi

while IFS=: read -r svc pid; do
  if [[ -n "$pid" ]] && kill -0 "$pid" 2>/dev/null; then
    echo "==> Dừng $svc (PID $pid)..."
    kill "$pid" 2>/dev/null || true
  fi
done < "$PID_FILE"

rm -f "$PID_FILE"
echo "✅ Đã dừng tất cả services."


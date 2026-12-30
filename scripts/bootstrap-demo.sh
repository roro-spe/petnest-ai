#!/usr/bin/env bash
# PetNest AIoT Docker Compose 一键演示初始化脚本（Linux / macOS）
# 仅用于隔离的本地演示环境，切勿对正式业务库运行。
set -euo pipefail

ADMIN_URL="${ADMIN_URL:-http://127.0.0.1:8081}"
SIMULATOR_URL="${SIMULATOR_URL:-http://127.0.0.1:4317}"
STAFF_USER="${STAFF_USER:-admin}"
STAFF_PASS="${STAFF_PASS:-admin123}"
DEVICE_ID="${DEVICE_ID:-room-a}"
SKIP_SEED="${SKIP_SEED:-false}"
SKIP_SIMULATOR_LINK="${SKIP_SIMULATOR_LINK:-false}"

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

echo "[1/4] 检查后端演示服务健康状态 (${ADMIN_URL}/api/v1/health)..."
HEALTH_JSON=""
for _ in $(seq 1 90); do
  if HEALTH_JSON="$(curl -fsS "${ADMIN_URL}/api/v1/health" 2>/dev/null)"; then
    break
  fi
  sleep 1
done
if [ -z "$HEALTH_JSON" ]; then
  echo "错误：等待后端就绪超时（${ADMIN_URL}/api/v1/health）" >&2
  exit 1
fi
if ! echo "$HEALTH_JSON" | grep -q '"demo":true'; then
  echo "错误：目标后端未处于 demo 模式，中止演示初始化以保护业务数据。" >&2
  exit 1
fi
echo "      后端已就绪（demo=true）。"

PYTHON_BIN=""
if command -v python3 >/dev/null 2>&1; then
  PYTHON_BIN="python3"
elif command -v python >/dev/null 2>&1; then
  PYTHON_BIN="python"
fi

if [ "$SKIP_SEED" != "true" ]; then
  echo "[2/4] 导入当日业务故事线与健康演示数据（隔离 Compose MySQL）..."
  if [ -z "$PYTHON_BIN" ]; then
    echo "警告：未检测到 Python，跳过故事线种子导入（可设 SKIP_SEED=true 静默跳过）。" >&2
  else
    TMP_DIR="$(mktemp -d)"
    trap 'rm -rf "$TMP_DIR"' EXIT
    "$PYTHON_BIN" scripts/demo-data/seed_business_data.py --out "$TMP_DIR/business-data.sql"
    "$PYTHON_BIN" scripts/demo-data/seed_health_data.py --out "$TMP_DIR/health-data.sql"
    "$PYTHON_BIN" scripts/demo-data/repair_demo_data.py --out "$TMP_DIR/repair-demo-data.sql"
    for f in business-data.sql health-data.sql repair-demo-data.sql; do
      echo "      导入 $f ..."
      docker compose exec -T mysql sh -lc 'MYSQL_PWD="$MYSQL_PASSWORD" mysql --default-character-set=utf8mb4 -u "$MYSQL_USER" "$MYSQL_DATABASE"' < "$TMP_DIR/$f"
    done
    echo "      演示故事线导入完成。"
  fi
else
  echo "[2/4] 已按配置跳过种子导入。"
fi

echo "[3/4] 登录演示员工账号并准备模拟器专用设备 (${DEVICE_ID})..."
LOGIN_JSON="$(curl -fsS -X POST "${ADMIN_URL}/api/v1/auth/staff/login" \
  -H 'Content-Type: application/json' \
  -d "{\"username\":\"${STAFF_USER}\",\"password\":\"${STAFF_PASS}\"}")"

if [ -n "$PYTHON_BIN" ]; then
  TOKEN="$("$PYTHON_BIN" -c 'import json,sys; print(json.loads(sys.argv[1]).get("token",""))' "$LOGIN_JSON")"
else
  TOKEN="$(printf '%s' "$LOGIN_JSON" | sed -n 's/.*"token"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p')"
fi
if [ -z "$TOKEN" ]; then
  echo "错误：演示员工登录未返回 token。" >&2
  exit 1
fi

if [ "$SKIP_SIMULATOR_LINK" != "true" ]; then
  DEVICES_JSON="$(curl -fsS "${ADMIN_URL}/api/v1/staff/devices" -H "Authorization: Bearer ${TOKEN}")"
  if [ -n "$PYTHON_BIN" ]; then
    INTERNAL_ID="$("$PYTHON_BIN" -c 'import json,sys; ds=json.loads(sys.argv[1]).get("devices",[]); m=[d["id"] for d in ds if d.get("externalId")==sys.argv[2]]; print(m[0] if m else "")' "$DEVICES_JSON" "$DEVICE_ID")"
  else
    INTERNAL_ID="$(node -e 'const d=JSON.parse(process.argv[1]).devices.find(x=>x.externalId===process.argv[2]); console.log(d?d.id:"")' "$DEVICES_JSON" "$DEVICE_ID")"
  fi
  if [ -z "$INTERNAL_ID" ]; then
    echo "错误：后端未找到外部编号为 '${DEVICE_ID}' 的模拟设备。" >&2
    exit 1
  fi
  curl -fsS -X POST "${ADMIN_URL}/api/v1/staff/demo/scenarios" \
    -H "Authorization: Bearer ${TOKEN}" \
    -H 'Content-Type: application/json' \
    -d "{\"scenario\":\"stopReporting\",\"deviceId\":\"${INTERNAL_ID}\"}" >/dev/null
  echo "      已将内置设备 ${DEVICE_ID} (#${INTERNAL_ID}) 设为停报。"

  echo "[4/4] 注入会话并自动连通房间设备模拟器 (${SIMULATOR_URL})..."
  PETNEST_DEMO_TOKEN="$TOKEN" docker compose up -d --no-deps --force-recreate simulator >/dev/null
  for _ in $(seq 1 30); do
    if curl -fsS "${SIMULATOR_URL}/api/devices" >/dev/null 2>&1; then
      break
    fi
    sleep 1
  done
  curl -fsS -X POST "${SIMULATOR_URL}/api/targets/petnest/test" -H 'Content-Type: application/json' -d '{}' >/dev/null
  curl -fsS -X PUT "${SIMULATOR_URL}/api/targets/petnest" -H 'Content-Type: application/json' -d "{\"enabled\":true,\"deviceIds\":[\"${DEVICE_ID}\"]}" >/dev/null
  curl -fsS -X POST "${SIMULATOR_URL}/api/devices/${DEVICE_ID}/start" -H 'Content-Type: application/json' -d '{}' >/dev/null
  echo "      模拟器联调已启用，设备 ${DEVICE_ID} 开始每 5 秒上报。"
else
  echo "[4/4] 已按配置跳过模拟器自动联调。"
fi

echo ""
echo "PetNest AIoT 演示环境初始化完成："
echo "  - 门店管理端 : ${ADMIN_URL}  (admin / admin123)"
echo "  - 主人端 H5  : http://127.0.0.1:8082  (user / user123)"
echo "  - 设备模拟器 : ${SIMULATOR_URL}  (可直接调高 ${DEVICE_ID} 温度触发告警闭环)"

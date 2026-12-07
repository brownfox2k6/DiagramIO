#!/usr/bin/env bash
set -euo pipefail

# Kiểm chứng Nginx API Gateway (Gatekeeper, Offloading, Active Redundancy Failover <= 5s)
APP_PORT="${APP_PORT:-18080}"
COMPOSE_PROJECT="${COMPOSE_PROJECT:-diagramio-gw-verify}"
BASE_URL="http://localhost:${APP_PORT}"

TMP_FILES=()
cleanup() {
  for f in "${TMP_FILES[@]:-}"; do
    rm -f "${f}"
  done
  APP_PORT="${APP_PORT}" docker compose -p "${COMPOSE_PROJECT}" down -v >/dev/null 2>&1 || true
}
trap cleanup EXIT

new_tmp() {
  local f
  f=$(mktemp)
  TMP_FILES+=("${f}")
  printf '%s' "${f}"
}

make_diagram_json() {
  local title="$1"
  local label_len="$2"
  local out_file="$3"
  python3 -c 'import sys; print("{\"title\":\"" + sys.argv[1] + "\",\"diagramType\":\"UML\",\"version\":1,\"isPublic\":false,\"data\":{\"nodes\":[{\"id\":\"n1\",\"label\":\"" + ("z" * int(sys.argv[2])) + "\"}],\"edges\":[]}}")' "${title}" "${label_len}" > "${out_file}"
}

echo "[1/5] Starting cluster (postgres + redis + 2 app replicas + nginx gateway on :${APP_PORT})..."
APP_PORT="${APP_PORT}" \
FEATURE_READ_CACHE=true \
FEATURE_SHARE_TOKEN_CACHE=true \
FEATURE_ETAG=true \
FEATURE_GZIP=false \
docker compose -p "${COMPOSE_PROJECT}" up -d --build

READY=0
for i in $(seq 1 60); do
  if curl -fsS "${BASE_URL}/actuator/health/readiness" | grep -q '"UP"'; then
    READY=1
    break
  fi
  sleep 2
done
test "${READY}" = "1" || { echo "Gateway readiness did not become UP!" >&2; exit 1; }

echo "[2/5] Verifying Gatekeeper (zero host ports on postgres/redis/app, 403 /actuator/prometheus, 413 >3m)..."
APP_PORT="${APP_PORT}" docker compose -p "${COMPOSE_PROJECT}" ps
for svc in postgres redis app; do
  PORTS=$(APP_PORT="${APP_PORT}" docker compose -p "${COMPOSE_PROJECT}" ps --format json "${svc}" | grep -o '"PublishedPort":[0-9]*' || true)
  if echo "${PORTS}" | grep -qv '"PublishedPort":0'; then
    echo "ERROR: ${svc} exposed unexpected host port: ${PORTS}" >&2
    exit 1
  fi
done

PROM_BODY_FILE=$(new_tmp)
PROM_CODE=$(curl -s -o "${PROM_BODY_FILE}" -w "%{http_code}" "${BASE_URL}/actuator/prometheus")
test "${PROM_CODE}" = "403" || { echo "Expected 403 on /actuator/prometheus, got ${PROM_CODE}" >&2; exit 1; }
grep -q '"status":403' "${PROM_BODY_FILE}" || { echo "Expected JSON ErrorResponse on 403: $(cat "${PROM_BODY_FILE}")" >&2; exit 1; }

BIG_BODY_FILE=$(new_tmp)
TOO_LARGE_BODY_FILE=$(new_tmp)
make_diagram_json "big" 3300000 "${BIG_BODY_FILE}"
TOO_LARGE_CODE=$(curl -s -o "${TOO_LARGE_BODY_FILE}" -w "%{http_code}" -X PUT -H "Content-Type: application/json" --data-binary "@${BIG_BODY_FILE}" "${BASE_URL}/api/v1/diagrams/00000000-0000-0000-0000-000000000001")
test "${TOO_LARGE_CODE}" = "413" || { echo "Expected 413 for >3MB body, got ${TOO_LARGE_CODE}" >&2; exit 1; }
grep -q '"status":413' "${TOO_LARGE_BODY_FILE}" || { echo "Expected JSON ErrorResponse on 413: $(cat "${TOO_LARGE_BODY_FILE}")" >&2; exit 1; }

echo "[3/5] Verifying Gateway Offloading (edge Gzip + X-Forwarded-Host/Port shareUrl)..."
EMAIL="gw_$(date +%s)_$RANDOM@e2e.test"
curl -fsS -X POST -H "Content-Type: application/json" \
  -d "{\"username\":\"gwuser\",\"email\":\"${EMAIL}\",\"password\":\"Passw0rd!123\"}" \
  "${BASE_URL}/api/v1/auth/register" >/dev/null
TOKEN=$(curl -fsS -X POST -H "Content-Type: application/json" \
  -d "{\"email\":\"${EMAIL}\",\"password\":\"Passw0rd!123\"}" \
  "${BASE_URL}/api/v1/auth/login" | python3 -c 'import json,sys; print(json.load(sys.stdin)["accessToken"])')

DIAGRAM_ID=$(curl -fsS -X POST -H "Authorization: Bearer ${TOKEN}" -H "Content-Type: application/json" \
  -d '{"title":"Gateway Failover","diagramType":"UML"}' \
  "${BASE_URL}/api/v1/diagrams" | python3 -c 'import json,sys; print(json.load(sys.stdin)["id"])')

LARGE_PUT_FILE=$(new_tmp)
make_diagram_json "Gateway Failover" 4096 "${LARGE_PUT_FILE}"
curl -fsS -X PUT -H "Authorization: Bearer ${TOKEN}" -H "Content-Type: application/json" \
  --data-binary "@${LARGE_PUT_FILE}" "${BASE_URL}/api/v1/diagrams/${DIAGRAM_ID}" >/dev/null

GZIP_HEADERS=$(curl -sS -D - -o /dev/null -H "Authorization: Bearer ${TOKEN}" -H "Accept-Encoding: gzip" "${BASE_URL}/api/v1/diagrams/${DIAGRAM_ID}")
echo "${GZIP_HEADERS}" | grep -qi "Content-Encoding: gzip" || { echo "Expected edge gzip on >2048B JSON: ${GZIP_HEADERS}" >&2; exit 1; }

SHARE_URL=$(curl -fsS -X POST -H "Authorization: Bearer ${TOKEN}" -H "Content-Type: application/json" \
  -d '{"role":"view"}' "${BASE_URL}/api/v1/diagrams/${DIAGRAM_ID}/shares" | python3 -c 'import json,sys; print(json.load(sys.stdin)["shareUrl"])')
echo "Generated shareUrl: ${SHARE_URL}"
echo "${SHARE_URL}" | grep -q "^${BASE_URL}/api/v1/shares/" || { echo "Unexpected shareUrl: ${SHARE_URL}" >&2; exit 1; }
curl -fsS "${SHARE_URL}" >/dev/null

echo "[4/5] Verifying Active Redundancy Failover (docker kill 1 app replica -> recovery <= 5s)..."
CID_KILL=$(APP_PORT="${APP_PORT}" docker compose -p "${COMPOSE_PROJECT}" ps -q app | head -n 1)
START_MS=$(python3 -c 'import time; print(int(time.time() * 1000))')
docker kill "${CID_KILL}" >/dev/null

RECOVERED=0
for i in $(seq 1 25); do
  CODE=$(curl -s -o /dev/null -w "%{http_code}" -H "Authorization: Bearer ${TOKEN}" "${BASE_URL}/api/v1/diagrams/${DIAGRAM_ID}" || true)
  SHARE_CODE=$(curl -s -o /dev/null -w "%{http_code}" "${SHARE_URL}" || true)
  if [ "${CODE}" = "200" ] && [ "${SHARE_CODE}" = "200" ]; then
    RECOVERED=1
    break
  fi
  sleep 0.2
done
END_MS=$(python3 -c 'import time; print(int(time.time() * 1000))')
ELAPSED_MS=$((END_MS - START_MS))

test "${RECOVERED}" = "1" || { echo "Failover did not recover!" >&2; exit 1; }
test "${ELAPSED_MS}" -le 5000 || { echo "Failover took ${ELAPSED_MS}ms (> 5000ms)" >&2; exit 1; }

echo "[5/5] PASS: Gatekeeper, Offloading (Gzip + shareUrl), and Failover verified (${ELAPSED_MS} ms <= 5000 ms)."

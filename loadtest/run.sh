#!/usr/bin/env bash
# 한 번의 스파이크 테스트: 초기화 → 부하 → 정합성 검증
# 사용법: loadtest/run.sh <동시 사용자 수> [서로 다른 사용자 수]
set -euo pipefail
cd "$(dirname "$0")/.."

VUS="${1:?동시 사용자 수를 넣어 주세요 (예: loadtest/run.sh 2000)}"
USERS="${2:-$VUS}"
STOCK=100
METRIC=http://localhost:8080/actuator/metrics/hikaricp.connections.pending

sql() { docker compose exec -T postgres psql -U coupon -d coupon -v ON_ERROR_STOP=1 "$@"; }

# 직전 실행이 쓴 포트가 아직 정리 중(TIME_WAIT)이면 새 접속을 못 열어 실패가 섞인다. 비워질 때까지 기다린다
until [ "$(netstat -an -p tcp | grep -c TIME_WAIT)" -lt 200 ]; do sleep 2; done

sql -q <<SQL
TRUNCATE coupon_issuances RESTART IDENTITY;
INSERT INTO coupons (id, remaining_quantity) VALUES (1, $STOCK)
ON CONFLICT (id) DO UPDATE SET remaining_quantity = $STOCK;
SQL

# 부하 중 커넥션 풀 대기 수를 0.05초마다 찍어 최댓값을 남긴다
pending_log="$(mktemp)"
( while :; do
    echo "$(curl -s -m 1 "$METRIC" | sed -n 's/.*"value":\([0-9.]*\).*/\1/p')" >> "$pending_log"
    sleep 0.05
  done ) &
sampler=$!
trap 'kill $sampler 2>/dev/null || true; rm -f "$pending_log"' EXIT

k6 run -e VUS="$VUS" -e USERS="$USERS" loadtest/spike.js

kill $sampler 2>/dev/null || true
echo
echo "== 커넥션 풀 최대 대기 수: $(sort -n "$pending_log" | tail -1) (풀 크기 10)"
echo "== 정합성 검증 (기대값: 발급 $STOCK, 초과 0, 중복 0, 남은 재고 0)"
sql <<SQL
SELECT
  (SELECT count(*) FROM coupon_issuances)                                   AS "발급 건수",
  greatest((SELECT count(*) FROM coupon_issuances) - $STOCK, 0)             AS "초과 발급",
  (SELECT count(*) - count(DISTINCT user_id) FROM coupon_issuances)         AS "중복 발급",
  (SELECT remaining_quantity FROM coupons WHERE id = 1)                     AS "남은 재고",
  (SELECT round(extract(epoch FROM max(issued_at) - min(issued_at)) * 1000)
     FROM (SELECT issued_at FROM coupon_issuances ORDER BY id LIMIT $STOCK) t) AS "100개 소진(ms)";
SQL

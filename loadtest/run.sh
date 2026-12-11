#!/usr/bin/env bash
# 한 번의 스파이크 테스트: 초기화 → 부하 → 정합성 검증 (3차: Redis 가 가려내고 DB 에 저장한다)
# 사용법: loadtest/run.sh <동시 사용자 수> [서로 다른 사용자 수]
# DB_STOCK=90 loadtest/run.sh 2000 처럼 주면 DB 재고만 적게 잡아, DB 가 저장을 거절하는 상황을 만든다
set -euo pipefail
cd "$(dirname "$0")/.."

VUS="${1:?동시 사용자 수를 넣어 주세요 (예: loadtest/run.sh 2000)}"
USERS="${2:-$VUS}"
STOCK=100
DB_STOCK="${DB_STOCK:-$STOCK}"

rcli() { docker compose exec -T redis redis-cli "$@"; }
sql() { docker compose exec -T postgres psql -U coupon -d coupon -v ON_ERROR_STOP=1 "$@"; }
# 서버가 DB 커넥션을 빌린 횟수 = 서버가 DB 에 다녀온 횟수 (요청 하나가 DB 에 가면 1 늘어난다)
db_trips() { curl -s localhost:8080/actuator/metrics/hikaricp.connections.acquire | sed -n 's/.*"statistic":"COUNT","value":\([0-9]*\).*/\1/p'; }

# 직전 실행이 쓴 포트가 아직 정리 중(TIME_WAIT)이면 새 접속을 못 열어 실패가 섞인다. 비워질 때까지 기다린다
until [ "$(netstat -an -p tcp | grep -c TIME_WAIT)" -lt 200 ]; do sleep 2; done

sql -q <<SQL
TRUNCATE coupon_issuances RESTART IDENTITY;
INSERT INTO coupons (id, remaining_quantity) VALUES (1, $DB_STOCK)
ON CONFLICT (id) DO UPDATE SET remaining_quantity = $DB_STOCK;
SQL
rcli DEL coupon:1:users > /dev/null
rcli SET coupon:1:stock "$STOCK" > /dev/null

trips_before="$(db_trips)"

k6 run -e VUS="$VUS" -e USERS="$USERS" loadtest/spike.js

trips_after="$(db_trips)"

echo
echo "== 정합성 검증 (기대값: DB 발급 = Redis 명단 = 201 응답 수, 중복 0)"
echo "Redis 명단 인원: $(rcli SCARD coupon:1:users)"
echo "Redis 남은 재고: $(rcli GET coupon:1:stock)"
echo "DB 에 다녀온 요청 수: $((trips_after - trips_before))"
sql <<SQL
SELECT
  (SELECT count(*) FROM coupon_issuances)                                   AS "DB 발급 건수",
  (SELECT count(*) - count(DISTINCT user_id) FROM coupon_issuances)         AS "DB 중복 발급",
  (SELECT remaining_quantity FROM coupons WHERE id = 1)                     AS "DB 남은 재고",
  (SELECT round(extract(epoch FROM max(issued_at) - min(issued_at)) * 1000)
     FROM coupon_issuances)                                                 AS "소진(ms)";
SQL

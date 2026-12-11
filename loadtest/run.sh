#!/usr/bin/env bash
# 한 번의 스파이크 테스트: 초기화 → 부하 → 정합성 검증 (2차: 재고와 명단이 Redis 에 있다)
# 사용법: loadtest/run.sh <동시 사용자 수> [서로 다른 사용자 수]
set -euo pipefail
cd "$(dirname "$0")/.."

VUS="${1:?동시 사용자 수를 넣어 주세요 (예: loadtest/run.sh 2000)}"
USERS="${2:-$VUS}"
STOCK=100

rcli() { docker compose exec -T redis redis-cli "$@"; }

# 직전 실행이 쓴 포트가 아직 정리 중(TIME_WAIT)이면 새 접속을 못 열어 실패가 섞인다. 비워질 때까지 기다린다
until [ "$(netstat -an -p tcp | grep -c TIME_WAIT)" -lt 200 ]; do sleep 2; done

rcli DEL coupon:1:users > /dev/null
rcli SET coupon:1:stock "$STOCK" > /dev/null

k6 run -e VUS="$VUS" -e USERS="$USERS" loadtest/spike.js

# Set 은 같은 사용자를 한 번만 담으므로, 중복 발급은 "201 응답 수 - 명단 인원"으로 봐야 한다 (201 응답 수는 위 k6 출력의 coupon_issued)
echo
echo "== 정합성 검증 (기대값: 201 응답 $STOCK, 명단 인원 $STOCK, 남은 재고 0)"
echo "명단 인원(받은 사용자 수): $(rcli SCARD coupon:1:users)"
echo "남은 재고: $(rcli GET coupon:1:stock)"

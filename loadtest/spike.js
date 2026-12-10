// 스파이크 테스트: VUS 명이 동시에 출발해 각자 1번씩 발급 요청한다.
// 실행: k6 run -e VUS=2000 loadtest/spike.js
// USERS 를 VUS 보다 작게 주면 같은 사용자가 여러 번 요청한다 (중복 발급 확인용).
import http from 'k6/http';
import { Counter } from 'k6/metrics';

const VUS = Number(__ENV.VUS || 2000);
const USERS = Number(__ENV.USERS || VUS);
const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';

const issued = new Counter('coupon_issued'); // 201
const already = new Counter('coupon_already_issued'); // 200
const soldOut = new Counter('coupon_sold_out'); // 409
const failed = new Counter('coupon_failed'); // 그 외 (5xx, 타임아웃, 연결 실패)

// 409(재고 소진)는 정상 거절이라 실패율(http_req_failed)에서 뺀다
http.setResponseCallback(http.expectedStatuses(200, 201, 409));

export const options = {
  discardResponseBodies: true,
  summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max'],
  scenarios: {
    spike: {
      executor: 'per-vu-iterations',
      vus: VUS,
      iterations: 1,
      maxDuration: '2m',
    },
  },
};

export default function () {
  const userId = ((__VU - 1) % USERS) + 1;
  const res = http.post(`${BASE_URL}/api/v1/coupons/1/issue`, null, {
    headers: { 'X-User-Id': String(userId) },
    timeout: '30s',
  });
  if (res.status === 201) issued.add(1);
  else if (res.status === 200) already.add(1);
  else if (res.status === 409) soldOut.add(1);
  else failed.add(1);
}

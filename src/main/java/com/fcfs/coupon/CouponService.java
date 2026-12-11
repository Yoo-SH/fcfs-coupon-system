package com.fcfs.coupon;

import java.util.List;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class CouponService {

	private static final long ISSUED = 1;
	private static final long SOLD_OUT = 0;
	private static final long ALREADY_ISSUED = -1;

	// KEYS[1] = 재고, KEYS[2] = 받은 사용자 명단, ARGV[1] = 사용자 ID
	// Redis 는 스크립트 하나를 끝까지 돌린 뒤에야 다음 명령을 받으므로, 이 네 단계 사이에는 아무도 끼어들지 못한다
	private static final RedisScript<Long> ISSUE_SCRIPT = new DefaultRedisScript<>("""
			if redis.call('SISMEMBER', KEYS[2], ARGV[1]) == 1 then
				return -1
			end
			local stock = redis.call('GET', KEYS[1])
			if not stock then
				return -2
			end
			if tonumber(stock) <= 0 then
				return 0
			end
			redis.call('DECR', KEYS[1])
			redis.call('SADD', KEYS[2], ARGV[1])
			return 1
			""", Long.class);

	private final StringRedisTemplate redis;

	public CouponService(StringRedisTemplate redis) {
		this.redis = redis;
	}

	/**
	 * 2-1 단계: 명단 확인 → 재고 확인 → 차감 → 명단 추가를 Lua Script 하나로 묶어 Redis 에 한 번만 보낸다.
	 *
	 * @return 새로 발급했으면 true, 이미 받은 사용자면 false
	 */
	public boolean issue(Long couponId, Long userId) {
		// ponytail: Redis 한 대 전제. Cluster 로 가면 두 키가 같은 슬롯에 놓이도록 coupon:{1}:stock 처럼 중괄호를 넣어야 한다
		List<String> keys = List.of("coupon:" + couponId + ":stock", "coupon:" + couponId + ":users");
		long result = redis.execute(ISSUE_SCRIPT, keys, String.valueOf(userId));

		if (result == ISSUED) {
			return true;
		}
		if (result == ALREADY_ISSUED) {
			return false;
		}
		if (result == SOLD_OUT) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "SOLD_OUT");
		}
		// -2: 재고 키가 없다 = 이 쿠폰의 재고를 Redis 에 올려 두지 않았다
		throw new ResponseStatusException(HttpStatus.NOT_FOUND);
	}
}

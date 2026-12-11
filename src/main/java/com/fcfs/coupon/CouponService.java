package com.fcfs.coupon;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class CouponService {

	private final StringRedisTemplate redis;

	public CouponService(StringRedisTemplate redis) {
		this.redis = redis;
	}

	/**
	 * 2-0 단계: DB 없이 Redis 만으로 처리한다. 재고는 String, 받은 사용자 명단은 Set.
	 * 명령 하나하나는 Redis 가 순서대로 처리하지만, 네 명령 사이에는 다른 요청이 끼어들 수 있어서
	 * 초과 발급이 난다 (일부러 둔 문제).
	 *
	 * @return 새로 발급했으면 true, 이미 받은 사용자면 false
	 */
	public boolean issue(Long couponId, Long userId) {
		String stockKey = "coupon:" + couponId + ":stock";
		String usersKey = "coupon:" + couponId + ":users";
		String user = String.valueOf(userId);

		if (Boolean.TRUE.equals(redis.opsForSet().isMember(usersKey, user))) {
			return false;
		}
		String stock = redis.opsForValue().get(stockKey);
		if (stock == null) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}
		if (Integer.parseInt(stock) <= 0) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "SOLD_OUT");
		}
		redis.opsForValue().decrement(stockKey);
		redis.opsForSet().add(usersKey, user);
		return true;
	}
}

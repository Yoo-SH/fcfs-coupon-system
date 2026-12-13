package com.fcfs.coupon;

import java.util.List;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
public class CouponService {

	private static final long RESERVED = 1;
	private static final long SOLD_OUT = 0;
	private static final long ALREADY_ISSUED = -1;

	// KEYS[1] = 재고, KEYS[2] = 받은 사용자 명단, ARGV[1] = 사용자 ID
	// Redis 는 스크립트 하나를 끝까지 돌린 뒤에야 다음 명령을 받으므로, 이 네 단계 사이에는 아무도 끼어들지 못한다
	private static final RedisScript<Long> RESERVE_SCRIPT = new DefaultRedisScript<>("""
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

	// 예약 취소: 명단에서 빼는 데 성공했을 때만 재고를 1 되돌린다.
	// 같은 취소가 두 번 실행돼도 재고가 두 번 늘지 않게 하려는 것이다
	private static final RedisScript<Long> CANCEL_SCRIPT = new DefaultRedisScript<>("""
			if redis.call('SREM', KEYS[2], ARGV[1]) == 1 then
				redis.call('INCR', KEYS[1])
				return 1
			end
			return 0
			""", Long.class);

	private final StringRedisTemplate redis;
	private final CouponRepository couponRepository;
	private final CouponIssuanceRepository issuanceRepository;
	// @Transactional 은 같은 클래스 안에서 부른 메서드에는 걸리지 않아서, DB 구간만 직접 트랜잭션으로 감싼다
	private final TransactionTemplate transaction;

	public CouponService(StringRedisTemplate redis, CouponRepository couponRepository,
			CouponIssuanceRepository issuanceRepository, PlatformTransactionManager transactionManager) {
		this.redis = redis;
		this.couponRepository = couponRepository;
		this.issuanceRepository = issuanceRepository;
		this.transaction = new TransactionTemplate(transactionManager);
	}

	/**
	 * 3-1 단계: Redis 가 받을 사람을 먼저 가려내고, 통과한 요청만 DB 에 저장한다.
	 * Redis 와 DB 는 한 트랜잭션으로 묶이지 않으므로, DB 저장이 안 되면 Redis 의 차감과 명단을 직접 되돌린다(보상 처리).
	 *
	 * @return 새로 발급했으면 true, 이미 받은 사용자면 false
	 */
	public boolean issue(Long couponId, Long userId) {
		// ponytail: Redis 한 대 전제. Cluster 로 가면 두 키가 같은 슬롯에 놓이도록 coupon:{1}:stock 처럼 중괄호를 넣어야 한다
		String stockKey = "coupon:" + couponId + ":stock";
		List<String> keys = List.of(stockKey, "coupon:" + couponId + ":users");
		String user = String.valueOf(userId);
		long reserved = redis.execute(RESERVE_SCRIPT, keys, user);

		if (reserved == ALREADY_ISSUED) {
			return false;
		}
		if (reserved == SOLD_OUT) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "SOLD_OUT");
		}
		if (reserved != RESERVED) {
			// -2: 재고 키가 없다 = 이 쿠폰의 재고를 Redis 에 올려 두지 않았다
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}

		boolean saved;
		try {
			saved = transaction.execute(status -> {
				// Redis 가 틀렸을 때를 대비한 마지막 방어선: DB 재고가 없으면 저장하지 않는다
				if (couponRepository.decreaseIfRemaining(couponId) == 0) {
					return false;
				}
				issuanceRepository.save(new CouponIssuance(couponId, userId));
				return true;
			});
		}
		catch (DataIntegrityViolationException e) {
			// DB 에는 이미 이 사용자의 발급 기록이 있다(Redis 명단이 DB 보다 뒤처진 경우).
			// 받은 것은 사실이므로 명단에는 남기고, 이번에 줄인 재고만 되돌린다
			redis.opsForValue().increment(stockKey);
			return false;
		}
		catch (RuntimeException e) {
			// ponytail: 예외가 났다고 DB 에 저장이 안 됐다고 단정할 수는 없다(커밋은 됐는데 응답만 못 받은 경우).
			// 그 경우까지 맞추려면 되돌리기 전에 DB 의 발급 기록을 조회해야 한다
			redis.execute(CANCEL_SCRIPT, keys, user);
			throw e;
		}
		if (!saved) {
			redis.execute(CANCEL_SCRIPT, keys, user);
			throw new ResponseStatusException(HttpStatus.CONFLICT, "SOLD_OUT");
		}
		return true;
	}
}

package com.fcfs.coupon;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class CouponService {

	private final CouponRepository couponRepository;
	private final CouponIssuanceRepository issuanceRepository;

	public CouponService(CouponRepository couponRepository, CouponIssuanceRepository issuanceRepository) {
		this.couponRepository = couponRepository;
		this.issuanceRepository = issuanceRepository;
	}

	/**
	 * 1-2 단계: 쿠폰 행을 미리 잠그지 않고 조건부 UPDATE 한 번으로 재고를 차감한다.
	 * 중복 발급은 UNIQUE(coupon_id, user_id) 가 막는다. 같은 사용자의 두 요청이 동시에 통과하면
	 * 늦은 쪽의 저장이 실패하고(DataIntegrityViolationException), 트랜잭션이 취소되면서 차감도 되돌아간다.
	 *
	 * @return 새로 발급했으면 true, 이미 받은 사용자면 false
	 */
	@Transactional
	public boolean issue(Long couponId, Long userId) {
		if (issuanceRepository.existsByCouponIdAndUserId(couponId, userId)) {
			return false;
		}
		// ponytail: 없는 쿠폰도 0행이라 409 로 나간다. 404 가 필요해지면 0행일 때만 존재 여부를 조회
		if (couponRepository.decreaseIfRemaining(couponId) == 0) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "SOLD_OUT");
		}
		issuanceRepository.save(new CouponIssuance(couponId, userId));
		return true;
	}
}

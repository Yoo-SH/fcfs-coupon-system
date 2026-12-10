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
	 * 1-0 단계: 락 없이 조회 → 차감 → 저장.
	 * 여러 요청이 같은 재고 값을 읽고 각자 차감하므로 초과·중복 발급이 난다 (일부러 둔 문제).
	 *
	 * @return 새로 발급했으면 true, 이미 받은 사용자면 false
	 */
	@Transactional
	public boolean issue(Long couponId, Long userId) {
		if (issuanceRepository.existsByCouponIdAndUserId(couponId, userId)) {
			return false;
		}
		Coupon coupon = couponRepository.findById(couponId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
		if (coupon.isSoldOut()) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "SOLD_OUT");
		}
		coupon.decrease();
		issuanceRepository.save(new CouponIssuance(couponId, userId));
		return true;
	}
}

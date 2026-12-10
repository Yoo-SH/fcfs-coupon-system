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
	 * 1-1 단계: 쿠폰 행을 먼저 잠그고(비관적 락) 그 안에서 중복 확인 → 재고 확인 → 차감 → 저장.
	 * 락보다 중복 확인을 먼저 하면 같은 사용자의 두 요청이 둘 다 통과하는 틈이 남는다.
	 *
	 * @return 새로 발급했으면 true, 이미 받은 사용자면 false
	 */
	@Transactional
	public boolean issue(Long couponId, Long userId) {
		Coupon coupon = couponRepository.findWithLockById(couponId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
		if (issuanceRepository.existsByCouponIdAndUserId(couponId, userId)) {
			return false;
		}
		if (coupon.isSoldOut()) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "SOLD_OUT");
		}
		coupon.decrease();
		issuanceRepository.save(new CouponIssuance(couponId, userId));
		return true;
	}
}

package com.fcfs.coupon;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class CouponController {

	private final CouponService couponService;

	public CouponController(CouponService couponService) {
		this.couponService = couponService;
	}

	// 201 = 새로 발급, 200 = 이미 받은 사용자, 409 = 재고 소진
	@PostMapping("/api/v1/coupons/{couponId}/issue")
	public ResponseEntity<Void> issue(@PathVariable Long couponId, @RequestHeader("X-User-Id") Long userId) {
		boolean issued;
		try {
			issued = couponService.issue(couponId, userId);
		}
		catch (DataIntegrityViolationException e) {
			// 같은 사용자의 동시 요청 중 늦은 쪽: UNIQUE 에 걸려 취소됐으므로 "이미 받음"으로 답한다
			issued = false;
		}
		return ResponseEntity.status(issued ? HttpStatus.CREATED : HttpStatus.OK).build();
	}
}

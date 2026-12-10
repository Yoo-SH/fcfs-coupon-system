package com.fcfs.coupon;

import org.springframework.data.jpa.repository.JpaRepository;

public interface CouponIssuanceRepository extends JpaRepository<CouponIssuance, Long> {

	boolean existsByCouponIdAndUserId(Long couponId, Long userId);
}

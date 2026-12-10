package com.fcfs.coupon;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "coupon_issuances")
public class CouponIssuance {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	private Long couponId;

	private Long userId;

	protected CouponIssuance() {
	}

	public CouponIssuance(Long couponId, Long userId) {
		this.couponId = couponId;
		this.userId = userId;
	}
}

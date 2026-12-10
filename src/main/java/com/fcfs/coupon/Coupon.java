package com.fcfs.coupon;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "coupons")
public class Coupon {

	@Id
	private Long id;

	private int remainingQuantity;

	protected Coupon() {
	}

	public boolean isSoldOut() {
		return remainingQuantity <= 0;
	}

	public void decrease() {
		remainingQuantity--;
	}
}

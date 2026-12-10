package com.fcfs.coupon;

import java.util.Optional;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

public interface CouponRepository extends JpaRepository<Coupon, Long> {

	// SELECT ... FOR UPDATE 로 나간다. 트랜잭션이 끝날 때까지 다른 요청은 이 행에서 기다린다
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	Optional<Coupon> findWithLockById(Long id);
}

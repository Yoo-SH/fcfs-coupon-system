package com.fcfs.coupon;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CouponRepository extends JpaRepository<Coupon, Long> {

	// "남았는지 확인"과 "차감"을 DB 가 한 문장으로 처리하므로 그 사이에 다른 요청이 끼어들 틈이 없다
	// @Modifying: @Query 는 기본이 조회라서, 변경 쿼리는 이걸 붙이지 않으면 실행할 때 예외가 난다
	@Modifying
	@Query("update Coupon c set c.remainingQuantity = c.remainingQuantity - 1"
			+ " where c.id = :id and c.remainingQuantity > 0")
	int decreaseIfRemaining(@Param("id") Long id);
}

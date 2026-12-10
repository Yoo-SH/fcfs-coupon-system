package com.fcfs.coupon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

// 조건부 UPDATE 와 UNIQUE 의 동작은 DB 마다 달라서, 운영과 같은 PostgreSQL 을 컨테이너로 띄워 검증한다
@Testcontainers
@SpringBootTest
class CouponIssueTest {

	private static final long COUPON_ID = 1L;

	// @ServiceConnection: 컨테이너가 뜬 주소·계정으로 DB 접속 설정을 자동으로 바꿔 준다 (포트가 매번 달라서 필요)
	@Container
	@ServiceConnection
	static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17");

	@Autowired
	CouponController controller;

	@Autowired
	JdbcTemplate jdbc;

	@BeforeEach
	void resetStock() {
		jdbc.update("TRUNCATE coupon_issuances RESTART IDENTITY");
		jdbc.update("DELETE FROM coupons");
		setStock(100);
	}

	@Test
	void 처음_요청하면_발급되고_재고가_하나_줄어든다() {
		assertThat(controller.issue(COUPON_ID, 1L).getStatusCode()).isEqualTo(HttpStatus.CREATED);

		assertThat(remaining()).isEqualTo(99);
		assertThat(issuedCount()).isEqualTo(1);
	}

	@Test
	void 이미_받은_사용자가_다시_요청하면_새로_발급하지_않는다() {
		controller.issue(COUPON_ID, 1L);

		assertThat(controller.issue(COUPON_ID, 1L).getStatusCode()).isEqualTo(HttpStatus.OK);

		assertThat(remaining()).isEqualTo(99);
		assertThat(issuedCount()).isEqualTo(1);
	}

	@Test
	void 재고가_없으면_발급을_거절한다() {
		setStock(0);

		assertSoldOut(() -> controller.issue(COUPON_ID, 1L));

		assertThat(issuedCount()).isZero();
	}

	@Test
	void 마지막_한_장이_나간_뒤에는_거절한다() {
		setStock(1);
		controller.issue(COUPON_ID, 1L);

		assertSoldOut(() -> controller.issue(COUPON_ID, 2L));

		assertThat(remaining()).isZero();
		assertThat(issuedCount()).isEqualTo(1);
	}

	@Test
	void 없는_쿠폰은_재고_없음으로_거절한다() {
		assertSoldOut(() -> controller.issue(999L, 1L));
	}

	@Test
	void 서로_다른_300명이_동시에_요청해도_정확히_100장만_나간다() throws Exception {
		List<HttpStatus> results = runConcurrently(300, i -> (long) i);

		assertThat(results).filteredOn(HttpStatus.CREATED::equals).hasSize(100);
		assertThat(results).filteredOn(HttpStatus.CONFLICT::equals).hasSize(200);
		assertThat(remaining()).isZero();
		assertThat(issuedCount()).isEqualTo(100);
	}

	@Test
	void 한_사용자가_동시에_여러_번_요청해도_한_장만_나가고_재고는_한_장만_줄어든다() throws Exception {
		List<HttpStatus> results = runConcurrently(50, i -> 7L);

		assertThat(results).filteredOn(HttpStatus.CREATED::equals).hasSize(1);
		assertThat(results).filteredOn(HttpStatus.OK::equals).hasSize(49);
		// UNIQUE 에 걸려 취소된 요청의 차감이 되돌아갔는지가 핵심
		assertThat(remaining()).isEqualTo(99);
		assertThat(issuedCount()).isEqualTo(1);
	}

	@Test
	void 저장이_UNIQUE에_걸리면_이미_받음으로_답한다() {
		// 동시 요청으로는 이 분기를 매번 밟는다는 보장이 없어서, 서비스가 실패하는 상황을 직접 만든다
		CouponService failing = new CouponService(null, null) {
			@Override
			public boolean issue(Long couponId, Long userId) {
				throw new DataIntegrityViolationException("duplicate key");
			}
		};

		assertThat(new CouponController(failing).issue(COUPON_ID, 1L).getStatusCode()).isEqualTo(HttpStatus.OK);
	}

	private List<HttpStatus> runConcurrently(int requests, java.util.function.IntFunction<Long> userIdOf)
			throws Exception {
		List<Callable<HttpStatus>> tasks = new ArrayList<>();
		for (int i = 1; i <= requests; i++) {
			Long userId = userIdOf.apply(i);
			tasks.add(() -> {
				try {
					return (HttpStatus) controller.issue(COUPON_ID, userId).getStatusCode();
				}
				catch (ResponseStatusException e) {
					return (HttpStatus) e.getStatusCode();
				}
			});
		}
		List<HttpStatus> results = new ArrayList<>();
		try (ExecutorService pool = Executors.newFixedThreadPool(32)) {
			for (Future<HttpStatus> future : pool.invokeAll(tasks)) {
				results.add(future.get());
			}
		}
		return results;
	}

	private void assertSoldOut(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
		assertThatThrownBy(call).isInstanceOfSatisfying(ResponseStatusException.class,
				e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
	}

	private void setStock(int quantity) {
		jdbc.update("INSERT INTO coupons (id, remaining_quantity) VALUES (?, ?)"
				+ " ON CONFLICT (id) DO UPDATE SET remaining_quantity = EXCLUDED.remaining_quantity", COUPON_ID, quantity);
	}

	private int remaining() {
		return jdbc.queryForObject("SELECT remaining_quantity FROM coupons WHERE id = ?", Integer.class, COUPON_ID);
	}

	private int issuedCount() {
		return jdbc.queryForObject("SELECT count(*) FROM coupon_issuances", Integer.class);
	}
}

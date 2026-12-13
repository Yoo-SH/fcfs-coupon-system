package com.fcfs.coupon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntFunction;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

// 3차는 Redis 가 가려내고 DB 가 저장한다. 두 저장소가 서로 맞는지가 핵심이라 둘 다 실제 컨테이너로 띄워 검증한다
@Testcontainers
@SpringBootTest
class CouponIssueTest {

	private static final long COUPON_ID = 1L;

	// @ServiceConnection: 컨테이너가 뜬 주소·계정으로 접속 설정을 자동으로 바꿔 준다 (포트가 매번 달라서 필요)
	@Container
	@ServiceConnection
	static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17");

	// name = "redis": 전용 클래스가 없는 일반 컨테이너라서, 이게 Redis 라는 걸 이름으로 알려 줘야 접속 설정이 잡힌다
	@Container
	@ServiceConnection(name = "redis")
	static GenericContainer<?> redisContainer = new GenericContainer<>("redis:8").withExposedPorts(6379);

	@Autowired
	CouponController controller;

	@Autowired
	StringRedisTemplate redis;

	@Autowired
	JdbcTemplate jdbc;

	@BeforeEach
	void resetStock() {
		redis.delete(redis.keys("coupon:*"));
		jdbc.update("TRUNCATE coupon_issuances RESTART IDENTITY");
		jdbc.update("DELETE FROM coupons");
		setStock(100, 100);
	}

	@Test
	void 처음_요청하면_발급되고_두_저장소에_모두_남는다() {
		assertThat(controller.issue(COUPON_ID, 1L).getStatusCode()).isEqualTo(HttpStatus.CREATED);

		assertThat(redisRemaining()).isEqualTo(99);
		assertThat(redisIssued()).isEqualTo(1);
		assertThat(dbRemaining()).isEqualTo(99);
		assertThat(dbIssued()).isEqualTo(1);
	}

	@Test
	void 이미_받은_사용자가_다시_요청하면_새로_발급하지_않는다() {
		controller.issue(COUPON_ID, 1L);

		assertThat(controller.issue(COUPON_ID, 1L).getStatusCode()).isEqualTo(HttpStatus.OK);

		assertThat(redisRemaining()).isEqualTo(99);
		assertThat(dbRemaining()).isEqualTo(99);
		assertThat(dbIssued()).isEqualTo(1);
	}

	@Test
	void 재고가_없으면_DB에_가지_않고_거절한다() {
		setStock(0, 100);

		assertSoldOut(() -> controller.issue(COUPON_ID, 1L));

		// Redis 에서 걸러졌다면 DB 재고는 손대지 않은 그대로여야 한다
		assertThat(dbRemaining()).isEqualTo(100);
		assertThat(dbIssued()).isZero();
	}

	@Test
	void 마지막_한_장이_나간_뒤에는_거절한다() {
		setStock(1, 1);
		controller.issue(COUPON_ID, 1L);

		assertSoldOut(() -> controller.issue(COUPON_ID, 2L));

		assertThat(redisRemaining()).isZero();
		assertThat(dbIssued()).isEqualTo(1);
	}

	@Test
	void 재고가_준비되지_않은_쿠폰은_찾을_수_없다고_답한다() {
		assertThatThrownBy(() -> controller.issue(999L, 1L)).isInstanceOfSatisfying(ResponseStatusException.class,
				e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
	}

	@Test
	void Redis는_통과했어도_DB_재고가_없으면_발급하지_않는다() {
		setStock(100, 0);

		assertSoldOut(() -> controller.issue(COUPON_ID, 1L));

		assertThat(dbIssued()).isZero();
	}

	@Test
	void 서로_다른_300명이_동시에_요청해도_정확히_100장만_나간다() throws Exception {
		List<HttpStatus> results = runConcurrently(300, i -> (long) i);

		assertThat(results).filteredOn(HttpStatus.CREATED::equals).hasSize(100);
		assertThat(results).filteredOn(HttpStatus.CONFLICT::equals).hasSize(200);
		assertThat(redisRemaining()).isZero();
		assertThat(redisIssued()).isEqualTo(100);
		assertThat(dbRemaining()).isZero();
		assertThat(dbIssued()).isEqualTo(100);
	}

	@Test
	void 한_사용자가_동시에_여러_번_요청해도_한_장만_나간다() throws Exception {
		List<HttpStatus> results = runConcurrently(50, i -> 7L);

		assertThat(results).filteredOn(HttpStatus.CREATED::equals).hasSize(1);
		assertThat(results).filteredOn(HttpStatus.OK::equals).hasSize(49);
		assertThat(redisRemaining()).isEqualTo(99);
		assertThat(dbRemaining()).isEqualTo(99);
		assertThat(dbIssued()).isEqualTo(1);
	}

	@Test
	void DB가_저장을_거절하면_Redis의_명단과_DB의_발급_기록이_어긋나지_않는다() throws Exception {
		setStock(100, 95);

		runConcurrently(300, i -> (long) i);

		assertThat(dbIssued()).isEqualTo(95);
		assertThat(redisIssued()).isEqualTo(dbIssued());
	}

	@Test
	void DB가_거절한_요청은_Redis의_재고와_명단에서_되돌려진다() {
		setStock(100, 0);

		assertSoldOut(() -> controller.issue(COUPON_ID, 1L));

		assertThat(redisRemaining()).isEqualTo(100);
		assertThat(redisIssued()).isZero();
	}

	@Test
	void DB_저장_중에_오류가_나면_Redis와_DB를_모두_요청_전으로_되돌린다() {
		// 발급 기록 테이블을 잠시 치워서, 재고 차감 뒤 저장 단계에서 실제 DB 오류가 나게 한다
		jdbc.execute("ALTER TABLE coupon_issuances RENAME TO coupon_issuances_away");
		try {
			assertThatThrownBy(() -> controller.issue(COUPON_ID, 1L)).isInstanceOf(DataAccessException.class);
		}
		finally {
			jdbc.execute("ALTER TABLE coupon_issuances_away RENAME TO coupon_issuances");
		}

		assertThat(redisRemaining()).isEqualTo(100);
		assertThat(redisIssued()).isZero();
		// 같은 트랜잭션에서 먼저 줄였던 DB 재고도 취소됐는지
		assertThat(dbRemaining()).isEqualTo(100);
		assertThat(dbIssued()).isZero();
	}

	@Test
	void Redis_명단에는_없지만_DB에_발급_기록이_있으면_이미_받음으로_답하고_재고만_되돌린다() {
		// Redis 가 재시작되어 명단을 잃은 상황을 흉내 낸다
		jdbc.update("INSERT INTO coupon_issuances (coupon_id, user_id) VALUES (?, ?)", COUPON_ID, 1L);

		assertThat(controller.issue(COUPON_ID, 1L).getStatusCode()).isEqualTo(HttpStatus.OK);

		assertThat(redisRemaining()).isEqualTo(100);
		assertThat(redisIssued()).isEqualTo(1);
		assertThat(dbRemaining()).isEqualTo(100);
		assertThat(dbIssued()).isEqualTo(1);
	}

	private List<HttpStatus> runConcurrently(int requests, IntFunction<Long> userIdOf) throws Exception {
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

	private void assertSoldOut(ThrowingCallable call) {
		assertThatThrownBy(call).isInstanceOfSatisfying(ResponseStatusException.class,
				e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
	}

	private void setStock(int redisQuantity, int dbQuantity) {
		redis.opsForValue().set("coupon:" + COUPON_ID + ":stock", String.valueOf(redisQuantity));
		jdbc.update("INSERT INTO coupons (id, remaining_quantity) VALUES (?, ?)"
				+ " ON CONFLICT (id) DO UPDATE SET remaining_quantity = EXCLUDED.remaining_quantity", COUPON_ID,
				dbQuantity);
	}

	private int redisRemaining() {
		return Integer.parseInt(redis.opsForValue().get("coupon:" + COUPON_ID + ":stock"));
	}

	private long redisIssued() {
		return redis.opsForSet().size("coupon:" + COUPON_ID + ":users");
	}

	private int dbRemaining() {
		return jdbc.queryForObject("SELECT remaining_quantity FROM coupons WHERE id = ?", Integer.class, COUPON_ID);
	}

	private int dbIssued() {
		return jdbc.queryForObject("SELECT count(*) FROM coupon_issuances", Integer.class);
	}
}

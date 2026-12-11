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
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpStatus;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.server.ResponseStatusException;

// 2차는 발급을 Redis 만으로 처리한다. 가짜 대신 실제 Redis 를 컨테이너로 띄워 검증한다
@Testcontainers
@SpringBootTest
class CouponIssueTest {

	private static final long COUPON_ID = 1L;

	// @ServiceConnection: 컨테이너가 뜬 주소·계정으로 DB 접속 설정을 자동으로 바꿔 준다 (포트가 매번 달라서 필요)
	@Container
	@ServiceConnection
	static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17"); // 발급에는 안 쓰지만 앱이 뜨려면 DB 연결이 필요하다

	// name = "redis": 전용 클래스가 없는 일반 컨테이너라서, 이게 Redis 라는 걸 이름으로 알려 줘야 접속 설정이 잡힌다
	@Container
	@ServiceConnection(name = "redis")
	static GenericContainer<?> redisContainer = new GenericContainer<>("redis:8").withExposedPorts(6379);

	@Autowired
	CouponController controller;

	@Autowired
	StringRedisTemplate redis;

	@BeforeEach
	void resetStock() {
		redis.delete(redis.keys("coupon:*"));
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
	void 재고가_준비되지_않은_쿠폰은_찾을_수_없다고_답한다() {
		assertThatThrownBy(() -> controller.issue(999L, 1L)).isInstanceOfSatisfying(ResponseStatusException.class,
				e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
	}

	@Disabled("2-0 은 일부러 동시성 처리를 넣지 않은 단계라 실패한다. 2-1(Lua Script)에서 다시 켠다")
	@Test
	void 서로_다른_300명이_동시에_요청해도_정확히_100장만_나간다() throws Exception {
		List<HttpStatus> results = runConcurrently(300, i -> (long) i);

		assertThat(results).filteredOn(HttpStatus.CREATED::equals).hasSize(100);
		assertThat(results).filteredOn(HttpStatus.CONFLICT::equals).hasSize(200);
		assertThat(remaining()).isZero();
		assertThat(issuedCount()).isEqualTo(100);
	}

	@Disabled("2-0 은 일부러 동시성 처리를 넣지 않은 단계라 실패한다. 2-1(Lua Script)에서 다시 켠다")
	@Test
	void 한_사용자가_동시에_여러_번_요청해도_한_장만_나가고_재고는_한_장만_줄어든다() throws Exception {
		List<HttpStatus> results = runConcurrently(50, i -> 7L);

		assertThat(results).filteredOn(HttpStatus.CREATED::equals).hasSize(1);
		assertThat(results).filteredOn(HttpStatus.OK::equals).hasSize(49);
		// 같은 사용자의 동시 요청이 재고를 두 번 깎지 않았는지가 핵심
		assertThat(remaining()).isEqualTo(99);
		assertThat(issuedCount()).isEqualTo(1);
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
		redis.opsForValue().set("coupon:" + COUPON_ID + ":stock", String.valueOf(quantity));
	}

	private int remaining() {
		return Integer.parseInt(redis.opsForValue().get("coupon:" + COUPON_ID + ":stock"));
	}

	private long issuedCount() {
		return redis.opsForSet().size("coupon:" + COUPON_ID + ":users");
	}
}

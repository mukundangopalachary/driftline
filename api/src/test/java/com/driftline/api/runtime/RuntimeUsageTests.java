package com.driftline.api.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.driftline.api.TestcontainersConfiguration;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/** The project's runtime usage list reads what the aggregator wrote (decisions/0034). */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class RuntimeUsageTests {

	@Autowired JdbcTemplate jdbc;
	@Autowired RuntimeUsageController controller;

	@Test
	void listsEndpointsSeenWithCallsErrorsAndLifecycleHeaders() {
		long githubId = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
		UUID userId = jdbc.queryForObject("insert into users (github_id, github_login, plan) values (?, ?, 'free') returning id",
				UUID.class, githubId, "u" + githubId);
		UUID projectId = jdbc.queryForObject("insert into projects (user_id, name) values (?, 'shop') returning id",
				UUID.class, userId);
		jdbc.update("""
				insert into runtime_endpoints (project_id, vendor, method, path, first_seen, last_seen, sunset)
				values (?, 'stripe', 'GET', '/v1/customers/:id', now() - interval '2 days', now(), 'Wed, 01 Jul 2026 00:00:00 GMT')""",
				projectId);
		jdbc.update("""
				insert into runtime_hourly (project_id, vendor, method, path, status_class, bucket, calls)
				values (?, 'stripe', 'GET', '/v1/customers/:id', '2xx', date_trunc('hour', now()), 9),
				       (?, 'stripe', 'GET', '/v1/customers/:id', '4xx', date_trunc('hour', now()), 3)""", projectId, projectId);

		var rows = controller.usage(new org.springframework.security.authentication.TestingAuthenticationToken(
				userId.toString(), null), projectId);
		assertThat(rows).singleElement().satisfies(r -> {
			assertThat(r.vendorName()).isEqualTo("Stripe");
			assertThat(r.calls()).isEqualTo(12);
			assertThat(r.errors()).isEqualTo(3);
			assertThat(r.sunset()).contains("2026");
			assertThat(r.apiVersion()).isNull();
		});
	}
}

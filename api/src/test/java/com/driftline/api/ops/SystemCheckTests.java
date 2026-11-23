package com.driftline.api.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.driftline.api.TestcontainersConfiguration;
import com.driftline.api.alert.EmailSender;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
// Spring Boot turns metrics export off in tests unless asked.
@org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics
@Import({ TestcontainersConfiguration.class, SystemCheckTests.Mail.class })
class SystemCheckTests {

	static final String OPS = "ops@example.test";

	@DynamicPropertySource
	static void ops(DynamicPropertyRegistry registry) {
		registry.add("driftline.ops.email", () -> OPS);
	}

	static class Recorder implements EmailSender {

		final List<String> subjects = new ArrayList<>();

		@Override
		public boolean enabled() {
			return true;
		}

		@Override
		public synchronized void send(String to, String subject, String text) {
			subjects.add(to + "|" + subject + "|" + text);
		}
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class Mail {

		@Bean
		@Primary
		Recorder recorder() {
			return new Recorder();
		}
	}

	@Autowired MockMvc mvc;
	@Autowired JdbcTemplate jdbc;
	@Autowired SystemCheck check;
	@Autowired Recorder mail;
	@Autowired StringRedisTemplate redis;
	@Autowired RabbitTemplate rabbit;
	@Autowired org.springframework.amqp.core.AmqpAdmin admin;

	@Test
	void problemsAreFoundAndEmailedOncePerDay() {
		String key = "ops-test-" + UUID.randomUUID();
		UUID vendor = jdbc.queryForObject("select id from vendors where slug = 'stripe'", UUID.class);
		jdbc.update("""
				insert into sources (source_key, vendor_id, kind, url, health, consecutive_failures, last_error)
				values (?, ?, 'openapi_spec', 'https://x.test', 'broken', 3, 'HTTP 404')""", key, vendor);
		// The scan service declares scan.dead (durable, no arguments); it is not running in API tests.
		admin.declareQueue(new org.springframework.amqp.core.Queue("scan.dead", true));
		rabbit.convertAndSend("", "scan.dead", "some-scan-id");

		List<SystemCheck.Problem> problems = check.problems();
		assertThat(problems).extracting(SystemCheck.Problem::message)
			.contains("Vendor source " + key + " is broken: HTTP 404")
			.anyMatch(m -> m.contains("scan jobs failed every attempt"));

		check.report(problems);
		check.report(check.problems());
		List<String> mine = mail.subjects.stream().filter(s -> s.contains(key)).toList();
		assertThat(mine).as("emailed once, not every run").hasSize(1);
		assertThat(mine.get(0)).startsWith(OPS + "|Driftline system check:");
	}

	@Test
	void systemMetricsAreScrapable() throws Exception {
		String body = mvc.perform(get("/actuator/prometheus")).andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString();
		assertThat(body).contains("driftline_sources{health=\"broken\"}", "driftline_scan_queue_depth",
				"driftline_scan_dead_letters", "driftline_alert_deliveries_failed", "driftline_changes_pending_review",
				"driftline_scan_duration_max_seconds");
	}
}

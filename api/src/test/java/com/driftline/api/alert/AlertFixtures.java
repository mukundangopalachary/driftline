package com.driftline.api.alert;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

/** Rows for alert tests, written with plain SQL like the collector writes them, and senders that record. */
final class AlertFixtures {

	private AlertFixtures() {
	}

	record Sent(String address, String subject, String text) {
	}

	static class RecordingEmail implements EmailSender {

		final List<Sent> sent = new ArrayList<>();
		RuntimeException failWith;

		@Override
		public boolean enabled() {
			return true;
		}

		@Override
		public synchronized void send(String to, String subject, String text) {
			if (failWith != null) {
				throw failWith;
			}
			sent.add(new Sent(to, subject, text));
		}

		synchronized List<Sent> to(String address) {
			return sent.stream().filter(s -> s.address().equals(address)).toList();
		}
	}

	static class RecordingSlack implements SlackSender {

		final List<Sent> sent = new ArrayList<>();

		@Override
		public synchronized void send(String webhookUrl, String text) {
			sent.add(new Sent(webhookUrl, null, text));
		}

		synchronized List<Sent> to(String url) {
			return sent.stream().filter(s -> s.address().equals(url)).toList();
		}
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class Senders {

		@Bean
		@Primary
		RecordingEmail recordingEmail() {
			return new RecordingEmail();
		}

		@Bean
		@Primary
		RecordingSlack recordingSlack() {
			return new RecordingSlack();
		}
	}

	/** A user with one project. */
	record Owner(UUID userId, UUID projectId, String email) {
	}

	static Owner owner(JdbcTemplate jdbc, String plan) {
		long githubId = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
		String email = "user-" + githubId + "@example.test";
		UUID userId = jdbc.queryForObject("""
				insert into users (github_id, github_login, email, plan) values (?, ?, ?, ?) returning id""",
				UUID.class, githubId, "u" + githubId, email, plan);
		UUID projectId = jdbc.queryForObject(
				"insert into projects (user_id, name) values (?, 'shop') returning id", UUID.class, userId);
		return new Owner(userId, projectId, email);
	}

	static UUID vendor(JdbcTemplate jdbc, String slug) {
		return jdbc.queryForObject("select id from vendors where slug = ?", UUID.class, slug);
	}

	static void declare(JdbcTemplate jdbc, UUID projectId, String vendorSlug, String version, Instant at) {
		jdbc.update("insert into declared_usage (project_id, vendor_id, api_version, created_at) values (?, ?, ?, ?)",
				projectId, vendor(jdbc, vendorSlug), version, java.sql.Timestamp.from(at));
	}

	/** A change as the collector stores it. Each call uses its own source, so tests never share rows. */
	static UUID change(JdbcTemplate jdbc, String vendorSlug, String version, String type, String severity,
			String status, LocalDate effective, Instant detectedAt) {
		UUID vendorId = vendor(jdbc, vendorSlug);
		UUID sourceId = jdbc.queryForObject("""
				insert into sources (source_key, vendor_id, kind, url) values (?, ?, 'openapi_spec', ?) returning id""",
				UUID.class, "t-" + UUID.randomUUID(), vendorId, "https://example.test/spec.json");
		UUID snapshotId = jdbc.queryForObject("""
				insert into source_snapshots (source_id, fetched_at, content_sha256, size_bytes, content_gzip)
				values (?, now(), ?, 1, '\\x00') returning id""", UUID.class, sourceId, UUID.randomUUID().toString());
		UUID changeId = jdbc.queryForObject("""
				insert into api_changes (vendor_id, source_id, to_snapshot_id, api_version, change_type, severity,
				    summary, effective_date, source_url, source_quote, classifier, status, dedup_key, detected_at,
				    reviewed_at)
				values (?, ?, ?, ?, ?, ?, ?, ?, 'https://example.test/spec.json#/x', '"x": {}', 'spec_diff', ?, ?, ?,
				    case when ? = 'rejected' then now() end)
				returning id""", UUID.class, vendorId, sourceId, snapshotId, version, type, severity,
				"GET /v1/things: response field `x` " + type, effective, status, UUID.randomUUID().toString(),
				java.sql.Timestamp.from(detectedAt), status);
		jdbc.update("insert into api_change_endpoints (api_change_id, http_method, path, field) values (?, 'GET', ?, ?)",
				changeId, "/v1/things", "response.x");
		return changeId;
	}

	static int alertCount(JdbcTemplate jdbc, UUID projectId) {
		Integer n = jdbc.queryForObject("select count(*) from alerts where project_id = ?", Integer.class, projectId);
		return n == null ? 0 : n;
	}
}

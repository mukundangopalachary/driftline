package com.driftline.api.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.driftline.api.TestcontainersConfiguration;
import com.driftline.api.audit.AuditService;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/** decisions/0033: the audit trail is append-only, carries only allowlisted facts, and is purged by the job alone. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class AuditTests {

	@Autowired JdbcTemplate jdbc;
	@Autowired AuditService audit;
	@Autowired ScanRetention retention;

	private AuditService.Target target() {
		return new AuditService.Target(UUID.randomUUID(), UUID.randomUUID(), "o", "r");
	}

	private int count(UUID repo) {
		Integer n = jdbc.queryForObject("select count(*) from audit_events where repository_id = ?", Integer.class, repo);
		return n == null ? 0 : n;
	}

	@Test
	void rowsCannotBeUpdatedOrDeleted() {
		AuditService.Target t = target();
		audit.record("scan.finished", "system", null, t, null, null, Map.of("usages", 3));
		assertThatThrownBy(() -> jdbc.update("update audit_events set action = 'scan.failed' where repository_id = ?",
				t.repositoryId())).hasMessageContaining("append-only");
		assertThatThrownBy(() -> jdbc.update("delete from audit_events where repository_id = ?", t.repositoryId()))
			.hasMessageContaining("append-only");
		assertThat(count(t.repositoryId())).isEqualTo(1);
	}

	@Test
	void onlyAllowlistedFactsAreStored() {
		AuditService.Target t = target();
		assertThatThrownBy(() -> audit.record("scan.finished", "system", null, t, null, null,
				Map.of("token", "ghs_secret"))).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> audit.record("scan.finished", "system", null, t, null, null,
				Map.of("reason", "x".repeat(101)))).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> audit.record("scan.finished", "system", null, t, null, null,
				Map.of("reason", java.util.List.of("nested")))).isInstanceOf(IllegalArgumentException.class);
		assertThat(count(t.repositoryId())).isZero();
	}

	@Test
	void viewsAreWrittenOncePerUserAndRepositoryPerHour() {
		AuditService.Target t = target();
		UUID user = UUID.randomUUID();
		audit.usageViewed(user, t);
		audit.usageViewed(user, t);
		audit.usageViewed(UUID.randomUUID(), t);
		assertThat(count(t.repositoryId())).isEqualTo(2);
		jdbc.queryForObject("select set_config('driftline.audit_maintenance', 'on', false)", String.class);
		try {
			jdbc.update("update audit_events set created_at = now() - interval '2 hours' where actor_user_id = ?", user);
		}
		finally {
			jdbc.queryForObject("select set_config('driftline.audit_maintenance', '', false)", String.class);
		}
		audit.usageViewed(user, t);
		assertThat(count(t.repositoryId())).isEqualTo(3);
	}

	@Test
	void theRetentionJobDeletesEventsOlderThanAYearAndNothingElse() {
		AuditService.Target t = target();
		audit.record("scan.finished", "system", null, t, null, null, Map.of());
		audit.record("scan.finished", "system", null, t, null, null, Map.of());
		jdbc.queryForObject("select set_config('driftline.audit_maintenance', 'on', false)", String.class);
		try {
			jdbc.update("""
					update audit_events set created_at = now() - interval '400 days'
					where id = (select id from audit_events where repository_id = ? limit 1)""", t.repositoryId());
		}
		finally {
			jdbc.queryForObject("select set_config('driftline.audit_maintenance', '', false)", String.class);
		}
		retention.purgeAudit();
		assertThat(count(t.repositoryId())).isEqualTo(1);
		assertThatThrownBy(() -> jdbc.update("delete from audit_events where repository_id = ?", t.repositoryId()))
			.hasMessageContaining("append-only");
	}
}

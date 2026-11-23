package com.driftline.api.github;

import static org.assertj.core.api.Assertions.assertThat;

import com.driftline.api.TestcontainersConfiguration;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/** decisions/0031: older scans' usage goes after 30 days; the newest scan of a repository always stays. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class ScanRetentionTests {

	@Autowired JdbcTemplate jdbc;
	@Autowired ScanRetention retention;

	private UUID repo() {
		long n = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
		UUID user = jdbc.queryForObject("insert into users (github_id, github_login) values (?, ?) returning id", UUID.class, n, "u" + n);
		UUID project = jdbc.queryForObject("insert into projects (user_id, name) values (?, 'p') returning id", UUID.class, user);
		return jdbc.queryForObject("insert into repositories (project_id, owner, name) values (?, 'o', 'r') returning id", UUID.class, project);
	}

	private UUID scanWithUsage(UUID repo, int daysAgo) {
		UUID scan = jdbc.queryForObject("""
				insert into scans (repository_id, commit_sha, status, attempts, finished_at)
				values (?, ?, 'succeeded', 1, ?) returning id""", UUID.class, repo,
				String.format("%040x", ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE)),
				Timestamp.from(Instant.now().minus(daysAgo, ChronoUnit.DAYS)));
		jdbc.update("""
				insert into found_usage (scan_id, vendor_id, http_method, path, file, line, col, kind, symbol, snippet)
				select ?, id, 'GET', '/v1/x', 'a.ts', 1, 1, 'sdk', 's', 'stripe.x.list()' from vendors where slug = 'stripe'""", scan);
		return scan;
	}

	private int usage(UUID scan) {
		Integer n = jdbc.queryForObject("select count(*) from found_usage where scan_id = ?", Integer.class, scan);
		return n == null ? 0 : n;
	}

	@Test
	void olderScansLoseTheirUsageAfter30DaysButTheNewestStays() {
		UUID repo = repo();
		UUID old = scanWithUsage(repo, 45);
		UUID recent = scanWithUsage(repo, 10);
		UUID newest = scanWithUsage(repo, 1);
		UUID otherRepo = repo();
		UUID onlyScan = scanWithUsage(otherRepo, 90); // old, but the newest of its repository

		retention.purge();
		assertThat(usage(old)).isZero();
		assertThat(usage(recent)).isEqualTo(1);
		assertThat(usage(newest)).isEqualTo(1);
		assertThat(usage(onlyScan)).isEqualTo(1);
		assertThat(jdbc.queryForObject("select count(*) from scans where id = ?", Integer.class, old)).as("scan row stays").isEqualTo(1);
	}

	@Test
	void disconnectingARepositoryDeletesItsScansAndUsage() {
		UUID repo = repo();
		UUID scan = scanWithUsage(repo, 1);
		jdbc.update("delete from repositories where id = ?", repo);
		assertThat(usage(scan)).isZero();
		assertThat(jdbc.queryForObject("select count(*) from scans where id = ?", Integer.class, scan)).isZero();
	}
}

package com.driftline.api.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.driftline.api.TestcontainersConfiguration;
import com.driftline.api.audit.AuditService;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

/** Account deletion and its cleanup (decisions/0033, 0035). */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class AccountTests {

	@Autowired JdbcTemplate jdbc;
	@Autowired AccountService accounts;
	@Autowired AuditService audit;

	record Account(UUID userId, String login, UUID projectId) {
	}

	private Account account() {
		long githubId = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
		String login = "u" + githubId;
		UUID userId = jdbc.queryForObject("insert into users (github_id, github_login, plan) values (?, ?, 'free') returning id",
				UUID.class, githubId, login);
		UUID projectId = jdbc.queryForObject("insert into projects (user_id, name) values (?, 'shop') returning id",
				UUID.class, userId);
		return new Account(userId, login, projectId);
	}

	private int count(String sql, Object... args) {
		Integer n = jdbc.queryForObject(sql, Integer.class, args);
		return n == null ? 0 : n;
	}

	@Test
	void aWrongConfirmationDeletesNothing() {
		Account a = account();
		assertThatThrownBy(() -> accounts.delete(a.userId(), "someone-else")).isInstanceOf(ResponseStatusException.class);
		assertThatThrownBy(() -> accounts.delete(a.userId(), null)).isInstanceOf(ResponseStatusException.class);
		assertThat(count("select count(*) from users where id = ?", a.userId())).isEqualTo(1);
	}

	@Test
	void deletingRemovesTheirDataKeepsTheAuditTrailAndNullsNamesAfterThirtyDays() {
		Account a = account();
		UUID repo = jdbc.queryForObject("insert into repositories (project_id, owner, name) values (?, 'octo', 'shop') returning id",
				UUID.class, a.projectId());
		jdbc.update("insert into refresh_tokens (user_id, token_hash, expires_at) values (?, ?, now() + interval '1 day')",
				a.userId(), UUID.randomUUID().toString());
		audit.user("repository.connected", a.userId(), new AuditService.Target(a.projectId(), repo, "octo", "shop"), null,
				null, Map.of());

		accounts.delete(a.userId(), a.login().toUpperCase()); // any case

		assertThat(count("select count(*) from users where id = ?", a.userId())).isZero();
		assertThat(count("select count(*) from projects where id = ?", a.projectId())).isZero();
		assertThat(count("select count(*) from repositories where id = ?", repo)).isZero();
		assertThat(count("select count(*) from refresh_tokens where user_id = ?", a.userId())).isZero();
		// The audit trail stays, and records the deletion.
		assertThat(count("select count(*) from audit_events where project_id = ? and repo_owner = 'octo'", a.projectId()))
			.isEqualTo(1);
		assertThat(count("select count(*) from audit_events where action = 'account.deleted' and actor_user_id = ?",
				a.userId())).isEqualTo(1);

		// Not yet 30 days: names stay.
		assertThat(accounts.nullDeletedAccountNames()).isZero();
		// 31 days later: user id and names are nulled, the rows stay, and the bookkeeping row is gone.
		jdbc.update("update account_deletions set deleted_at = now() - interval '31 days' where user_id = ?", a.userId());
		assertThat(accounts.nullDeletedAccountNames()).isGreaterThanOrEqualTo(2);
		assertThat(count("select count(*) from audit_events where project_id = ? and repo_owner is null and repo_name is null",
				a.projectId())).isEqualTo(1);
		assertThat(count("select count(*) from audit_events where actor_user_id = ?", a.userId())).isZero();
		assertThat(count("select count(*) from audit_events where action = 'account.deleted' and actor_user_id is null")).isGreaterThanOrEqualTo(1);
		assertThat(count("select count(*) from account_deletions where user_id = ?", a.userId())).isZero();
	}

	@Test
	void expiredRefreshTokensArePurgedAndLiveOnesStay() {
		Account a = account();
		jdbc.update("insert into refresh_tokens (user_id, token_hash, expires_at) values (?, 'old-' || gen_random_uuid(), now() - interval '1 day')",
				a.userId());
		jdbc.update("insert into refresh_tokens (user_id, token_hash, expires_at) values (?, 'new-' || gen_random_uuid(), now() + interval '1 day')",
				a.userId());
		accounts.purgeExpiredRefreshTokens();
		assertThat(count("select count(*) from refresh_tokens where user_id = ?", a.userId())).isEqualTo(1);
	}
}

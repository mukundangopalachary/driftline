package com.driftline.api.user;

import com.driftline.api.audit.AuditService;
import com.driftline.api.auth.RevocationService;
import com.driftline.api.config.AppProperties;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/**
 * Account deletion and the daily cleanup that goes with it (decisions/0033, 0035).
 *
 * <ul>
 * <li>Deleting removes the user and, through foreign keys, their projects, repositories, scans, usage, alerts, keys,
 * runtime data and tokens at once.</li>
 * <li>The audit trail is kept, as decisions/0033 says. The deletion is recorded in it, and 30 days later the daily job
 * nulls the user id and repository owner and name in the events of the deleted user and their projects.</li>
 * <li>The daily job also deletes refresh tokens that have expired.</li>
 * </ul>
 * Removing the Driftline GitHub App from the user's GitHub account stays with the user: Driftline cannot do it for them.
 */
@Service
public class AccountService {

	private static final Logger log = LoggerFactory.getLogger(AccountService.class);
	static final int NULLING_DAYS = 30;

	private final JdbcTemplate jdbc;
	private final TransactionTemplate tx;
	private final UserRepository users;
	private final AuditService audit;
	private final RevocationService revocation;
	private final boolean jobsEnabled;

	public AccountService(JdbcTemplate jdbc, TransactionTemplate tx, UserRepository users, AuditService audit,
			RevocationService revocation, AppProperties props) {
		this.jdbc = jdbc;
		this.tx = tx;
		this.users = users;
		this.audit = audit;
		this.revocation = revocation;
		this.jobsEnabled = props.alerts().jobsEnabled();
	}

	/** Deletes the account when {@code confirmLogin} is the user's GitHub login (any case). */
	public void delete(UUID userId, String confirmLogin) {
		User user = users.findById(userId).orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED));
		if (confirmLogin == null || !confirmLogin.trim().equalsIgnoreCase(user.getGithubLogin())) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Type your GitHub login to confirm");
		}
		tx.executeWithoutResult(status -> {
			UUID[] projects = jdbc.queryForList("select id from projects where user_id = ?", UUID.class, userId)
				.toArray(UUID[]::new);
			jdbc.update("insert into account_deletions (user_id, project_ids) values (?, ?)", userId, (Object) projects);
			audit.record("account.deleted", "user", userId, null, null, null, Map.of());
			jdbc.update("delete from users where id = ?", userId);
		});
		// After the commit: the signed-in sessions of a deleted user stop working at once.
		revocation.revokeAllForUser(userId);
	}

	@Scheduled(cron = "0 45 3 * * *", zone = "UTC")
	public void daily() {
		if (jobsEnabled) {
			int tokens = purgeExpiredRefreshTokens();
			int events = nullDeletedAccountNames();
			if (tokens > 0 || events > 0) {
				log.info("deleted {} expired refresh tokens, anonymised {} audit events of deleted accounts", tokens, events);
			}
		}
	}

	public int purgeExpiredRefreshTokens() {
		return jdbc.update("delete from refresh_tokens where expires_at < now()");
	}

	/** Nulls user id and repository names in the audit events of accounts deleted more than 30 days ago. */
	public int nullDeletedAccountNames() {
		Integer events = tx.execute(status -> {
			jdbc.queryForObject("select set_config('driftline.audit_maintenance', 'on', true)", String.class);
			int updated = jdbc.update("""
					update audit_events e
					set actor_user_id = null, repo_owner = null, repo_name = null
					from account_deletions d
					where d.deleted_at < now() - make_interval(days => ?)
					  and (e.actor_user_id = d.user_id or e.project_id = any(d.project_ids))""", NULLING_DAYS);
			jdbc.update("delete from account_deletions where deleted_at < now() - make_interval(days => ?)", NULLING_DAYS);
			return updated;
		});
		return events == null ? 0 : events;
	}
}

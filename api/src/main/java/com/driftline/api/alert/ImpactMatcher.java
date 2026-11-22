package com.driftline.api.alert;

import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Joins accepted vendor changes with declared usage and creates alerts (plan.md Stage 3, decisions/0024, 0025).
 *
 * <ul>
 * <li>Only accepted changes. Held or rejected ones never match. A held change accepted later matches then.</li>
 * <li>Same vendor, and either side's version unknown or both equal.</li>
 * <li>Only changes that became known after the project declared the vendor: detection time, or review time for
 * a change accepted by the reviewer. Older changes stay in the feed but do not alert.</li>
 * <li>One alert per project per change (unique key), and each change is matched once ({@code matched_changes}).</li>
 * </ul>
 */
@Service
public class ImpactMatcher {

	private static final Logger log = LoggerFactory.getLogger(ImpactMatcher.class);
	static final int BATCH = 2000;

	public record Result(int changes, int alerts) {
	}

	private final JdbcTemplate jdbc;
	private final TransactionTemplate tx;

	public ImpactMatcher(JdbcTemplate jdbc, TransactionTemplate tx) {
		this.jdbc = jdbc;
		this.tx = tx;
	}

	/** Matches every waiting change, a batch at a time. */
	public Result matchAll() {
		int changes = 0;
		int alerts = 0;
		while (true) {
			Result batch = matchBatch();
			changes += batch.changes();
			alerts += batch.alerts();
			if (batch.changes() < BATCH) {
				break;
			}
		}
		if (changes > 0) {
			log.info("matched {} changes, {} new alerts", changes, alerts);
		}
		return new Result(changes, alerts);
	}

	/** One batch in one transaction: the alerts and the "matched" marks are stored together or not at all. */
	public Result matchBatch() {
		Result result = tx.execute(status -> matchBatchInTransaction());
		return result == null ? new Result(0, 0) : result;
	}

	private Result matchBatchInTransaction() {
		List<UUID> batch = jdbc.queryForList("""
				select c.id from api_changes c
				where c.status = 'accepted'
				  and not exists (select 1 from matched_changes m where m.api_change_id = c.id)
				order by c.detected_at
				limit ?
				for update of c skip locked""", UUID.class, BATCH);
		if (batch.isEmpty()) {
			return new Result(0, 0);
		}
		UUID[] ids = batch.toArray(UUID[]::new);
		int alerts = jdbc.update("""
				insert into alerts (project_id, api_change_id)
				select distinct u.project_id, c.id
				from api_changes c
				join declared_usage u on u.vendor_id = c.vendor_id
				where c.id = any(?)
				  and (u.api_version is null or c.api_version is null or u.api_version = c.api_version)
				  and coalesce(c.reviewed_at, c.detected_at) >= u.created_at
				on conflict (project_id, api_change_id) do nothing""", (Object) ids);
		jdbc.update("insert into matched_changes (api_change_id) select unnest(?::uuid[]) on conflict do nothing",
				(Object) ids);
		return new Result(batch.size(), alerts);
	}
}

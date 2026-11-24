package com.driftline.api.github;

import com.driftline.api.config.AppProperties;
import com.driftline.api.audit.AuditService;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Scan retention (decisions/0031): usage (code snippets included) of scans finished more than 30 days ago is
 * deleted, except for the newest successful scan of each repository, which is always kept. Scan rows stay as
 * history. Disconnecting a repository or deleting the account removes everything at once (foreign keys cascade).
 * Alert locations (file and line) are kept as evidence.
 */
@Component
public class ScanRetention {

	private static final Logger log = LoggerFactory.getLogger(ScanRetention.class);
	static final int DAYS = 30;

	private final JdbcTemplate jdbc;
	private final boolean enabled;
	private final AuditService audit;
	/** Audit events are kept this long (decisions/0033). */
	static final int AUDIT_DAYS = 365;

	public ScanRetention(JdbcTemplate jdbc, AppProperties props, AuditService audit) {
		this.audit = audit;
		this.jdbc = jdbc;
		this.enabled = props.alerts().jobsEnabled();
	}

	@Scheduled(cron = "0 30 3 * * *", zone = "UTC")
	public void daily() {
		if (enabled) {
			int deleted = purgeAndAudit();
			if (deleted > 0) {
				log.info("deleted {} usage rows of scans older than {} days", deleted, DAYS);
			}
			int events = purgeAudit();
			if (events > 0) {
				log.info("deleted {} audit events older than {} days", events, AUDIT_DAYS);
			}
		}
	}

	/** The scheduled purge, recorded in the audit trail when it deleted something (counts only). */
	@Transactional
	int purgeAndAudit() {
		int deleted = purge();
		if (deleted > 0) {
			audit.record("scan_data.purged", "system", null, null, null, null, Map.of("rows", deleted));
		}
		return deleted;
	}

	/** Deletes audit events past their retention. The only code allowed to (trigger in V12). */
	@Transactional
	public int purgeAudit() {
		jdbc.queryForObject("select set_config('driftline.audit_maintenance', 'on', true)", String.class);
		return jdbc.update("delete from audit_events where created_at < now() - make_interval(days => ?)", AUDIT_DAYS);
	}

	public int purge() {
		return jdbc.update("""
				delete from found_usage f
				using scans s
				where f.scan_id = s.id
				  and s.finished_at < now() - make_interval(days => ?)
				  and s.id <> (select n.id from scans n
				               where n.repository_id = s.repository_id and n.status = 'succeeded'
				               order by n.finished_at desc limit 1)""", DAYS);
	}
}

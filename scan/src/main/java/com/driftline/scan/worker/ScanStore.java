package com.driftline.scan.worker;

import com.driftline.scan.analysis.RepoScanner;
import com.driftline.scan.analysis.UsageHit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Scan rows and found usage (migration V7). */
@Component
public class ScanStore {

	public record Job(UUID scanId, String commitSha, ArchiveSource.Repository repository, int attempts) {
	}

	private final JdbcTemplate jdbc;
	private final TransactionTemplate tx;

	public ScanStore(JdbcTemplate jdbc, TransactionTemplate tx) {
		this.jdbc = jdbc;
		this.tx = tx;
	}

	/**
	 * Marks the scan running and counts the attempt. Empty when there is nothing to do: the scan is unknown, or
	 * already succeeded or failed (a duplicate message, idempotency rule of decisions/0026).
	 */
	public Optional<Job> start(UUID scanId) {
		return jdbc.query("""
				update scans s set status = 'running', attempts = s.attempts + 1, started_at = now(), error = null,
				    updated_at = now()
				from repositories r
				where s.id = ? and r.id = s.repository_id and s.status in ('queued', 'running')
				returning s.id, s.commit_sha, r.provider, r.owner, r.name, r.installation_id, s.attempts""",
				(rs, i) -> new Job(rs.getObject(1, UUID.class), rs.getString(2),
						new ArchiveSource.Repository(rs.getString(3), rs.getString(4), rs.getString(5),
								rs.getObject(6, Long.class)),
						rs.getInt(7)),
				scanId).stream().findFirst();
	}

	/** Replaces the scan's usage and marks it succeeded, in one transaction. Returns the rows stored. */
	public int succeed(UUID scanId, RepoScanner.Result result, Map<String, UUID> vendorIds) {
		Integer stored = tx.execute(status -> {
			jdbc.update("delete from found_usage where scan_id = ?", scanId);
			List<UsageHit> hits = result.hits().stream().filter(h -> vendorIds.containsKey(h.vendor())).toList();
			jdbc.batchUpdate("""
					insert into found_usage (scan_id, vendor_id, http_method, path, file, line, col, kind, symbol, model, snippet)
					values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", hits, 500, (ps, h) -> {
				ps.setObject(1, scanId);
				ps.setObject(2, vendorIds.get(h.vendor()));
				ps.setString(3, h.httpMethod());
				ps.setString(4, h.path());
				ps.setString(5, h.file());
				ps.setInt(6, h.line());
				ps.setInt(7, h.column());
				ps.setString(8, h.kind());
				ps.setString(9, h.symbol().length() > 500 ? h.symbol().substring(0, 500) : h.symbol());
				ps.setString(10, h.model());
				ps.setString(11, h.snippet() == null || h.snippet().length() <= 2000 ? h.snippet() : h.snippet().substring(0, 2000));
			});
			jdbc.update("""
					update scans set status = 'succeeded', files_scanned = ?, files_skipped = ?, truncated = ?,
					    finished_at = now(), updated_at = now()
					where id = ?""", result.filesScanned(), result.filesSkipped(), result.truncated(), scanId);
			// Same transaction as the result: a scan is never finished without its audit event (decisions/0033).
			jdbc.update("""
					insert into audit_events (action, actor_type, project_id, repository_id, repo_owner, repo_name, scan_id,
					    commit_sha, detail)
					select 'scan.finished', 'system', r.project_id, r.id, r.owner, r.name, s.id, s.commit_sha,
					       jsonb_build_object('files_scanned', ?, 'usages', ?, 'attempts', s.attempts)
					from scans s join repositories r on r.id = s.repository_id where s.id = ?""",
					result.filesScanned(), hits.size(), scanId);
			return hits.size();
		});
		return stored == null ? 0 : stored;
	}

	/**
	 * Writes an audit event for this scan (decisions/0033, table audit_events). {@code detail} is a JSON object
	 * built by the caller from numbers and fixed words only, never from repository content or error text.
	 */
	public void audit(UUID scanId, String action, String detailJson) {
		jdbc.update("""
				insert into audit_events (action, actor_type, project_id, repository_id, repo_owner, repo_name, scan_id,
				    commit_sha, detail)
				select ?, 'system', r.project_id, r.id, r.owner, r.name, s.id, s.commit_sha, ?::jsonb
				from scans s join repositories r on r.id = s.repository_id where s.id = ?""", action, detailJson, scanId);
	}

	/** Back to queued for a retry, keeping the error for the record. */
	public void retrying(UUID scanId, String error) {
		jdbc.update("update scans set status = 'queued', error = left(?, 2000), updated_at = now() where id = ?",
				error, scanId);
	}

	public void fail(UUID scanId, String error) {
		tx.executeWithoutResult(status -> {
			jdbc.update("""
					update scans set status = 'failed', error = left(?, 2000), finished_at = now(), updated_at = now()
					where id = ?""", error, scanId);
			audit(scanId, "scan.failed", "{}");
		});
	}

	/**
	 * Queues a scan of a commit. A commit already scanned or queued is not queued again: the existing scan id
	 * comes back with {@code created = false}.
	 */
	public record Queued(UUID scanId, boolean created) {
	}

	public Queued queue(UUID repositoryId, String commitSha) {
		List<UUID> inserted = jdbc.queryForList("""
				insert into scans (repository_id, commit_sha) values (?, ?)
				on conflict (repository_id, commit_sha) do nothing returning id""", UUID.class, repositoryId, commitSha);
		if (!inserted.isEmpty()) {
			return new Queued(inserted.get(0), true);
		}
		return new Queued(jdbc.queryForObject("select id from scans where repository_id = ? and commit_sha = ?",
				UUID.class, repositoryId, commitSha), false);
	}
}

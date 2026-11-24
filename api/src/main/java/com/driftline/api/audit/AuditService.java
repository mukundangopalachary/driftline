package com.driftline.api.audit;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * Audit trail for access to customer repositories (decisions/0033, docs/design/audit-trail.md). Append-only table
 * {@code audit_events} (V12). Callers write inside the transaction of the action they record where there is one,
 * so a failed write fails the action.
 *
 * Only facts from {@link #DETAIL_KEYS} are stored, and values must be numbers, booleans or strings of at most
 * {@link #MAX_VALUE} characters, so nothing from request bodies, tokens or repository content can get in by accident.
 */
@Service
public class AuditService {

	public static final Set<String> DETAIL_KEYS = Set.of("bytes", "files_scanned", "usages", "attempts", "ref",
			"installation_id", "rows", "reason", "rescan", "trigger");
	static final int MAX_VALUE = 100;
	/** One {@code usage.viewed} row per user and repository per hour (decisions/0033). */
	static final String VIEW_WINDOW = "1 hour";

	public record Event(Instant at, String action, String actorType, UUID actorUserId, String commitSha,
			Map<String, Object> detail) {
	}

	public record Target(UUID projectId, UUID repositoryId, String owner, String name) {
	}

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final JdbcTemplate jdbc;

	public AuditService(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	public void record(String action, String actorType, UUID actorUserId, Target target, UUID scanId, String commitSha,
			Map<String, Object> detail) {
		insert(action, actorType, actorUserId, target, scanId, commitSha, detail);
	}

	public void user(String action, UUID userId, Target target, UUID scanId, String commitSha, Map<String, Object> detail) {
		insert(action, "user", userId, target, scanId, commitSha, detail);
	}

	/** A person looked at code snippets. Written at most once per hour per user and repository. */
	public void usageViewed(UUID userId, Target target) {
		jdbc.update("""
				insert into audit_events (action, actor_type, actor_user_id, project_id, repository_id, repo_owner, repo_name)
				select 'usage.viewed', 'user', ?, ?, ?, ?, ?
				where not exists (select 1 from audit_events e
				                  where e.action = 'usage.viewed' and e.actor_user_id = ? and e.repository_id = ?
				                    and e.created_at > now() - interval '%s')""".formatted(VIEW_WINDOW),
				userId, target.projectId(), target.repositoryId(), target.owner(), target.name(), userId,
				target.repositoryId());
	}

	private void insert(String action, String actorType, UUID actorUserId, Target target, UUID scanId, String commitSha,
			Map<String, Object> detail) {
		jdbc.update("""
				insert into audit_events (action, actor_type, actor_user_id, project_id, repository_id, repo_owner,
				    repo_name, scan_id, commit_sha, detail)
				values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb)""", action, actorType, actorUserId,
				target == null ? null : target.projectId(), target == null ? null : target.repositoryId(),
				target == null ? null : target.owner(), target == null ? null : target.name(), scanId, commitSha,
				json(detail));
	}

	static String json(Map<String, Object> detail) {
		Map<String, Object> clean = new LinkedHashMap<>();
		for (Map.Entry<String, Object> e : detail.entrySet()) {
			if (!DETAIL_KEYS.contains(e.getKey())) {
				throw new IllegalArgumentException("audit detail key not allowed: " + e.getKey());
			}
			Object v = e.getValue();
			boolean ok = v instanceof Number || v instanceof Boolean
					|| (v instanceof String s && s.length() <= MAX_VALUE);
			if (!ok) {
				throw new IllegalArgumentException("audit detail value not allowed for " + e.getKey());
			}
			clean.put(e.getKey(), v);
		}
		return JSON.writeValueAsString(clean);
	}

	/** Newest first, for the customer's activity list. */
	public List<Event> forRepository(UUID repositoryId, int limit) {
		return jdbc.query("""
				select created_at, action, actor_type, actor_user_id, commit_sha, detail::text
				from audit_events where repository_id = ? order by created_at desc, id limit ?""",
				(rs, i) -> new Event(rs.getTimestamp(1).toInstant(), rs.getString(2), rs.getString(3),
						rs.getObject(4, UUID.class), rs.getString(5),
						JSON.readValue(rs.getString(6), new tools.jackson.core.type.TypeReference<Map<String, Object>>() {
						})),
				repositoryId, limit);
	}
}

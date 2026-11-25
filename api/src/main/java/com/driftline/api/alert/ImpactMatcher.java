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
 * <li>Found in code (Stage 4, decisions/0030): a change that touches an endpoint or model a scan found in the
 * project's repositories gets the label {@code code} and the file and line in {@code alert_locations}. Declared
 * vendors still alert at vendor level ({@code declared}).</li>
 * <li>Seen in traffic (Stage 6, decisions/0034): a change that touches an endpoint the project's app called in the
 * last 30 days (runtime rollups) gets the label {@code traffic}, the strongest of the three. A runtime call matches
 * an endpoint by path with parameters compared by position, with or without a leading version segment.</li>
 * </ul>
 */
@Service
public class ImpactMatcher {

	private static final Logger log = LoggerFactory.getLogger(ImpactMatcher.class);
	static final int BATCH = 2000;

	/**
	 * Changes (in the batch, bound as the one parameter) that touch usage found in a project's code: the newest
	 * successful scan of each connected repository. A hit is an endpoint the code calls (same path with parameters
	 * compared by position, same method unless either side does not say) or a model name the code uses. Only
	 * changes known after the repository was connected count, like declarations.
	 */
	static final String CODE_HITS = """
			select c.id as change_id, l.project_id, l.repository_id, f.file, f.line, f.col
			from api_changes c
			join (select distinct on (s.repository_id) s.id as scan_id, s.repository_id, r.project_id,
			             r.created_at as connected_at
			      from scans s join repositories r on r.id = s.repository_id
			      where s.status = 'succeeded'
			      order by s.repository_id, s.finished_at desc) l
			  on coalesce(c.reviewed_at, c.detected_at) >= l.connected_at
			join found_usage f on f.scan_id = l.scan_id and f.vendor_id = c.vendor_id
			where c.id = any(?)
			  and ((f.kind in ('sdk', 'url') and exists (
			          select 1 from api_change_endpoints e
			          where e.api_change_id = c.id
			            and regexp_replace(e.path, '\\{[^}]*\\}', '{}', 'g') = regexp_replace(f.path, '\\{[^}]*\\}', '{}', 'g')
			            and (e.http_method is null or f.http_method is null or e.http_method = f.http_method)))
			    or (f.kind = 'model' and c.models is not null and f.model = any(c.models)))""";

	/**
	 * Runtime path pieces (decisions/0034). The library writes ids as {@code :id}; a spec writes {@code {name}}. Both
	 * become {@code {}} and are compared without a leading slash. A spec that leaves out the version segment
	 * (OpenAI, for example) matches a runtime path with it stripped.
	 */
	public static final String SPEC_PATH = "ltrim(regexp_replace(%s, '\\{[^}]*\\}', '{}', 'g'), '/')";
	public static final String RUNTIME_PATH = "ltrim(replace(%s, ':id', '{}'), '/')";
	public static final String STRIP_VERSION = "regexp_replace(%s, '^v[0-9]{1,3}(alpha|beta)?[0-9]{0,2}/', '')";

	/** SQL condition: the runtime endpoint row (alias {@code rt}) is a call to the change's endpoint (alias {@code e}). */
	public static String endpointMatches() {
		String spec = SPEC_PATH.formatted("e.path");
		String runtime = RUNTIME_PATH.formatted("rt.path");
		return "(e.http_method is null or upper(e.http_method) = upper(rt.method)) and (" + spec + " = " + runtime
				+ " or " + spec + " = " + STRIP_VERSION.formatted(runtime) + ")";
	}

	/** Changes (the batch, bound as the one parameter) that touch an endpoint a project's app called recently. */
	static final String TRAFFIC_HITS = """
			select distinct c.id as change_id, rt.project_id
			from api_changes c
			join vendors v on v.id = c.vendor_id
			join runtime_endpoints rt on rt.vendor = v.slug
			     and rt.last_seen >= now() - interval '30 days'
			     and coalesce(c.reviewed_at, c.detected_at) >= rt.first_seen
			     and (rt.api_version = '' or c.api_version is null or rt.api_version = c.api_version)
			where c.id = any(?)
			  and exists (select 1 from api_change_endpoints e where e.api_change_id = c.id and """ + endpointMatches() + ")";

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
		// Found in code first, so a change that also matches a declared vendor keeps the more specific label.
		int inCode = jdbc.update("""
				insert into alerts (project_id, api_change_id, confidence_label)
				select distinct project_id, change_id, 'code' from (%s) hits
				on conflict (project_id, api_change_id) do update set confidence_label = 'code', updated_at = now()
				where alerts.confidence_label = 'declared'
				""".formatted(CODE_HITS), (Object) ids);
		jdbc.update("""
				insert into alert_locations (alert_id, repository_id, file, line, col)
				select a.id, hits.repository_id, hits.file, hits.line, hits.col
				from (%s) hits
				join alerts a on a.project_id = hits.project_id and a.api_change_id = hits.change_id
				on conflict do nothing
				""".formatted(CODE_HITS), (Object) ids);
		// Seen in traffic last: the strongest label wins.
		int inTraffic = jdbc.update("""
				insert into alerts (project_id, api_change_id, confidence_label)
				select project_id, change_id, 'traffic' from (%s) hits
				on conflict (project_id, api_change_id) do update set confidence_label = 'traffic', updated_at = now()
				""".formatted(TRAFFIC_HITS), (Object) ids);
		int alerts = inCode + inTraffic + jdbc.update("""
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

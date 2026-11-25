package com.driftline.api.alert;

import com.driftline.api.project.ProjectService;
import com.driftline.api.user.User;
import com.driftline.api.user.UserRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * What the dashboard reads and changes about alerts (plan.md Stage 3). Every method checks the project belongs to
 * the signed-in user (404 otherwise, like projects).
 *
 * Free users see alerts grouped by vendor, change type and date; premium users also get each endpoint change in
 * the group (decisions/0022). The grouping happens here, so the API never sends free users the per-endpoint detail.
 */
@Service
@Transactional
public class AlertService {

	static final int MAX_ITEMS_PER_GROUP = 200;
	static final int MAX_ALERTS_READ = 10_000;
	static final int MAX_SNOOZE_DAYS = 90;
	private static final List<String> SEVERITY_ORDER = List.of("high", "medium", "low");

	/** {@code locations}: where the project's code uses what changed, for alerts found in code (decisions/0030). */
	public record Item(UUID alertId, String severity, String summary, String endpoints, String sourceUrl,
			String sourceQuote, boolean quoteTruncated, boolean inCode, List<String> locations, long trafficCalls) {
	}

	public record Group(String key, UUID vendorId, String vendorName, String changeType, String severity, int count,
			LocalDate effectiveDate, LocalDate detectedOn, boolean acknowledged, Instant snoozedUntil, boolean muted,
			List<UUID> alertIds, List<Item> items, int hiddenItems, int inCode, int inTraffic, long trafficCalls) {
	}

	public record AlertList(String plan, boolean perEndpoint, List<Group> groups) {
	}

	public record Settings(String alertMode, String effectiveMode, List<String> allowedModes, boolean slackConfigured,
			String slackHint, String alertEmail, List<UUID> mutedVendorIds) {
	}

	private final JdbcTemplate jdbc;
	private final ProjectService projects;
	private final UserRepository users;

	public AlertService(JdbcTemplate jdbc, ProjectService projects, UserRepository users) {
		this.jdbc = jdbc;
		this.projects = projects;
		this.users = users;
	}

	private User user(UUID userId) {
		return users.findById(userId).orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED));
	}

	private record Row(UUID alertId, UUID vendorId, String vendorName, String changeType, String severity,
			LocalDate effectiveDate, LocalDate detectedOn, String summary, String endpoints, String sourceUrl,
			String sourceQuote, boolean quoteTruncated, Instant acknowledgedAt, Instant snoozedUntil, boolean muted,
			boolean inCode, String locations, long trafficCalls) {
	}

	@Transactional(readOnly = true)
	public AlertList list(UUID userId, UUID projectId, boolean includeAcknowledged) {
		projects.get(userId, projectId);
		boolean premium = user(userId).isPremium();
		List<Row> rows = jdbc.query("""
				select a.id, v.id, v.name, c.change_type, c.severity, c.effective_date, (c.detected_at at time zone 'UTC')::date,
				       c.summary,
				       (select string_agg(coalesce(e.http_method || ' ', '') || e.path
				                          || coalesce(' (' || e.field || ')', ''), ', ' order by e.path)
				        from api_change_endpoints e where e.api_change_id = c.id),
				       c.source_url, c.source_quote, c.quote_truncated, a.acknowledged_at, a.snoozed_until,
				       exists (select 1 from vendor_mutes m where m.project_id = a.project_id and m.vendor_id = c.vendor_id),
				       exists (select 1 from alert_locations l0 where l0.alert_id = a.id),
				       (select string_agg(r.owner || '/' || r.name || ' ' || l.file || ':' || l.line, '|' order by r.name, l.file, l.line)
				        from alert_locations l join repositories r on r.id = l.repository_id where l.alert_id = a.id),
				       (select coalesce(sum(rt.calls), 0) from runtime_hourly rt
				        where rt.project_id = a.project_id and rt.vendor = v.slug
				          and rt.bucket >= now() - interval '30 days'
				          and exists (select 1 from api_change_endpoints e where e.api_change_id = c.id
				                      and """ + ImpactMatcher.endpointMatches() + """
				))
				from alerts a
				join api_changes c on c.id = a.api_change_id
				join vendors v on v.id = c.vendor_id
				where a.project_id = ? and (? or a.acknowledged_at is null)
				order by c.detected_at desc, c.summary
				limit ?""", (rs, i) -> new Row(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
				rs.getString(3), rs.getString(4), rs.getString(5), rs.getObject(6, LocalDate.class),
				rs.getObject(7, LocalDate.class), rs.getString(8), rs.getString(9), rs.getString(10), rs.getString(11),
				rs.getBoolean(12), toInstant(rs.getTimestamp(13)), toInstant(rs.getTimestamp(14)), rs.getBoolean(15),
				rs.getBoolean(16), rs.getString(17), rs.getLong(18)),
				projectId, includeAcknowledged, MAX_ALERTS_READ);

		Map<String, List<Row>> grouped = new LinkedHashMap<>();
		for (Row row : rows) {
			String key = row.vendorId() + "|" + row.changeType() + "|" + row.effectiveDate() + "|" + row.detectedOn();
			grouped.computeIfAbsent(key, k -> new ArrayList<>()).add(row);
		}
		List<Group> groups = new ArrayList<>();
		for (var entry : grouped.entrySet()) {
			List<Row> members = entry.getValue();
			Row first = members.get(0);
			String severity = members.stream().map(Row::severity)
				.min((a, b) -> SEVERITY_ORDER.indexOf(a) - SEVERITY_ORDER.indexOf(b)).orElse("low");
			List<Item> items = premium
				? members.stream().limit(MAX_ITEMS_PER_GROUP).map(r -> new Item(r.alertId(), r.severity(), r.summary(),
						r.endpoints(), r.sourceUrl(), r.sourceQuote(), r.quoteTruncated(), r.inCode(),
						r.locations() == null ? List.of() : List.of(r.locations().split("\\|")), r.trafficCalls())).toList()
				: List.of();
			Instant snoozed = members.stream().map(Row::snoozedUntil).filter(s -> s != null && s.isAfter(Instant.now()))
				.max(Instant::compareTo).orElse(null);
			groups.add(new Group(entry.getKey(), first.vendorId(), first.vendorName(), first.changeType(), severity,
					members.size(), first.effectiveDate(), first.detectedOn(),
					members.stream().allMatch(r -> r.acknowledgedAt() != null), snoozed, first.muted(),
					members.stream().map(Row::alertId).toList(), items,
					premium ? Math.max(0, members.size() - MAX_ITEMS_PER_GROUP) : 0,
					(int) members.stream().filter(Row::inCode).count(),
					(int) members.stream().filter(r -> r.trafficCalls() > 0).count(),
					members.stream().mapToLong(Row::trafficCalls).sum()));
		}
		return new AlertList(user(userId).getPlan(), premium, groups);
	}

	public int acknowledge(UUID userId, UUID projectId, List<UUID> alertIds) {
		projects.get(userId, projectId);
		return jdbc.update("""
				update alerts set acknowledged_at = coalesce(acknowledged_at, now()), updated_at = now()
				where project_id = ? and id = any(?)""", projectId, ids(alertIds));
	}

	/** Snooze for 1 to 90 days. 0 days ends a snooze. */
	public int snooze(UUID userId, UUID projectId, List<UUID> alertIds, int days) {
		projects.get(userId, projectId);
		if (days < 0 || days > MAX_SNOOZE_DAYS) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Snooze for 0 to " + MAX_SNOOZE_DAYS + " days");
		}
		Instant until = days == 0 ? null : Instant.now().plus(days, ChronoUnit.DAYS);
		return jdbc.update("update alerts set snoozed_until = ?, updated_at = now() where project_id = ? and id = any(?)",
				until == null ? null : java.sql.Timestamp.from(until), projectId, ids(alertIds));
	}

	@Transactional(readOnly = true)
	public Settings settings(UUID userId, UUID projectId) {
		projects.get(userId, projectId);
		User user = user(userId);
		Map<String, Object> row = jdbc.queryForMap("select alert_mode, slack_webhook_url from projects where id = ?",
				projectId);
		String chosen = (String) row.get("alert_mode");
		String slack = (String) row.get("slack_webhook_url");
		List<String> allowed = Arrays.stream(AlertMode.values()).filter(m -> m.allowedFor(user.isPremium()))
			.map(AlertMode::value).toList();
		List<UUID> muted = jdbc.queryForList("select vendor_id from vendor_mutes where project_id = ?", UUID.class,
				projectId);
		return new Settings(chosen, AlertMode.effective(chosen, user.isPremium()).value(), allowed, slack != null,
				slack == null ? null : "…" + slack.substring(Math.max(0, slack.length() - 4)), user.getEmail(), muted);
	}

	/** null follows the plan's default. */
	public Settings setAlertMode(UUID userId, UUID projectId, String mode) {
		projects.get(userId, projectId);
		if (mode != null) {
			AlertMode parsed;
			try {
				parsed = AlertMode.parse(mode);
			}
			catch (IllegalArgumentException ex) {
				throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown alert mode");
			}
			if (!parsed.allowedFor(user(userId).isPremium())) {
				throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Immediate alerts for every change need premium");
			}
		}
		jdbc.update("update projects set alert_mode = ?, updated_at = now() where id = ?", mode, projectId);
		return settings(userId, projectId);
	}

	/** null removes the webhook. */
	public Settings setSlackWebhook(UUID userId, UUID projectId, String url) {
		projects.get(userId, projectId);
		String trimmed = url == null || url.isBlank() ? null : url.trim();
		if (trimmed != null && (!trimmed.startsWith("https://hooks.slack.com/") || trimmed.length() > 500)) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
					"Use a Slack incoming webhook URL (https://hooks.slack.com/...)");
		}
		jdbc.update("update projects set slack_webhook_url = ?, updated_at = now() where id = ?", trimmed, projectId);
		return settings(userId, projectId);
	}

	public Settings mute(UUID userId, UUID projectId, UUID vendorId, boolean muted) {
		projects.get(userId, projectId);
		if (muted) {
			Integer known = jdbc.queryForObject("select count(*) from vendors where id = ?", Integer.class, vendorId);
			if (known == null || known == 0) {
				throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown vendor");
			}
			jdbc.update("insert into vendor_mutes (project_id, vendor_id) values (?, ?) on conflict do nothing",
					projectId, vendorId);
		}
		else {
			jdbc.update("delete from vendor_mutes where project_id = ? and vendor_id = ?", projectId, vendorId);
		}
		return settings(userId, projectId);
	}

	private static UUID[] ids(List<UUID> alertIds) {
		if (alertIds == null || alertIds.isEmpty() || alertIds.size() > MAX_ALERTS_READ) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Give between 1 and " + MAX_ALERTS_READ + " alerts");
		}
		return alertIds.toArray(UUID[]::new);
	}

	private static Instant toInstant(java.sql.Timestamp timestamp) {
		return timestamp == null ? null : timestamp.toInstant();
	}
}

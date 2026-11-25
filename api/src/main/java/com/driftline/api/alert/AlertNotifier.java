package com.driftline.api.alert;

import com.driftline.api.config.AppProperties;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Sends alerts by email and Slack (decisions/0025).
 *
 * <ul>
 * <li>Immediate: alerts the project's mode sends at once ({@link AlertMode}).</li>
 * <li>Digest: once a day, everything not sent yet.</li>
 * <li>Reminder: once, 7 days before a change's vendor date, unless the alert was acknowledged.</li>
 * </ul>
 *
 * Every send is recorded per alert, channel and kind. An alert already sent immediately is not in the digest.
 * Acknowledged alerts, snoozed alerts (until the snooze ends) and muted vendors send nothing. A send that fails is
 * retried by later runs up to {@code max-attempts}. Delivery is at least once: a crash between sending and
 * recording can repeat one message, never lose one.
 */
@Service
public class AlertNotifier {

	private static final Logger log = LoggerFactory.getLogger(AlertNotifier.class);

	public enum Kind {
		IMMEDIATE("immediate"), DIGEST("digest"), REMINDER("reminder");

		final String value;

		Kind(String value) {
			this.value = value;
		}
	}

	record Row(UUID alertId, UUID projectId, String projectName, String alertMode, String slackWebhookUrl, String email,
			boolean premium, String vendorName, String changeType, String severity, String summary,
			LocalDate effectiveDate, String sourceUrl, String endpoints, boolean inCode, String locations) {
	}

	private record Target(String channel, String address) {
	}

	private final JdbcTemplate jdbc;
	private final EmailSender email;
	private final SlackSender slack;
	private final AlertMessages messages;
	private final int maxAttempts;
	private final Clock clock;

	public AlertNotifier(JdbcTemplate jdbc, EmailSender email, SlackSender slack, AppProperties props, Clock clock) {
		this.jdbc = jdbc;
		this.email = email;
		this.slack = slack;
		this.messages = new AlertMessages(props.frontendUrl(), props.alerts().maxItemsPerMessage());
		this.maxAttempts = props.alerts().maxAttempts();
		this.clock = clock;
	}

	public int sendImmediate() {
		LocalDate today = LocalDate.now(clock);
		return send(Kind.IMMEDIATE, row -> AlertMode.effective(row.alertMode(), row.premium())
			.sendsImmediately(row.severity(), row.effectiveDate(), today));
	}

	public int sendDigest() {
		return send(Kind.DIGEST, row -> true);
	}

	public int sendReminders() {
		return send(Kind.REMINDER, row -> true);
	}

	/** Returns the number of messages sent. */
	private int send(Kind kind, Predicate<Row> wanted) {
		int sent = 0;
		for (String channel : List.of("email", "slack")) {
			if (channel.equals("email") && !email.enabled()) {
				continue;
			}
			Map<UUID, List<Row>> byProject = new LinkedHashMap<>();
			for (Row row : candidates(kind, channel)) {
				if (wanted.test(row)) {
					byProject.computeIfAbsent(row.projectId(), id -> new ArrayList<>()).add(row);
				}
			}
			for (List<Row> rows : byProject.values()) {
				Row first = rows.get(0);
				Target target = new Target(channel, channel.equals("email") ? first.email() : first.slackWebhookUrl());
				if (deliver(kind, target, rows)) {
					sent++;
				}
			}
		}
		return sent;
	}

	private boolean deliver(Kind kind, Target target, List<Row> rows) {
		List<UUID> ids = rows.stream().map(Row::alertId).toList();
		UUID[] idArray = ids.toArray(UUID[]::new);
		jdbc.update("""
				insert into alert_deliveries (alert_id, channel, kind, status, attempts)
				select unnest(?::uuid[]), ?, ?, 'pending', 1
				on conflict (alert_id, channel, kind) do update
				    set attempts = alert_deliveries.attempts + 1, status = 'pending', updated_at = now()""",
				idArray, target.channel(), kind.value);
		AlertMessages.Message message = messages.build(kind, rows, LocalDate.now(clock));
		try {
			if (target.channel().equals("email")) {
				email.send(target.address(), message.subject(), message.text());
			}
			else {
				slack.send(target.address(), message.slackText());
			}
		}
		catch (RuntimeException ex) {
			String error = ex.getClass().getSimpleName() + ": " + ex.getMessage();
			jdbc.update("""
					update alert_deliveries set status = 'failed', last_error = left(?, 1000), updated_at = now()
					where alert_id = any(?) and channel = ? and kind = ?""",
					error, idArray, target.channel(), kind.value);
			log.warn("{} {} for project {} failed: {}", kind.value, target.channel(), rows.get(0).projectId(), error);
			return false;
		}
		jdbc.update("""
				update alert_deliveries set status = 'sent', sent_at = now(), last_error = null, updated_at = now()
				where alert_id = any(?) and channel = ? and kind = ?""", idArray, target.channel(), kind.value);
		return true;
	}

	private List<Row> candidates(Kind kind, String channel) {
		String kindFilter = kind == Kind.REMINDER
			? """
				and c.effective_date between current_date and current_date + %d
				and not exists (select 1 from alert_deliveries d where d.alert_id = a.id and d.channel = ?
				    and d.kind = 'reminder' and (d.status = 'sent' or d.attempts >= ?))
				""".formatted(AlertMode.SOON_DAYS)
			: """
				and not exists (select 1 from alert_deliveries d where d.alert_id = a.id and d.channel = ?
				    and (d.status = 'sent' and d.kind in ('immediate', 'digest')
				         or d.kind = '%s' and d.attempts >= ?))
				""".formatted(kind.value);
		String channelFilter = channel.equals("email") ? "and u.email is not null" : "and p.slack_webhook_url is not null";
		String sql = """
				select a.id, a.project_id, p.name, p.alert_mode, p.slack_webhook_url, u.email, u.plan = 'premium',
				       v.name, c.change_type, c.severity, c.summary, c.effective_date, c.source_url,
				       (select string_agg(coalesce(e.http_method || ' ', '') || e.path
				                          || coalesce(' (' || e.field || ')', ''), ', ' order by e.path)
				        from api_change_endpoints e where e.api_change_id = c.id),
				       exists (select 1 from alert_locations l0 where l0.alert_id = a.id),
				       (select string_agg(r.name || '/' || l.file || ':' || l.line, ', ' order by r.name, l.file, l.line)
				        from alert_locations l join repositories r on r.id = l.repository_id where l.alert_id = a.id)
				from alerts a
				join projects p on p.id = a.project_id
				join users u on u.id = p.user_id
				join api_changes c on c.id = a.api_change_id
				join vendors v on v.id = c.vendor_id
				where a.acknowledged_at is null
				  and (a.snoozed_until is null or a.snoozed_until <= now())
				  and not exists (select 1 from vendor_mutes m where m.project_id = a.project_id
				                  and m.vendor_id = c.vendor_id)
				  %s
				  %s
				order by a.project_id, v.name, c.severity, c.detected_at
				""".formatted(channelFilter, kindFilter);
		return jdbc.query(sql, (rs, i) -> new Row(
				rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4),
				rs.getString(5), rs.getString(6), rs.getBoolean(7), rs.getString(8), rs.getString(9), rs.getString(10),
				rs.getString(11), rs.getObject(12, LocalDate.class), rs.getString(13), rs.getString(14), rs.getBoolean(15),
				rs.getString(16)),
				channel, maxAttempts);
	}
}

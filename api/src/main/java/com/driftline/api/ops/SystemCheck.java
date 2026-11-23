package com.driftline.api.ops;

import com.driftline.api.alert.EmailSender;
import com.driftline.api.config.AppProperties;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Alerting on Driftline itself (plan.md Stage 5). Every 5 minutes: broken or stale vendor sources, scans in the
 * dead-letter queue, alert sends that gave up, a review backlog. Each problem is logged as a warning, and emailed to
 * the operator ({@code OPS_ALERT_EMAIL}) at most once a day per problem (Redis key with a 24-hour TTL).
 */
@Component
public class SystemCheck {

	private static final Logger log = LoggerFactory.getLogger(SystemCheck.class);
	static final Duration REPEAT_AFTER = Duration.ofHours(24);
	static final int REVIEW_BACKLOG = 20;

	public record Problem(String key, String message) {
	}

	private final JdbcTemplate jdbc;
	private final SystemMetrics metrics;
	private final EmailSender email;
	private final StringRedisTemplate redis;
	private final AppProperties props;

	public SystemCheck(JdbcTemplate jdbc, SystemMetrics metrics, EmailSender email, StringRedisTemplate redis,
			AppProperties props) {
		this.jdbc = jdbc;
		this.metrics = metrics;
		this.email = email;
		this.redis = redis;
		this.props = props;
	}

	@Scheduled(fixedDelayString = "PT5M", initialDelayString = "PT2M")
	public void run() {
		if (props.alerts().jobsEnabled()) {
			report(problems());
		}
	}

	public List<Problem> problems() {
		List<Problem> problems = new ArrayList<>();
		jdbc.query("select source_key, coalesce(last_error, '') from sources where active and health = 'broken' order by 1",
				rs -> {
					problems.add(new Problem("source-broken:" + rs.getString(1),
							"Vendor source " + rs.getString(1) + " is broken: " + rs.getString(2)));
				});
		jdbc.query("""
				select source_key from sources where active
				  and (last_success_at is null or last_success_at < now() - interval '24 hours')
				  and created_at < now() - interval '24 hours' order by 1""", rs -> {
			problems.add(new Problem("source-stale:" + rs.getString(1),
					"Vendor source " + rs.getString(1) + " has had no successful check for over 24 hours"));
		});
		double dead = metrics.queue("scan.dead");
		if (dead > 0) {
			problems.add(new Problem("scan-dead-letters", (long) dead + " scan jobs failed every attempt (queue scan.dead)"));
		}
		Long gaveUp = jdbc.queryForObject("""
				select count(*) from alert_deliveries where status = 'failed' and attempts >= ?""", Long.class,
				props.alerts().maxAttempts());
		if (gaveUp != null && gaveUp > 0) {
			problems.add(new Problem("deliveries-gave-up", gaveUp + " alert sends failed " + props.alerts().maxAttempts()
					+ " times and stopped"));
		}
		Long pending = jdbc.queryForObject("select count(*) from api_changes where status = 'pending_review'", Long.class);
		if (pending != null && pending >= REVIEW_BACKLOG) {
			problems.add(new Problem("review-backlog", pending + " LLM changes are waiting for review"));
		}
		return problems;
	}

	void report(List<Problem> problems) {
		List<Problem> fresh = new ArrayList<>();
		for (Problem p : problems) {
			log.warn("system check: {}", p.message());
			Boolean first = redis.opsForValue().setIfAbsent("ops:alerted:" + p.key(), "1", REPEAT_AFTER);
			if (Boolean.TRUE.equals(first)) {
				fresh.add(p);
			}
		}
		String to = props.ops().email();
		if (fresh.isEmpty() || to == null || to.isBlank() || !email.enabled()) {
			return;
		}
		StringBuilder text = new StringBuilder("Driftline found problems with itself:\n\n");
		fresh.forEach(p -> text.append("- ").append(p.message()).append("\n"));
		text.append("\nEach problem is emailed at most once a day while it lasts. Details in the API logs.\n");
		try {
			email.send(to, "Driftline system check: " + fresh.size() + (fresh.size() == 1 ? " problem" : " problems"),
					text.toString());
		}
		catch (RuntimeException ex) {
			log.warn("could not email the system check: {}", ex.getMessage());
			fresh.forEach(p -> redis.delete("ops:alerted:" + p.key())); // try again next run
		}
	}
}

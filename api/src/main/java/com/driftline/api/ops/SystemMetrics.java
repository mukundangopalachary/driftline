package com.driftline.api.ops;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import java.util.List;
import java.util.function.Supplier;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * System metrics (plan.md Stage 5), read from Postgres and RabbitMQ when scraped, so they cover the collector and
 * the scan service too, which have no metrics endpoint of their own. Exposed at /actuator/prometheus.
 */
@Component
public class SystemMetrics implements MeterBinder {

	private final JdbcTemplate jdbc;
	private final AmqpAdmin rabbit;

	public SystemMetrics(JdbcTemplate jdbc, AmqpAdmin rabbit) {
		this.jdbc = jdbc;
		this.rabbit = rabbit;
	}

	@Override
	public void bindTo(MeterRegistry registry) {
		for (String health : List.of("ok", "failing", "broken")) {
			gauge(registry, "driftline.sources", "Active vendor sources by health", () -> count(
					"select count(*) from sources where active and health = ?", health), "health", health);
		}
		gauge(registry, "driftline.sources.stale", "Active sources with no successful check in 24 hours",
				() -> count("select count(*) from sources where active and (last_success_at is null "
						+ "or last_success_at < now() - interval '24 hours')"));
		gauge(registry, "driftline.changes.pending_review", "LLM changes waiting for review",
				() -> count("select count(*) from api_changes where status = 'pending_review'"));
		for (String status : List.of("queued", "running", "failed")) {
			gauge(registry, "driftline.scans", "Scans by status", () -> count(
					"select count(*) from scans where status = ?", status), "status", status);
		}
		gauge(registry, "driftline.scan.duration.max.seconds", "Longest scan finished in the last 24 hours",
				() -> number("select coalesce(max(extract(epoch from finished_at - started_at)), 0) from scans "
						+ "where status = 'succeeded' and finished_at > now() - interval '24 hours'"));
		gauge(registry, "driftline.scan.queue.depth", "Scan jobs waiting in RabbitMQ", () -> queue("scan.jobs"));
		gauge(registry, "driftline.scan.dead_letters", "Scan jobs that failed every attempt", () -> queue("scan.dead"));
		gauge(registry, "driftline.alert.deliveries.failed", "Alert sends that failed and are still unsent",
				() -> count("select count(*) from alert_deliveries where status = 'failed'"));
		gauge(registry, "driftline.changes.unmatched", "Accepted changes the matcher has not handled yet",
				() -> count("select count(*) from api_changes c where c.status = 'accepted' and not exists "
						+ "(select 1 from matched_changes m where m.api_change_id = c.id)"));
	}

	private static void gauge(MeterRegistry registry, String name, String description, Supplier<Number> value,
			String... tags) {
		Gauge.builder(name, value).description(description).tags(tags).register(registry);
	}

	private double count(String sql, Object... args) {
		Long n = jdbc.queryForObject(sql, Long.class, args);
		return n == null ? 0 : n;
	}

	private double number(String sql) {
		Number n = jdbc.queryForObject(sql, Double.class);
		return n == null ? 0 : n.doubleValue();
	}

	/** -1 when RabbitMQ cannot be asked, so a scrape never fails because of it. */
	double queue(String name) {
		try {
			var info = rabbit.getQueueInfo(name);
			return info == null ? 0 : info.getMessageCount();
		}
		catch (RuntimeException ex) {
			return -1;
		}
	}
}

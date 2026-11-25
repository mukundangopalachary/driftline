package com.driftline.aggregator;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Applies one batch from the runtime topic (decisions/0034). Delivery is at least once, so the batch id is recorded in
 * the same transaction as the counts: a redelivered batch finds its id and changes nothing. The caller commits the
 * Kafka offset only after this returns, so a crash in between replays the batch and the id check absorbs it.
 */
@Component
public class BatchProcessor {

	public enum Outcome { APPLIED, DUPLICATE, REJECTED }

	record Message(UUID projectId, UUID batchId, Instant windowStart, List<Counter> counters) {
	}

	record Counter(String vendor, String method, String path, String statusClass, String apiVersion, long count,
			String deprecation, String sunset) {
	}

	private static final Logger log = LoggerFactory.getLogger(BatchProcessor.class);
	private static final JsonMapper JSON = JsonMapper.builder()
		.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
		.build();

	private final JdbcTemplate jdbc;
	private final TransactionTemplate tx;

	public BatchProcessor(JdbcTemplate jdbc, TransactionTemplate tx) {
		this.jdbc = jdbc;
		this.tx = tx;
	}

	/**
	 * REJECTED means the message can never be applied (not JSON, or fields missing): skip it, do not retry. A database
	 * error is thrown, so the caller does not commit the offset and the batch is tried again.
	 */
	public Outcome process(String json) {
		Message m;
		try {
			m = JSON.readValue(json, Message.class);
		}
		catch (JacksonException ex) {
			log.warn("unreadable runtime message skipped: {}", ex.getOriginalMessage());
			return Outcome.REJECTED;
		}
		if (m.projectId() == null || m.batchId() == null || m.windowStart() == null || m.counters() == null) {
			log.warn("runtime message without project, batch id, window or counters skipped");
			return Outcome.REJECTED;
		}
		Outcome outcome = tx.execute(status -> apply(m));
		return outcome == null ? Outcome.REJECTED : outcome;
	}

	private Outcome apply(Message m) {
		if (!projectExists(m.projectId())) {
			log.warn("runtime batch {} for a project that no longer exists skipped", m.batchId());
			return Outcome.REJECTED;
		}
		int inserted = jdbc.update("insert into runtime_batches (batch_id, project_id) values (?, ?) on conflict do nothing",
				m.batchId(), m.projectId());
		if (inserted == 0) {
			return Outcome.DUPLICATE;
		}
		Timestamp window = Timestamp.from(m.windowStart());
		for (Counter c : m.counters()) {
			String version = c.apiVersion() == null ? "" : c.apiVersion();
			jdbc.update("""
					insert into runtime_hourly (project_id, vendor, method, path, api_version, status_class, bucket, calls)
					values (?, ?, ?, ?, ?, ?, date_trunc('hour', ?::timestamptz), ?)
					on conflict (project_id, vendor, method, path, api_version, status_class, bucket)
					do update set calls = runtime_hourly.calls + excluded.calls""",
					m.projectId(), c.vendor(), c.method(), c.path(), version, c.statusClass(), window, c.count());
			jdbc.update("""
					insert into runtime_endpoints (project_id, vendor, method, path, api_version, first_seen, last_seen,
					    deprecation, sunset)
					values (?, ?, ?, ?, ?, ?, ?, ?, ?)
					on conflict (project_id, vendor, method, path, api_version) do update set
					    first_seen = least(runtime_endpoints.first_seen, excluded.first_seen),
					    last_seen = greatest(runtime_endpoints.last_seen, excluded.last_seen),
					    deprecation = coalesce(excluded.deprecation, runtime_endpoints.deprecation),
					    sunset = coalesce(excluded.sunset, runtime_endpoints.sunset)""",
					m.projectId(), c.vendor(), c.method(), c.path(), version, window, window, c.deprecation(), c.sunset());
		}
		return Outcome.APPLIED;
	}

	private boolean projectExists(UUID projectId) {
		Integer n = jdbc.queryForObject("select count(*) from projects where id = ?", Integer.class, projectId);
		return n != null && n > 0;
	}
}

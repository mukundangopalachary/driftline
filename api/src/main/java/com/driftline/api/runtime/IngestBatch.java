package com.driftline.api.runtime;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * One batch from the client library (decisions/0034): counters for one window, nothing else. Parsed strictly:
 * a field not listed here rejects the whole batch, so extra data can never be stored by accident.
 */
public record IngestBatch(UUID batchId, Instant windowStart, List<Counter> counters) {

	public record Counter(String vendor, String method, String path, String statusClass, String apiVersion, long count,
			String deprecation, String sunset) {
	}
}

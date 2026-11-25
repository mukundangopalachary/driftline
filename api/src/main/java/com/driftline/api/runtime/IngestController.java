package com.driftline.api.runtime;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Where the client library sends its minute batches (decisions/0034). Authenticates by project API key (no cookie,
 * no CSRF), limits each key to {@value #LIMIT_PER_MINUTE} batches a minute, cleans the batch and hands it to Kafka.
 * Aggregation is the aggregator's job, not this endpoint's.
 */
@RestController
public class IngestController {

	public static final String PATH = "/api/ingest/v1/batches";
	static final int LIMIT_PER_MINUTE = 120;
	private static final Logger log = LoggerFactory.getLogger(IngestController.class);

	private final ApiKeyService keys;
	private final IngestService ingest;
	private final RuntimeBatchPublisher publisher;
	private final StringRedisTemplate redis;

	public IngestController(ApiKeyService keys, IngestService ingest, RuntimeBatchPublisher publisher,
			StringRedisTemplate redis) {
		this.keys = keys;
		this.ingest = ingest;
		this.publisher = publisher;
		this.redis = redis;
	}

	@PostMapping(PATH)
	public ResponseEntity<Map<String, Object>> receive(
			@RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
			@RequestBody byte[] body) {
		String presented = authorization != null && authorization.startsWith("Bearer ") ? authorization.substring(7).trim() : null;
		ApiKeyService.Principal who = keys.authenticate(presented)
			.orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid API key"));
		if (overLimit(who)) {
			return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).header(HttpHeaders.RETRY_AFTER,
					String.valueOf(60 - Instant.now().getEpochSecond() % 60)).build();
		}
		IngestBatch batch = ingest.parseAndClean(body, Instant.now());
		try {
			publisher.publish(who.projectId(), batch);
		}
		catch (RuntimeException ex) {
			log.error("runtime batch {} for project {} could not be published", batch.batchId(), who.projectId(), ex);
			return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header(HttpHeaders.RETRY_AFTER, "30").build();
		}
		return ResponseEntity.accepted().body(Map.of("accepted", batch.counters().size()));
	}

	private boolean overLimit(ApiKeyService.Principal who) {
		try {
			String key = "rl:ingest:" + who.keyId() + ":" + (Instant.now().getEpochSecond() / 60);
			Long count = redis.opsForValue().increment(key);
			if (count != null && count == 1) {
				redis.expire(key, Duration.ofMinutes(2));
			}
			return count != null && count > LIMIT_PER_MINUTE;
		}
		catch (RuntimeException ex) {
			log.error("Rate limit store unavailable for ingest, letting the batch through", ex);
			return false;
		}
	}
}

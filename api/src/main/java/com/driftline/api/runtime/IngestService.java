package com.driftline.api.runtime;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Validates a runtime batch and cleans it (decisions/0034). The library already replaces id-like path segments, but
 * the server never trusts that: it applies the same rule again, drops query strings, and rejects anything outside
 * the fixed shape. Invalid input is refused with 400 or 422, never stored in part.
 */
@Service
public class IngestService {

	static final int MAX_BODY_BYTES = 256 * 1024;
	static final int MAX_COUNTERS = 500;
	static final int MAX_PATH = 300;
	static final int MAX_FIELD = 100;
	static final Duration MAX_AGE = Duration.ofDays(7);
	static final Duration MAX_FUTURE = Duration.ofMinutes(5);
	static final Set<String> METHODS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS");
	static final Set<String> STATUS_CLASSES = Set.of("1xx", "2xx", "3xx", "4xx", "5xx", "other", "error");
	private static final Pattern VERSION_SEGMENT = Pattern.compile("v\\d{1,3}(alpha|beta)?\\d{0,2}");
	private static final Pattern ACTION_SUFFIX = Pattern.compile(":[A-Za-z]{1,40}");
	private static final Pattern PRINTABLE = Pattern.compile("[\\x20-\\x7e]*");

	private static final JsonMapper JSON = JsonMapper.builder()
		.enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
		.build();

	private final JdbcTemplate jdbc;

	public IngestService(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	public IngestBatch parseAndClean(byte[] body, Instant now) {
		if (body.length > MAX_BODY_BYTES) {
			throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "Batch too large");
		}
		IngestBatch batch;
		try {
			batch = JSON.readValue(body, IngestBatch.class);
		}
		catch (JacksonException ex) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Not a valid batch");
		}
		if (batch.batchId() == null || batch.windowStart() == null || batch.counters() == null) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "batchId, windowStart and counters are required");
		}
		if (batch.windowStart().isBefore(now.minus(MAX_AGE)) || batch.windowStart().isAfter(now.plus(MAX_FUTURE))) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "windowStart is outside the accepted range");
		}
		if (batch.counters().isEmpty() || batch.counters().size() > MAX_COUNTERS) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "1 to " + MAX_COUNTERS + " counters per batch");
		}
		Set<String> vendors = Set.copyOf(jdbc.queryForList("select slug from vendors", String.class));
		List<IngestBatch.Counter> clean = new ArrayList<>();
		for (IngestBatch.Counter c : batch.counters()) {
			clean.add(cleanCounter(c, vendors));
		}
		return new IngestBatch(batch.batchId(), batch.windowStart(), clean);
	}

	private static IngestBatch.Counter cleanCounter(IngestBatch.Counter c, Set<String> vendors) {
		if (c == null || c.vendor() == null || !vendors.contains(c.vendor())) {
			throw unprocessable("unknown vendor");
		}
		if (c.method() == null || !METHODS.contains(c.method())) {
			throw unprocessable("unknown method");
		}
		if (c.statusClass() == null || !STATUS_CLASSES.contains(c.statusClass())) {
			throw unprocessable("unknown status class");
		}
		if (c.count() < 1 || c.count() > 1_000_000_000L) {
			throw unprocessable("count out of range");
		}
		return new IngestBatch.Counter(c.vendor(), c.method(), cleanPath(c.vendor(), c.path()), c.statusClass(),
				text(c.apiVersion()), c.count(), text(c.deprecation()), text(c.sunset()));
	}

	/** A known spec path of the vendor is kept as the library sent it; anything else goes through {@link #cleanPath(String)}. */
	static String cleanPath(String vendor, String path) {
		if (path != null && path.length() <= MAX_PATH && VendorPaths.isKnown(vendor, path)) {
			return path;
		}
		return cleanPath(path);
	}

	/** Query and fragment removed; id-like segments (a digit, or 20+ characters) become {@code :id}; version segments stay. */
	static String cleanPath(String path) {
		if (path == null || path.isEmpty() || path.charAt(0) != '/' || path.length() > MAX_PATH || !PRINTABLE.matcher(path).matches()) {
			throw unprocessable("invalid path");
		}
		int cut = path.indexOf('?');
		int hash = path.indexOf('#');
		if (hash >= 0 && (cut < 0 || hash < cut)) {
			cut = hash;
		}
		String bare = cut >= 0 ? path.substring(0, cut) : path;
		StringBuilder out = new StringBuilder();
		for (String segment : bare.split("/", -1)) {
			if (out.length() > 0 || !segment.isEmpty()) {
				out.append('/');
			}
			if (segment.isEmpty() || segment.equals(":id") || VERSION_SEGMENT.matcher(segment).matches()) {
				out.append(segment);
			}
			else {
				out.append(cleanSegment(segment));
			}
		}
		String result = out.toString();
		return result.isEmpty() ? "/" : result;
	}

	/** An id-like name becomes {@code :id}; a trailing {@code :action} word stays so the path still matches the spec. */
	private static String cleanSegment(String segment) {
		int colon = segment.indexOf(':');
		String name = colon > 0 ? segment.substring(0, colon) : segment;
		String action = colon > 0 && ACTION_SUFFIX.matcher(segment.substring(colon)).matches() ? segment.substring(colon) : "";
		if (action.isEmpty() && colon > 0) {
			return ":id";
		}
		if (name.length() >= 20 || name.chars().anyMatch(Character::isDigit)) {
			return ":id" + action;
		}
		return segment;
	}

	private static String text(String value) {
		if (value == null || value.isBlank()) {
			return null;
		}
		if (value.length() > MAX_FIELD || !PRINTABLE.matcher(value).matches()) {
			throw unprocessable("invalid text field");
		}
		return value;
	}

	private static ResponseStatusException unprocessable(String why) {
		return new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Invalid counter: " + why);
	}
}

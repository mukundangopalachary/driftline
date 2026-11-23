package com.driftline.scan.worker;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.json.JsonMapper;

/**
 * Vendor ids and the path list of each vendor's newest stored spec, read from the collector's tables
 * (decisions/0019). The scanner uses the paths to report usage in the spec's own spelling. Cached for an hour.
 */
@Component
public class VendorSpecs {

	private static final Duration REFRESH = Duration.ofHours(1);
	private static final JsonMapper JSON = JsonMapper.builder().build();

	public record Snapshot(Map<String, UUID> vendorIds, Map<String, Set<String>> specPaths) {
	}

	private final JdbcTemplate jdbc;
	private final Clock clock;
	private Snapshot cached;
	private Instant loadedAt = Instant.MIN;

	@Autowired
	public VendorSpecs(JdbcTemplate jdbc) {
		this(jdbc, Clock.systemUTC());
	}

	VendorSpecs(JdbcTemplate jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	public synchronized Snapshot get() {
		if (cached == null || Instant.now(clock).isAfter(loadedAt.plus(REFRESH))) {
			cached = load();
			loadedAt = Instant.now(clock);
		}
		return cached;
	}

	private Snapshot load() {
		Map<String, UUID> ids = new HashMap<>();
		jdbc.query("select slug, id from vendors", rs -> {
			ids.put(rs.getString(1), rs.getObject(2, UUID.class));
		});
		Map<String, Set<String>> paths = new HashMap<>();
		jdbc.query("""
				select distinct on (s.id) v.slug, ss.content_gzip
				from sources s
				join vendors v on v.id = s.vendor_id
				join source_snapshots ss on ss.source_id = s.id
				where s.kind = 'openapi_spec' and s.active and ss.content_gzip is not null
				order by s.id, ss.fetched_at desc""", rs -> {
			paths.computeIfAbsent(rs.getString(1), k -> new TreeSet<>()).addAll(pathKeys(rs.getBytes(2)));
		});
		return new Snapshot(Map.copyOf(ids), Map.copyOf(paths));
	}

	/**
	 * The keys of the spec's {@code paths} object, read by streaming so a 14 MB spec is never held as a tree. A Google
	 * Discovery document (Gemini, decisions/0029) has no {@code paths}: its methods' {@code flatPath}s are used.
	 */
	static Set<String> pathKeys(byte[] gzipped) {
		Set<String> keys = openApiPathKeys(gzipped);
		return keys.isEmpty() ? discoveryPaths(gzipped) : keys;
	}

	private static Set<String> discoveryPaths(byte[] gzipped) {
		Set<String> paths = new TreeSet<>();
		try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(gzipped))) {
			tools.jackson.databind.JsonNode root = JSON.readTree(in);
			if (root.has("discoveryVersion")) {
				collect(root.path("resources"), paths);
			}
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
		return paths;
	}

	private static void collect(tools.jackson.databind.JsonNode resources, Set<String> paths) {
		for (var resource : resources.properties()) {
			for (var method : resource.getValue().path("methods").properties()) {
				var m = method.getValue();
				paths.add("/" + (m.has("flatPath") ? m.path("flatPath").asString() : m.path("path").asString()));
			}
			collect(resource.getValue().path("resources"), paths);
		}
	}

	private static Set<String> openApiPathKeys(byte[] gzipped) {
		Set<String> keys = new TreeSet<>();
		try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(gzipped));
				JsonParser parser = JSON.createParser(in)) {
			if (parser.nextToken() != JsonToken.START_OBJECT) {
				return keys;
			}
			while (parser.nextToken() == JsonToken.PROPERTY_NAME) {
				String field = parser.currentName();
				parser.nextToken();
				if (!field.equals("paths")) {
					parser.skipChildren();
					continue;
				}
				while (parser.nextToken() == JsonToken.PROPERTY_NAME) {
					keys.add(parser.currentName());
					parser.nextToken();
					parser.skipChildren();
				}
				return keys;
			}
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
		return keys;
	}
}

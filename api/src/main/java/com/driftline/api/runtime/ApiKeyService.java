package com.driftline.api.runtime;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Project API keys for runtime batches (decisions/0034). Format {@code dlk_} plus 43 URL-safe characters (256 random
 * bits). Shown once, stored as SHA-256, revocable. At most {@link #MAX_ACTIVE} active keys per project, so a key can
 * be rotated by creating the next one before revoking the old one.
 */
@Service
public class ApiKeyService {

	public static final String PREFIX = "dlk_";
	static final int MAX_ACTIVE = 5;
	private static final SecureRandom RANDOM = new SecureRandom();

	public record Created(UUID id, String name, String key, String keyPrefix) {
	}

	public record Info(UUID id, String name, String keyPrefix, Instant createdAt, Instant lastUsedAt, Instant revokedAt) {
	}

	/** What a valid key identifies. */
	public record Principal(UUID keyId, UUID projectId) {
	}

	private final JdbcTemplate jdbc;

	public ApiKeyService(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	public Created create(UUID projectId, String name) {
		Integer active = jdbc.queryForObject(
				"select count(*) from project_api_keys where project_id = ? and revoked_at is null", Integer.class, projectId);
		if (active != null && active >= MAX_ACTIVE) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
					"At most " + MAX_ACTIVE + " active keys. Revoke one first.");
		}
		byte[] bytes = new byte[32];
		RANDOM.nextBytes(bytes);
		String key = PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
		String shown = key.substring(0, PREFIX.length() + 4);
		UUID id = jdbc.queryForObject("""
				insert into project_api_keys (project_id, name, key_prefix, key_hash) values (?, ?, ?, ?) returning id""",
				UUID.class, projectId, name.trim(), shown, hash(key));
		return new Created(id, name.trim(), key, shown);
	}

	public List<Info> list(UUID projectId) {
		return jdbc.query("""
				select id, name, key_prefix, created_at, last_used_at, revoked_at from project_api_keys
				where project_id = ? order by created_at desc""",
				(rs, i) -> new Info(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
						rs.getTimestamp(4).toInstant(), rs.getTimestamp(5) == null ? null : rs.getTimestamp(5).toInstant(),
						rs.getTimestamp(6) == null ? null : rs.getTimestamp(6).toInstant()),
				projectId);
	}

	public void revoke(UUID projectId, UUID keyId) {
		if (jdbc.update("update project_api_keys set revoked_at = now() where id = ? and project_id = ? and revoked_at is null",
				keyId, projectId) == 0) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Key not found");
		}
	}

	/** The project a presented key belongs to, if the key exists and is not revoked. Also notes the use (once a minute). */
	public Optional<Principal> authenticate(String presented) {
		if (presented == null || !presented.startsWith(PREFIX) || presented.length() > 100) {
			return Optional.empty();
		}
		Optional<Principal> principal = jdbc.query(
				"select id, project_id from project_api_keys where key_hash = ? and revoked_at is null",
				(rs, i) -> new Principal(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)), hash(presented))
			.stream().findFirst();
		principal.ifPresent(p -> jdbc.update("""
				update project_api_keys set last_used_at = now()
				where id = ? and (last_used_at is null or last_used_at < now() - interval '1 minute')""", p.keyId()));
		return principal;
	}

	static String hash(String key) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8)));
		}
		catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException(ex);
		}
	}
}

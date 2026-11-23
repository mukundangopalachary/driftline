package com.driftline.api.github;

import com.driftline.api.config.AppProperties;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * GitHub App webhooks (decisions/0028). Public, so every delivery must carry a valid
 * {@code X-Hub-Signature-256}: HMAC-SHA256 of the raw body with the webhook secret, compared in constant time.
 *
 * <ul>
 * <li>{@code push} to a connected repository's default branch queues a scan of the pushed commit.</li>
 * <li>{@code installation} with action {@code deleted} forgets the installation.</li>
 * </ul>
 */
@RestController
public class GithubWebhookController {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final AppProperties.App app;
	private final RepositoryService repositories;

	public GithubWebhookController(AppProperties props, RepositoryService repositories) {
		this.app = props.github().app();
		this.repositories = repositories;
	}

	@PostMapping("/api/github/webhook")
	public ResponseEntity<Map<String, Object>> receive(@RequestHeader(name = "X-GitHub-Event", required = false) String event,
			@RequestHeader(name = "X-Hub-Signature-256", required = false) String signature, @RequestBody byte[] body) {
		if (!app.configured()) {
			return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
		}
		if (!validSignature(app.webhookSecret(), body, signature)) {
			return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
		}
		JsonNode payload = JSON.readTree(body);
		long installation = payload.path("installation").path("id").asLong(0);
		if ("push".equals(event) && installation > 0) {
			JsonNode repo = payload.path("repository");
			int queued = repositories.onPush(installation, repo.path("owner").path("login").asString(""),
					repo.path("name").asString(""), payload.path("ref").asString(""),
					payload.path("after").asString(""), repo.path("default_branch").asString(null));
			return ResponseEntity.ok(Map.of("queued", queued));
		}
		if ("installation".equals(event) && "deleted".equals(payload.path("action").asString("")) && installation > 0) {
			repositories.onUninstall(installation);
		}
		return ResponseEntity.ok(Map.of());
	}

	static boolean validSignature(String secret, byte[] body, String header) {
		if (header == null || !header.startsWith("sha256=")) {
			return false;
		}
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
			byte[] expected = mac.doFinal(body);
			byte[] given;
			try {
				given = HexFormat.of().parseHex(header.substring("sha256=".length()));
			}
			catch (IllegalArgumentException ex) {
				return false;
			}
			return MessageDigest.isEqual(expected, given);
		}
		catch (NoSuchAlgorithmException | InvalidKeyException ex) {
			throw new IllegalStateException(ex);
		}
	}
}

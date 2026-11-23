package com.driftline.api.github;

import com.driftline.api.config.AppProperties;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAPublicKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

/**
 * Talks to GitHub as the Driftline GitHub App (decisions/0028).
 *
 * <ul>
 * <li>App JWT: RS256, issuer the App ID, issued 60 s in the past (clock drift), valid 9 minutes (GitHub's limit is
 * 10).</li>
 * <li>Installation token: {@code POST /app/installations/{id}/access_tokens}, valid an hour, cached until 5 minutes
 * before it expires. Read-only contents and metadata, as the app was registered.</li>
 * </ul>
 */
@Component
public class GithubAppClient {

	public record Installation(long id, long accountId, String accountLogin, String accountType) {
	}

	public record Repo(String owner, String name, String defaultBranch, boolean isPrivate) {
	}

	record AccessToken(String token, Instant expiresAt) {
	}

	private final AppProperties.App app;
	private final RestClient github;
	private final Clock clock;
	private final Map<Long, AccessToken> tokens = new ConcurrentHashMap<>();
	private volatile NimbusJwtEncoder encoder;

	public GithubAppClient(AppProperties props, RestClient.Builder builder, Clock clock) {
		this.app = props.github().app();
		this.github = builder.baseUrl(props.github().apiUrl())
			.defaultHeader(HttpHeaders.ACCEPT, "application/vnd.github+json")
			.defaultHeader("X-GitHub-Api-Version", "2022-11-28")
			.build();
		this.clock = clock;
	}

	public boolean configured() {
		return app.configured();
	}

	private void requireConfigured() {
		if (!configured()) {
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "The GitHub App is not set up");
		}
	}

	String appJwt() {
		requireConfigured();
		if (encoder == null) {
			synchronized (this) {
				if (encoder == null) {
					RSAPrivateCrtKey key = GithubAppKeys.parse(app.privateKeyB64());
					try {
						RSAPublicKey pub = (RSAPublicKey) KeyFactory.getInstance("RSA")
							.generatePublic(new RSAPublicKeySpec(key.getModulus(), key.getPublicExponent()));
						RSAKey jwk = new RSAKey.Builder(pub).privateKey(key).build();
						encoder = new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(jwk)));
					}
					catch (java.security.GeneralSecurityException ex) {
						throw new IllegalStateException("cannot use the GitHub App key", ex);
					}
				}
			}
		}
		Instant now = Instant.now(clock);
		JwtClaimsSet claims = JwtClaimsSet.builder()
			.issuer(app.id())
			.issuedAt(now.minusSeconds(60))
			.expiresAt(now.plus(Duration.ofMinutes(9)))
			.build();
		return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(SignatureAlgorithm.RS256).build(), claims))
			.getTokenValue();
	}

	/** Who an installation belongs to. Empty when GitHub does not know it (deleted, or not this app's). */
	public java.util.Optional<Installation> installation(long installationId) {
		try {
			Map<?, ?> body = github.get()
				.uri("/app/installations/{id}", installationId)
				.header(HttpHeaders.AUTHORIZATION, "Bearer " + appJwt())
				.retrieve()
				.body(Map.class);
			Map<?, ?> account = (Map<?, ?>) body.get("account");
			return java.util.Optional.of(new Installation(installationId, ((Number) account.get("id")).longValue(),
					(String) account.get("login"), (String) account.get("type")));
		}
		catch (HttpClientErrorException.NotFound ex) {
			return java.util.Optional.empty();
		}
	}

	String installationToken(long installationId) {
		AccessToken cached = tokens.get(installationId);
		if (cached != null && cached.expiresAt().isAfter(Instant.now(clock).plus(Duration.ofMinutes(5)))) {
			return cached.token();
		}
		Map<?, ?> body = github.post()
			.uri("/app/installations/{id}/access_tokens", installationId)
			.header(HttpHeaders.AUTHORIZATION, "Bearer " + appJwt())
			.retrieve()
			.body(Map.class);
		AccessToken token = new AccessToken((String) body.get("token"), Instant.parse((String) body.get("expires_at")));
		tokens.put(installationId, token);
		return token.token();
	}

	/** Repositories the user gave the installation access to (up to 1,000). */
	public List<Repo> repositories(long installationId) {
		String token = installationToken(installationId);
		List<Repo> repos = new ArrayList<>();
		for (int page = 1; page <= 10; page++) {
			Map<?, ?> body = github.get()
				.uri("/installation/repositories?per_page=100&page={page}", page)
				.header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
				.retrieve()
				.body(Map.class);
			List<?> list = (List<?>) body.get("repositories");
			for (Object item : list) {
				Map<?, ?> repo = (Map<?, ?>) item;
				Map<?, ?> owner = (Map<?, ?>) repo.get("owner");
				repos.add(new Repo((String) owner.get("login"), (String) repo.get("name"),
						(String) repo.get("default_branch"), Boolean.TRUE.equals(repo.get("private"))));
			}
			if (list.size() < 100) {
				break;
			}
		}
		return repos;
	}

	/** The commit a branch points at. */
	public String headSha(long installationId, String owner, String repo, String branch) {
		String sha = github.get()
			.uri("/repos/{owner}/{repo}/commits/{ref}", owner, repo, branch)
			.header(HttpHeaders.AUTHORIZATION, "Bearer " + installationToken(installationId))
			.header(HttpHeaders.ACCEPT, "application/vnd.github.sha")
			.retrieve()
			.body(String.class);
		return sha == null ? null : sha.trim();
	}
}

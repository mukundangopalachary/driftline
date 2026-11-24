package com.driftline.api.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Settings under the {@code driftline.*} prefix. See application.yml. */
@Validated
@ConfigurationProperties("driftline")
public record AppProperties(
		@NotBlank String frontendUrl,
		@Valid @NotNull Jwt jwt,
		@NotNull Duration refreshTtl,
		@Valid @NotNull Cookie cookie,
		@Valid @NotNull RateLimit rateLimit,
		@Valid @NotNull Limits limits,
		@Valid @NotNull Github github,
		@Valid @NotNull Alerts alerts,
		@Valid @NotNull Ops ops) {

	public record Jwt(
			@NotBlank(message = "JWT_PRIVATE_KEY_B64 is not set. Run scripts/gen-dev-keys.sh") String privateKeyB64,
			@NotBlank(message = "JWT_PUBLIC_KEY_B64 is not set. Run scripts/gen-dev-keys.sh") String publicKeyB64,
			@NotBlank String issuer,
			@NotNull Duration accessTtl) {
	}

	public record Cookie(boolean secure) {
	}

	/** {@code requestsPerMinute}: per signed-in user. {@code authRequestsPerMinute}: per client IP on the auth endpoints. */
	public record RateLimit(@Positive int requestsPerMinute, @Positive int authRequestsPerMinute) {
	}

	public record Limits(@Positive int maxProjectsPerUser) {
	}

	/** GitHub API, and the GitHub App used for repo scans (decisions/0026, 0028). */
	public record Github(@NotBlank String apiUrl, @NotBlank String webUrl, @Valid @NotNull App app) {
	}

	/** Blank values mean the GitHub App is not set up: repo connection is off, everything else works. */
	public record App(String id, String slug, String webhookSecret, String privateKeyB64) {

		public boolean configured() {
			return notBlank(id) && notBlank(slug) && notBlank(webhookSecret) && notBlank(privateKeyB64);
		}

		private static boolean notBlank(String s) {
			return s != null && !s.isBlank();
		}
	}

	/** Alerts about Driftline itself. A blank email means log only. */
	public record Ops(String email) {
	}

	/** Matcher and notifier jobs (decisions/0024, 0025). */
	public record Alerts(
			boolean jobsEnabled,
			@Positive int maxAttempts,
			@Positive int maxItemsPerMessage,
			@Valid @NotNull Resend resend) {
	}

	/** Resend email. Without an API key, email alerts are off and Slack still works. */
	public record Resend(@NotBlank String apiUrl, String apiKey, String senderEmail, String senderName) {

		public boolean configured() {
			return apiKey != null && !apiKey.isBlank() && senderEmail != null && !senderEmail.isBlank();
		}
	}
}

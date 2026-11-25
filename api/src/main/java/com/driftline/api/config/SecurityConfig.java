package com.driftline.api.config;

import com.driftline.api.auth.AccessTokenService;
import com.driftline.api.auth.AuthCookies;
import com.driftline.api.auth.CookieBearerTokenResolver;
import com.driftline.api.auth.CsrfCookieFilter;
import com.driftline.api.auth.CsrfEnforcementFilter;
import com.driftline.api.auth.GithubUserService;
import com.driftline.api.auth.OAuthLoginSuccessHandler;
import com.driftline.api.auth.RateLimitFilter;
import com.driftline.api.auth.RefreshTokenService;
import com.driftline.api.auth.RevocationService;
import com.driftline.api.user.UserService;
import jakarta.servlet.DispatcherType;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.web.client.RestClient;

/**
 * Security rules. Decisions: docs/decisions/0006, 0009, 0011, 0015.
 *
 * - Login: GitHub OAuth. After login, tokens travel only in httpOnly cookies.
 * - Every other request: access token (ES256 JWT) read from the cookie, checked against Redis revocation.
 * - CSRF: Spring Security's protection with the cookie repository (the single-page-app variant).
 */
@Configuration
public class SecurityConfig {

	public static final String CSRF_COOKIE = "DRIFTLINE-XSRF";
	public static final String CSRF_HEADER = "X-DRIFTLINE-XSRF";
	public static final String GITHUB_WEBHOOK = "/api/github/webhook";
	/** Runtime batches from the client library: authenticated by project API key, not by cookie (decisions/0034). */
	public static final String INGEST = "/api/ingest/**";

	@Bean
	SecurityFilterChain securityFilterChain(HttpSecurity http, UserService users, AccessTokenService accessTokens,
			RefreshTokenService refreshTokens, RevocationService revocation, AuthCookies cookies,
			StringRedisTemplate redis, AppProperties props, RestClient.Builder restClients) throws Exception {
		CookieCsrfTokenRepository csrfRepository = CookieCsrfTokenRepository.withHttpOnlyFalse();
		// Driftline's own names: XSRF-TOKEN is also Angular's and Laravel's default, and cookies are shared by every
		// app on the same host (any port), so a leftover cookie from another localhost app broke every save.
		csrfRepository.setCookieName(CSRF_COOKIE);
		csrfRepository.setHeaderName(CSRF_HEADER);
		http
			// Sessions stay at Spring's default (IF_REQUIRED): only the OAuth handshake creates one, for its state value,
			// and the success handler invalidates it. Setting the policy explicitly would add a SessionManagementFilter.
			// With cookie tokens every request is authenticated afresh, and that filter treated each one as a new login
			// and cleared the CSRF token, so the cookie was deleted on every other request and saves failed at random
			// (found 2026-11-23, BrowserCsrfTests). The OAuth login still runs its own session strategies.
			.sessionManagement(s -> s.requireExplicitAuthenticationStrategy(true))
			// Plain handler, not the default XOR one, so the frontend can send the cookie value as the header.
			.csrf(csrf -> csrf
				// GitHub's webhook proves itself with an HMAC signature, not a browser cookie (decisions/0028).
				.ignoringRequestMatchers(GITHUB_WEBHOOK, INGEST)
				.csrfTokenRepository(csrfRepository)
				.csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler()))
			.authorizeHttpRequests(auth -> auth
				// Errors are rendered by an internal dispatch to /error. Without this, that dispatch counts as
				// unauthenticated and every error status (400, 403, 404, 409) reached the browser as 401.
				.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
				.requestMatchers("/actuator/health/**").permitAll()
				// Metrics for a scraper inside the Docker network. Nginx does not route /actuator to the outside.
				.requestMatchers("/actuator/prometheus").permitAll()
				.requestMatchers(GITHUB_WEBHOOK, INGEST).permitAll()
				.requestMatchers("/api/auth/oauth2/**").permitAll()
				// Refresh and logout check their own cookies. The access token may already be expired.
				.requestMatchers("/api/auth/refresh", "/api/auth/logout").permitAll()
				.anyRequest().authenticated())
			.oauth2Login(oauth -> oauth
				.authorizationEndpoint(a -> a.baseUri("/api/auth/oauth2/authorization"))
				.redirectionEndpoint(r -> r.baseUri("/api/auth/oauth2/callback/*"))
				// Adds the primary verified email for alerts (decisions/0025).
				.userInfoEndpoint(u -> u.userService(new GithubUserService(restClients, props.github().apiUrl())))
				.successHandler(new OAuthLoginSuccessHandler(users, accessTokens, refreshTokens, cookies, props))
				.failureHandler((request, response, exception) ->
					response.sendRedirect(props.frontendUrl() + "/login?error=oauth")))
			.oauth2ResourceServer(rs -> rs
				.bearerTokenResolver(new CookieBearerTokenResolver())
				.jwt(Customizer.withDefaults()))
			// APIs answer 401, they do not redirect to a login page.
			.exceptionHandling(e -> e.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
			.logout(logout -> logout.disable())
			// The request cache saves denied requests in a session so it can replay them after a form login.
			// We never replay (the success handler redirects to the frontend), so it would only create sessions.
			.requestCache(cache -> cache.disable())
			.addFilterBefore(new com.driftline.api.auth.AuthRateLimitFilter(redis, props.rateLimit().authRequestsPerMinute()),
				org.springframework.security.web.csrf.CsrfFilter.class)
			.addFilterAfter(new CsrfCookieFilter(), BasicAuthenticationFilter.class)
			// Spring skips its CSRF check for cookie-authenticated requests. This filter closes that gap.
			.addFilterBefore(new CsrfEnforcementFilter(csrfRepository, GITHUB_WEBHOOK, "/api/ingest/v1/batches"), BearerTokenAuthenticationFilter.class)
			.addFilterAfter(
				new RateLimitFilter(redis, revocation, cookies, props.rateLimit().requestsPerMinute()),
				BearerTokenAuthenticationFilter.class);
		return http.build();
	}
}

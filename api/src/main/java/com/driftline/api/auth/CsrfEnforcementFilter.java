package com.driftline.api.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Set;
import com.driftline.api.config.SecurityConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Makes sure every state-changing request carries the CSRF header, including requests authenticated by the
 * access-token cookie.
 *
 * Why this exists: Spring Security's resource-server setup switches CSRF protection off for any request in
 * which the bearer token resolver finds a token. That rule assumes tokens come from an Authorization header,
 * which browsers do not attach on their own. Ours come from a cookie, which browsers do attach, so the
 * built-in check would skip exactly the requests that need it. This filter applies the same cookie-versus-header
 * comparison to those requests.
 */
public class CsrfEnforcementFilter extends OncePerRequestFilter {

	private static final Logger log = LoggerFactory.getLogger(CsrfEnforcementFilter.class);
	private static final Set<String> SAFE = Set.of("GET", "HEAD", "OPTIONS", "TRACE");

	private final CsrfTokenRepository repository;
	private final Set<String> exemptPaths;
	private final CsrfTokenRequestAttributeHandler handler = new CsrfTokenRequestAttributeHandler();

	/** {@code exemptPaths}: endpoints that authenticate another way, such as the signed GitHub webhook. */
	public CsrfEnforcementFilter(CsrfTokenRepository repository, String... exemptPaths) {
		this.repository = repository;
		this.exemptPaths = Set.of(exemptPaths);
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		if (SAFE.contains(request.getMethod()) || exemptPaths.contains(request.getRequestURI())) {
			chain.doFilter(request, response);
			return;
		}
		CsrfToken expected = repository.loadToken(request);
		String actual = expected == null ? null : handler.resolveCsrfTokenValue(request, expected);
		if (actual == null || !MessageDigest.isEqual(actual.getBytes(StandardCharsets.UTF_8),
				expected.getToken().getBytes(StandardCharsets.UTF_8))) {
			// Why, without any token values: helps tell a missing header from a stale or duplicate cookie.
			String reason = expected == null ? "no CSRF cookie" : actual == null ? "no CSRF header" : "header does not match cookie";
			long cookies = request.getCookies() == null ? 0
				: java.util.Arrays.stream(request.getCookies()).filter(c -> c.getName().equals(SecurityConfig.CSRF_COOKIE)).count();
			log.warn("CSRF check failed on {} {}: {} ({} CSRF cookies sent)", request.getMethod(), request.getRequestURI(),
					reason, cookies);
			response.sendError(HttpServletResponse.SC_FORBIDDEN);
			return;
		}
		chain.doFilter(request, response);
	}
}

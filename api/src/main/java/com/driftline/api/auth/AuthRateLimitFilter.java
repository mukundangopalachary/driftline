package com.driftline.api.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Rate limit for the unauthenticated auth endpoints (login redirect, OAuth callback, refresh, logout), per client
 * IP, in Redis (decisions/0012, TODO in plan.md). Over the limit: 429 with {@code Retry-After}. Redis down: 503,
 * like {@link RateLimitFilter}. Fixed one-minute windows.
 *
 * The client IP is the {@code X-Real-IP} header that Nginx sets from the socket address (it overwrites anything
 * the client sent), else the socket address. This is only sound while the API is reachable through Nginx alone,
 * as in docker-compose.yml (port 8082 is not published). Direct exposure would let a client pick its own IP.
 */
public class AuthRateLimitFilter extends OncePerRequestFilter {

	private static final Logger log = LoggerFactory.getLogger(AuthRateLimitFilter.class);

	private final StringRedisTemplate redis;
	private final int limitPerMinute;

	public AuthRateLimitFilter(StringRedisTemplate redis, int limitPerMinute) {
		this.redis = redis;
		this.limitPerMinute = limitPerMinute;
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		String path = request.getRequestURI();
		return !(path.startsWith("/api/auth/oauth2/") || path.equals("/api/auth/refresh")
				|| path.equals("/api/auth/logout"));
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		long now = Instant.now().getEpochSecond();
		try {
			String key = "rl:auth:" + clientIp(request) + ":" + (now / 60);
			Long count = redis.opsForValue().increment(key);
			if (count != null && count == 1) {
				redis.expire(key, Duration.ofMinutes(2));
			}
			if (count != null && count > limitPerMinute) {
				log.warn("Auth rate limit exceeded for {} on {}: {} requests this minute", clientIp(request),
						request.getRequestURI(), count);
				response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(60 - now % 60));
				response.setStatus(429);
				return;
			}
		}
		catch (RuntimeException e) {
			log.error("Rate limit store unavailable, rejecting request", e);
			response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
			return;
		}
		chain.doFilter(request, response);
	}

	static String clientIp(HttpServletRequest request) {
		String real = request.getHeader("X-Real-IP");
		return real != null && !real.isBlank() && real.length() <= 45 ? real.trim() : request.getRemoteAddr();
	}
}

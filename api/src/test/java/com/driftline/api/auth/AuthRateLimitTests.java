package com.driftline.api.auth;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.driftline.api.TestcontainersConfiguration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/** Unauthenticated auth endpoints: per client IP, lowered to 3 per minute here (production default 30). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "driftline.rate-limit.auth-requests-per-minute=3")
class AuthRateLimitTests {

	@Autowired MockMvc mvc;

	/** Fixed one-minute windows: do not start in the last seconds of one. */
	@BeforeEach
	void avoidWindowBoundary() throws InterruptedException {
		long second = Instant.now().getEpochSecond() % 60;
		if (second >= 55) {
			Thread.sleep((60 - second + 1) * 1000);
		}
	}

	private static String ip() {
		return "10." + (int) (Math.random() * 250) + "." + (int) (Math.random() * 250) + "." + (int) (Math.random() * 250);
	}

	@Test
	void refreshIsLimitedPerClientIpWith429AndRetryAfter() throws Exception {
		String mine = ip();
		for (int i = 0; i < 3; i++) {
			mvc.perform(post("/api/auth/refresh").header("X-Real-IP", mine)).andExpect(status().isUnauthorized());
		}
		mvc.perform(post("/api/auth/refresh").header("X-Real-IP", mine)).andExpect(status().isTooManyRequests())
			.andExpect(header().exists("Retry-After"));
		// Another client is not affected.
		mvc.perform(post("/api/auth/refresh").header("X-Real-IP", ip())).andExpect(status().isUnauthorized());
	}

	@Test
	void theOAuthLoginRedirectIsLimitedToo() throws Exception {
		String mine = ip();
		for (int i = 0; i < 3; i++) {
			mvc.perform(get("/api/auth/oauth2/authorization/github").header("X-Real-IP", mine))
				.andExpect(status().is3xxRedirection());
		}
		mvc.perform(get("/api/auth/oauth2/authorization/github").header("X-Real-IP", mine))
			.andExpect(status().isTooManyRequests());
	}

	@Test
	void otherEndpointsAreNotCountedHere() throws Exception {
		String mine = ip();
		for (int i = 0; i < 6; i++) {
			mvc.perform(get("/api/auth/me").header("X-Real-IP", mine)).andExpect(status().isUnauthorized());
		}
	}
}

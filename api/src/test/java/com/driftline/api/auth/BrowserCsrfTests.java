package com.driftline.api.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.driftline.api.TestcontainersConfiguration;
import com.driftline.api.user.User;
import com.driftline.api.user.UserRepository;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/**
 * Behaves like the browser: keeps cookies between requests and copies the CSRF cookie into the header, as
 * web/src/lib/api.ts does. Found 2026-11-23: every cookie-authenticated request counted as a new login, and Spring
 * clears the CSRF token on login, so the cookie was deleted on every other request and saves failed at random.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class BrowserCsrfTests {

	@LocalServerPort int port;
	@Autowired UserRepository users;
	@Autowired AccessTokenService accessTokens;

	@Test
	void theCsrfCookieSurvivesRequestsSoEverySaveWorks() throws Exception {
		long githubId = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
		User user = users.save(new User(githubId, "octo-" + githubId, null, null, null));
		// A cookie jar kept by hand: Java's CookieManager refuses cookies for "localhost".
		Map<String, String> jar = new LinkedHashMap<>();
		jar.put("access_token", accessTokens.issue(user.getId()).value());
		URI base = URI.create("http://localhost:" + port);
		HttpClient browser = HttpClient.newHttpClient();

		List<Integer> statuses = new ArrayList<>();
		List<String> csrfSeen = new ArrayList<>();
		for (int i = 0; i < 3; i++) {
			// Page load: reads, which hand out the CSRF cookie. An even number, so a cookie that flips between set and
			// deleted on alternate requests would be missing at the save.
			for (String path : List.of("/api/auth/me", "/api/projects", "/api/vendors", "/api/projects")) {
				keep(jar, browser.send(withCookies(HttpRequest.newBuilder(base.resolve(path)), jar).GET().build(),
						HttpResponse.BodyHandlers.discarding()));
				csrfSeen.add(jar.get("DRIFTLINE-XSRF"));
			}
			HttpResponse<String> save = browser.send(withCookies(HttpRequest.newBuilder(base.resolve("/api/projects")), jar)
				.header("Content-Type", "application/json")
				.header("X-DRIFTLINE-XSRF", jar.getOrDefault("DRIFTLINE-XSRF", ""))
				.POST(HttpRequest.BodyPublishers.ofString("{\"name\": \"p" + i + "\"}"))
				.build(), HttpResponse.BodyHandlers.ofString());
			keep(jar, save);
			statuses.add(save.statusCode());
		}
		assertThat(csrfSeen).as("the CSRF cookie, once issued, stays the same").doesNotContainNull().containsOnly(csrfSeen.get(0));
		assertThat(statuses).containsExactly(201, 201, 201);
	}

	private static HttpRequest.Builder withCookies(HttpRequest.Builder request, Map<String, String> jar) {
		StringBuilder header = new StringBuilder();
		jar.forEach((name, value) -> header.append(header.isEmpty() ? "" : "; ").append(name).append('=').append(value));
		return request.header("Cookie", header.toString());
	}

	/** Applies Set-Cookie like a browser: a past expiry or Max-Age=0 deletes the cookie. */
	private static void keep(Map<String, String> jar, HttpResponse<?> response) {
		for (String setCookie : response.headers().allValues("Set-Cookie")) {
			String[] parts = setCookie.split(";");
			String name = parts[0].substring(0, parts[0].indexOf('=')).trim();
			String value = parts[0].substring(parts[0].indexOf('=') + 1).trim();
			String lower = setCookie.toLowerCase();
			if (value.isEmpty() || lower.contains("max-age=0") || lower.contains("expires=thu, 01 jan 1970")) {
				jar.remove(name);
			}
			else {
				jar.put(name, value);
			}
		}
	}
}

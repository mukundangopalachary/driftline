package com.driftline.api.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.driftline.api.TestcontainersConfiguration;
import com.driftline.api.user.User;
import com.driftline.api.user.UserRepository;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/**
 * Runs the real server on a port. MockMvc skips the servlet container's error dispatch to /error, which is where
 * every error status used to turn into 401 (fixed 2026-11-22 by permitting error dispatches).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class RealServerErrorTests {

	@LocalServerPort int port;
	@Autowired UserRepository users;
	@Autowired AccessTokenService accessTokens;

	private final HttpClient http = HttpClient.newHttpClient();

	private HttpResponse<String> post(String path, String token, boolean csrf, String body) throws Exception {
		String cookies = "access_token=" + token + (csrf ? "; DRIFTLINE-XSRF=t" : "");
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
			.header("Cookie", cookies)
			.header("Content-Type", "application/json")
			.POST(HttpRequest.BodyPublishers.ofString(body));
		if (csrf) {
			request.header("X-DRIFTLINE-XSRF", "t");
		}
		return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
	}

	@Test
	void errorStatusesReachTheBrowserUnchanged() throws Exception {
		long githubId = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
		User user = users.save(new User(githubId, "octo-" + githubId, null, null, null));
		String token = accessTokens.issue(user.getId()).value();

		HttpResponse<String> created = post("/api/projects", token, true, "{\"name\": \"shop\"}");
		assertThat(created.statusCode()).isEqualTo(201);

		assertThat(post("/api/projects", token, true, "{\"name\": \"shop\"}").statusCode())
			.as("duplicate name").isEqualTo(409);
		assertThat(post("/api/projects", token, false, "{\"name\": \"other\"}").statusCode())
			.as("missing CSRF header").isEqualTo(403);
		assertThat(post("/api/projects", "not-a-token", true, "{\"name\": \"x\"}").statusCode())
			.as("bad token").isEqualTo(401);
	}
}

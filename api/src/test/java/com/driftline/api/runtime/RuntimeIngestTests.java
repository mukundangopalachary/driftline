package com.driftline.api.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.driftline.api.TestcontainersConfiguration;
import com.driftline.api.auth.AccessTokenService;
import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** decisions/0034: project API keys, and the ingest endpoint's checks. Kafka is replaced by a recorder. */
@SpringBootTest
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, RuntimeIngestTests.Recorder.class })
class RuntimeIngestTests {

	static class RecordingPublisher implements RuntimeBatchPublisher {
		final List<IngestBatch> batches = new ArrayList<>();
		final List<UUID> projects = new ArrayList<>();
		boolean failing;

		@Override
		public void publish(UUID projectId, IngestBatch batch) {
			if (failing) {
				throw new IllegalStateException("broker down");
			}
			projects.add(projectId);
			batches.add(batch);
		}
	}

	@TestConfiguration
	static class Recorder {
		@Bean
		@Primary
		RecordingPublisher recordingPublisher() {
			return new RecordingPublisher();
		}
	}

	@Autowired MockMvc mvc;
	@Autowired JdbcTemplate jdbc;
	@Autowired AccessTokenService accessTokens;
	@Autowired RecordingPublisher publisher;

	@BeforeEach
	void reset() {
		publisher.batches.clear();
		publisher.projects.clear();
		publisher.failing = false;
	}

	record Owner(UUID userId, UUID projectId) {
	}

	private Owner owner() {
		long n = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
		UUID user = jdbc.queryForObject("insert into users (github_id, github_login) values (?, ?) returning id", UUID.class, n, "u" + n);
		UUID project = jdbc.queryForObject("insert into projects (user_id, name) values (?, 'shop') returning id", UUID.class, user);
		return new Owner(user, project);
	}

	private MockHttpServletRequestBuilder as(Owner o, MockHttpServletRequestBuilder b) {
		return b.cookie(new Cookie("access_token", accessTokens.issue(o.userId()).value()), new Cookie("DRIFTLINE-XSRF", "t"))
			.header("X-DRIFTLINE-XSRF", "t");
	}

	private String newKey(Owner o) throws Exception {
		String body = mvc.perform(as(o, post("/api/projects/" + o.projectId() + "/api-keys"))
				.contentType(MediaType.APPLICATION_JSON).content("{\"name\": \"prod\"}"))
			.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
		return JsonPath.read(body, "$.key");
	}

	private static String batch(String counters) {
		return "{\"batchId\": \"" + UUID.randomUUID() + "\", \"windowStart\": \"" + Instant.now().minusSeconds(30)
				+ "\", \"counters\": [" + counters + "]}";
	}

	private static final String OK_COUNTER = "{\"vendor\": \"stripe\", \"method\": \"GET\", \"path\": \"/v1/customers/cus_Nq81x?expand=x\","
			+ " \"statusClass\": \"2xx\", \"count\": 3, \"deprecation\": \"true\"}";

	private org.springframework.test.web.servlet.ResultActions send(String key, String body) throws Exception {
		MockHttpServletRequestBuilder b = post(IngestController.PATH).contentType(MediaType.APPLICATION_JSON).content(body);
		if (key != null) {
			b.header("Authorization", "Bearer " + key);
		}
		return mvc.perform(b);
	}

	@Test
	void aKeyIsShownOnceListedByPrefixAndRevocable() throws Exception {
		Owner o = owner();
		String key = newKey(o);
		assertThat(key).startsWith("dlk_").hasSize(47);
		String list = mvc.perform(as(o, get("/api/projects/" + o.projectId() + "/api-keys"))).andExpect(status().isOk())
			.andExpect(jsonPath("$[0].keyPrefix").value(key.substring(0, 8))).andReturn().getResponse().getContentAsString();
		assertThat(list).doesNotContain(key).doesNotContain("keyHash");
		assertThat(jdbc.queryForObject("select count(*) from project_api_keys where key_hash = ?", Integer.class, ApiKeyService.hash(key))).isEqualTo(1);
		assertThat(jdbc.queryForObject("select count(*) from project_api_keys where key_hash = ? or key_prefix = ?", Integer.class, key, key)).isZero();

		send(key, batch(OK_COUNTER)).andExpect(status().isAccepted());
		String keyId = JsonPath.read(list, "$[0].id");
		mvc.perform(as(o, delete("/api/projects/" + o.projectId() + "/api-keys/" + keyId))).andExpect(status().isNoContent());
		send(key, batch(OK_COUNTER)).andExpect(status().isUnauthorized());

		Owner stranger = owner();
		mvc.perform(as(stranger, get("/api/projects/" + o.projectId() + "/api-keys"))).andExpect(status().isNotFound());
	}

	@Test
	void atMostFiveActiveKeysPerProject() throws Exception {
		Owner o = owner();
		for (int i = 0; i < 5; i++) {
			newKey(o);
		}
		mvc.perform(as(o, post("/api/projects/" + o.projectId() + "/api-keys")).contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\": \"sixth\"}")).andExpect(status().isUnprocessableEntity());
	}

	@Test
	void aValidBatchIsCleanedAndHandedToTheBrokerForTheKeysProject() throws Exception {
		Owner o = owner();
		String key = newKey(o);
		send(key, batch(OK_COUNTER)).andExpect(status().isAccepted()).andExpect(jsonPath("$.accepted").value(1));
		assertThat(publisher.projects).containsExactly(o.projectId());
		IngestBatch.Counter c = publisher.batches.get(0).counters().get(0);
		assertThat(c.path()).isEqualTo("/v1/customers/:id");
		assertThat(c.count()).isEqualTo(3);
		assertThat(c.deprecation()).isEqualTo("true");
	}

	@Test
	void missingOrWrongKeysAreRefusedWithoutPublishing() throws Exception {
		send(null, batch(OK_COUNTER)).andExpect(status().isUnauthorized());
		send("dlk_" + "x".repeat(43), batch(OK_COUNTER)).andExpect(status().isUnauthorized());
		send("not-a-key", batch(OK_COUNTER)).andExpect(status().isUnauthorized());
		assertThat(publisher.batches).isEmpty();
	}

	@Test
	void anythingOutsideTheFixedShapeIsRejectedWhole() throws Exception {
		String key = newKey(owner());
		send(key, batch(OK_COUNTER.replace("\"count\": 3", "\"count\": 3, \"body\": \"secret\""))).andExpect(status().isBadRequest());
		send(key, batch(OK_COUNTER.replace("stripe", "nonesuch"))).andExpect(status().isUnprocessableEntity());
		send(key, batch(OK_COUNTER.replace("GET", "TRACE"))).andExpect(status().isUnprocessableEntity());
		send(key, batch(OK_COUNTER.replace("\"count\": 3", "\"count\": 0"))).andExpect(status().isUnprocessableEntity());
		send(key, batch(OK_COUNTER.replace("\"2xx\"", "\"200\""))).andExpect(status().isUnprocessableEntity());
		send(key, batch(OK_COUNTER.replace("\"true\"", "\"" + "x".repeat(101) + "\""))).andExpect(status().isUnprocessableEntity());
		send(key, batch("")).andExpect(status().isUnprocessableEntity());
		send(key, "{\"batchId\": \"" + UUID.randomUUID() + "\", \"windowStart\": \"" + Instant.now().minusSeconds(8 * 86400)
				+ "\", \"counters\": [" + OK_COUNTER + "]}").andExpect(status().isUnprocessableEntity());
		send(key, "not json").andExpect(status().isBadRequest());
		assertThat(publisher.batches).isEmpty();
	}

	@Test
	void whenTheBrokerIsDownTheLibraryGets503ToRetryTheSameBatch() throws Exception {
		String key = newKey(owner());
		publisher.failing = true;
		send(key, batch(OK_COUNTER)).andExpect(status().isServiceUnavailable());
	}

	@Test
	void pathsLoseQueriesAndIdLikeSegments() {
		assertThat(IngestService.cleanPath("/v1/charges/ch_3Nq81xAbc/refunds")).isEqualTo("/v1/charges/:id/refunds");
		assertThat(IngestService.cleanPath("/v1/customers?limit=3#x")).isEqualTo("/v1/customers");
		assertThat(IngestService.cleanPath("/repos/octo/shop/issues/12")).isEqualTo("/repos/octo/shop/issues/:id");
		assertThat(IngestService.cleanPath("/v1/aVeryLongOpaqueSegmentWithoutDigits")).isEqualTo("/v1/:id");
		assertThat(IngestService.cleanPath("/v1/customers/:id")).isEqualTo("/v1/customers/:id");
		assertThat(IngestService.cleanPath("/")).isEqualTo("/");
		// A path that is one of the vendor's spec paths is kept as the library sent it.
		assertThat(IngestService.cleanPath("stripe", "/v1/balance_transactions")).isEqualTo("/v1/balance_transactions");
		assertThat(IngestService.cleanPath("github", "/orgs/:id/copilot/metrics/reports/users-1-day")).isEqualTo("/orgs/:id/copilot/metrics/reports/users-1-day");
		assertThat(IngestService.cleanPath("openai", "/v1/threads/:id/messages")).isEqualTo("/v1/threads/:id/messages");
		assertThat(IngestService.cleanPath("stripe", "/v1/made_up_endpoint_name_long/cus_1")).isEqualTo("/v1/:id/:id");
		assertThat(IngestService.cleanPath("/v1beta/models/gemini-2.5-flash:generateContent")).isEqualTo("/v1beta/models/:id:generateContent");
		assertThat(IngestService.cleanPath("/v1alpha/files/abc123")).isEqualTo("/v1alpha/files/:id");
		assertThat(IngestService.cleanPath("/v1/things/x:not-an-action9")).isEqualTo("/v1/things/:id");
	}
}

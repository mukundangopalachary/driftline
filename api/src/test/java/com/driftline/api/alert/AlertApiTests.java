package com.driftline.api.alert;

import static com.driftline.api.alert.AlertFixtures.change;
import static com.driftline.api.alert.AlertFixtures.declare;
import static com.driftline.api.alert.AlertFixtures.owner;
import static com.driftline.api.alert.AlertFixtures.vendor;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.driftline.api.TestcontainersConfiguration;
import com.driftline.api.alert.AlertFixtures.Owner;
import com.driftline.api.auth.AccessTokenService;
import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, AlertFixtures.Senders.class })
class AlertApiTests {

	@Autowired MockMvc mvc;
	@Autowired JdbcTemplate jdbc;
	@Autowired ImpactMatcher matcher;
	@Autowired AccessTokenService accessTokens;

	static final Instant DECLARED = Instant.now().minus(1, ChronoUnit.HOURS);
	static final Instant LATER = Instant.now().minus(1, ChronoUnit.MINUTES);

	private MockHttpServletRequestBuilder as(Owner o, MockHttpServletRequestBuilder b) {
		return b.cookie(new Cookie("access_token", accessTokens.issue(o.userId()).value()), new Cookie("DRIFTLINE-XSRF", "t"))
			.header("X-DRIFTLINE-XSRF", "t");
	}

	private MockHttpServletRequestBuilder json(Owner o, MockHttpServletRequestBuilder b, String body) {
		return as(o, b).contentType(MediaType.APPLICATION_JSON).content(body);
	}

	private Owner withStripeChanges(String plan) {
		Owner o = owner(jdbc, plan);
		declare(jdbc, o.projectId(), "stripe", null, DECLARED);
		change(jdbc, "stripe", null, "breaking", "high", "accepted", null, LATER);
		change(jdbc, "stripe", null, "breaking", "medium", "accepted", null, LATER);
		change(jdbc, "stripe", null, "additive", "low", "accepted", null, LATER);
		matcher.matchAll();
		return o;
	}

	private String alerts(Owner o) throws Exception {
		return mvc.perform(as(o, get("/api/projects/" + o.projectId() + "/alerts")))
			.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
	}

	@Test
	void freeUsersGetGroupsWithoutEndpointDetail() throws Exception {
		Owner o = withStripeChanges("free");
		mvc.perform(as(o, get("/api/projects/" + o.projectId() + "/alerts")))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.perEndpoint").value(false))
			.andExpect(jsonPath("$.groups", hasSize(2)))
			.andExpect(jsonPath("$.groups[?(@.changeType == 'breaking')].count").value(2))
			.andExpect(jsonPath("$.groups[?(@.changeType == 'breaking')].severity").value("high"))
			.andExpect(jsonPath("$.groups[0].items", hasSize(0)));
		assertThat(alerts(o)).doesNotContain("/v1/things");
	}

	@Test
	void premiumUsersGetEachEndpointChange() throws Exception {
		Owner o = withStripeChanges("premium");
		mvc.perform(as(o, get("/api/projects/" + o.projectId() + "/alerts")))
			.andExpect(jsonPath("$.perEndpoint").value(true))
			.andExpect(jsonPath("$.groups[?(@.changeType == 'breaking')].items[*].endpoints",
					hasSize(2)))
			.andExpect(jsonPath("$.groups[?(@.changeType == 'additive')].items[0].endpoints")
				.value("GET /v1/things (response.x)"));
	}

	@Test
	void acknowledgedAlertsLeaveTheListAndSnoozeIsBounded() throws Exception {
		Owner o = withStripeChanges("free");
		List<String> ids = JsonPath.read(alerts(o), "$.groups[?(@.changeType == 'breaking')].alertIds[*]");
		String body = "{\"alertIds\": [\"" + String.join("\",\"", ids) + "\"]}";

		mvc.perform(json(o, post("/api/projects/" + o.projectId() + "/alerts/acknowledge"), body))
			.andExpect(jsonPath("$.updated").value(2));
		mvc.perform(as(o, get("/api/projects/" + o.projectId() + "/alerts")))
			.andExpect(jsonPath("$.groups", hasSize(1)));
		mvc.perform(as(o, get("/api/projects/" + o.projectId() + "/alerts?includeAcknowledged=true")))
			.andExpect(jsonPath("$.groups[?(@.changeType == 'breaking')].acknowledged").value(true));

		String snooze = "{\"alertIds\": [\"" + ids.get(0) + "\"], \"days\": 91}";
		mvc.perform(json(o, post("/api/projects/" + o.projectId() + "/alerts/snooze"), snooze))
			.andExpect(status().isBadRequest());
	}

	@Test
	void anotherUsersProjectAndAlertsAreInvisible() throws Exception {
		Owner o = withStripeChanges("free");
		Owner stranger = owner(jdbc, "free");
		List<String> ids = JsonPath.read(alerts(o), "$.groups[*].alertIds[*]");

		mvc.perform(as(stranger, get("/api/projects/" + o.projectId() + "/alerts"))).andExpect(status().isNotFound());
		// Ids from someone else's project change nothing in your own.
		mvc.perform(json(stranger, post("/api/projects/" + stranger.projectId() + "/alerts/acknowledge"),
				"{\"alertIds\": [\"" + ids.get(0) + "\"]}"))
			.andExpect(jsonPath("$.updated").value(0));
	}

	@Test
	void alertModeFollowsThePlanAndImmediateIsPremiumOnly() throws Exception {
		Owner free = owner(jdbc, "free");
		String base = "/api/projects/" + free.projectId() + "/alert-settings";
		mvc.perform(as(free, get(base)))
			.andExpect(jsonPath("$.alertMode").value(nullValue()))
			.andExpect(jsonPath("$.effectiveMode").value("digest"))
			.andExpect(jsonPath("$.allowedModes", hasSize(2)))
			.andExpect(jsonPath("$.alertEmail").value(free.email()));
		mvc.perform(json(free, put(base + "/mode"), "{\"alertMode\": \"immediate\"}")).andExpect(status().isForbidden());
		mvc.perform(json(free, put(base + "/mode"), "{\"alertMode\": \"high_immediate\"}"))
			.andExpect(jsonPath("$.effectiveMode").value("high_immediate"));

		Owner premium = owner(jdbc, "premium");
		mvc.perform(as(premium, get("/api/projects/" + premium.projectId() + "/alert-settings")))
			.andExpect(jsonPath("$.effectiveMode").value("high_immediate"))
			.andExpect(jsonPath("$.allowedModes", hasSize(3)));
	}

	@Test
	void slackUrlIsCheckedAndNeverReturnedInFull() throws Exception {
		Owner o = owner(jdbc, "free");
		String base = "/api/projects/" + o.projectId() + "/alert-settings/slack";
		mvc.perform(json(o, put(base), "{\"webhookUrl\": \"https://evil.example.test/hook\"}"))
			.andExpect(status().isBadRequest());
		String saved = mvc.perform(json(o, put(base), "{\"webhookUrl\": \"https://hooks.slack.com/services/T/B/secretABCD\"}"))
			.andExpect(jsonPath("$.slackConfigured").value(true))
			.andExpect(jsonPath("$.slackHint").value("…ABCD"))
			.andReturn().getResponse().getContentAsString();
		assertThat(saved).doesNotContain("secret");
		mvc.perform(json(o, put(base), "{\"webhookUrl\": null}")).andExpect(jsonPath("$.slackConfigured").value(false));
	}

	@Test
	void vendorsCanBeMutedAndUnmuted() throws Exception {
		Owner o = withStripeChanges("free");
		UUID stripe = vendor(jdbc, "stripe");
		String path = "/api/projects/" + o.projectId() + "/mutes/" + stripe;
		mvc.perform(as(o, put(path))).andExpect(jsonPath("$.mutedVendorIds[0]").value(stripe.toString()));
		mvc.perform(as(o, get("/api/projects/" + o.projectId() + "/alerts")))
			.andExpect(jsonPath("$.groups[0].muted").value(true));
		mvc.perform(as(o, delete(path))).andExpect(jsonPath("$.mutedVendorIds", hasSize(0)));
	}

	// ---- home (all projects) ----

	@Test
	void homeCollectsAlertsAcrossProjectsAndHidesMutedOnes() throws Exception {
		Owner o = withStripeChanges("free");
		// A second project of the same user, watching GitHub.
		UUID second = jdbc.queryForObject("insert into projects (user_id, name) values (?, 'second') returning id",
				UUID.class, o.userId());
		declare(jdbc, second, "github", null, DECLARED);
		change(jdbc, "github", null, "deprecation", "medium", "accepted", java.time.LocalDate.now().plusDays(10), LATER);
		matcher.matchAll();

		mvc.perform(as(o, get("/api/home"))).andExpect(status().isOk())
			.andExpect(jsonPath("$.plan").value("free"))
			.andExpect(jsonPath("$.projects", hasSize(2)))
			.andExpect(jsonPath("$.feed[?(@.projectName == 'second')]", hasSize(1)))
			.andExpect(jsonPath("$.feed[?(@.projectName == 'shop')]").isNotEmpty())
			.andExpect(jsonPath("$.due", hasSize(1)))
			.andExpect(jsonPath("$.due[0].group.vendorName").value("GitHub"))
			// Free users get groups, not per-endpoint items.
			.andExpect(jsonPath("$.feed[0].group.items", hasSize(0)));

		jdbc.update("insert into vendor_mutes (project_id, vendor_id) values (?, ?)", second, vendor(jdbc, "github"));
		mvc.perform(as(o, get("/api/home"))).andExpect(status().isOk())
			.andExpect(jsonPath("$.feed[?(@.projectName == 'second')]", hasSize(0)))
			.andExpect(jsonPath("$.due", hasSize(0)));
	}

	@Test
	void homeShowsNothingFromOtherUsersAndNeedsASignIn() throws Exception {
		Owner mine = owner(jdbc, "free");
		withStripeChanges("free");
		mvc.perform(as(mine, get("/api/home"))).andExpect(status().isOk())
			.andExpect(jsonPath("$.openAlerts").value(0))
			.andExpect(jsonPath("$.feed", hasSize(0)));
		mvc.perform(get("/api/home")).andExpect(status().isUnauthorized());
	}
}

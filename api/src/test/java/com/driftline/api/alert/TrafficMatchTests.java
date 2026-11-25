package com.driftline.api.alert;

import static com.driftline.api.alert.AlertFixtures.change;
import static com.driftline.api.alert.AlertFixtures.declare;
import static com.driftline.api.alert.AlertFixtures.owner;
import static org.assertj.core.api.Assertions.assertThat;

import com.driftline.api.TestcontainersConfiguration;
import com.driftline.api.alert.AlertFixtures.Owner;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/** Stage 6 (decisions/0034): alerts for endpoints the project's app was seen calling, and live call counts. */
@SpringBootTest
@Import({ TestcontainersConfiguration.class, AlertFixtures.Senders.class })
class TrafficMatchTests {

	@Autowired JdbcTemplate jdbc;
	@Autowired ImpactMatcher matcher;
	@Autowired AlertService alerts;

	static final Instant SEEN_SINCE = Instant.now().minus(2, ChronoUnit.HOURS);
	static final Instant LATER = Instant.now().minus(1, ChronoUnit.MINUTES);

	private void seen(Owner o, String vendor, String method, String path, Instant lastSeen) {
		jdbc.update("""
				insert into runtime_endpoints (project_id, vendor, method, path, first_seen, last_seen)
				values (?, ?, ?, ?, ?, ?)""", o.projectId(), vendor, method, path, Timestamp.from(SEEN_SINCE),
				Timestamp.from(lastSeen));
	}

	private void calls(Owner o, String vendor, String method, String path, String statusClass, long n) {
		jdbc.update("""
				insert into runtime_hourly (project_id, vendor, method, path, status_class, bucket, calls)
				values (?, ?, ?, ?, ?, date_trunc('hour', now()), ?)""", o.projectId(), vendor, method, path,
				statusClass, n);
	}

	private UUID changeAt(String vendor, String path) {
		UUID id = change(jdbc, vendor, null, "breaking", "high", "accepted", null, LATER);
		jdbc.update("update api_change_endpoints set path = ? where api_change_id = ?", path, id);
		return id;
	}

	private List<String> labels(Owner o) {
		return jdbc.queryForList("select confidence_label from alerts where project_id = ?", String.class,
				o.projectId());
	}

	@Test
	void anEndpointSeenInTrafficAlertsWithoutADeclarationAndGetsTheTrafficLabel() {
		Owner o = owner(jdbc, "free");
		seen(o, "stripe", "GET", "/v1/things", Instant.now());
		changeAt("stripe", "/v1/things");
		matcher.matchAll();
		assertThat(labels(o)).containsExactly("traffic");
	}

	@Test
	void trafficBeatsDeclaredAndParametersAndAMissingVersionSegmentStillMatch() {
		Owner o = owner(jdbc, "free");
		declare(jdbc, o.projectId(), "openai", null, SEEN_SINCE.minusSeconds(60));
		seen(o, "openai", "GET", "/v1/things/:id", Instant.now());
		changeAt("openai", "/things/{thing_id}"); // the spec leaves out /v1
		matcher.matchAll();
		assertThat(labels(o)).containsExactly("traffic");
	}

	@Test
	void otherMethodsOtherPathsAndStaleTrafficDoNotMatch() {
		Owner o = owner(jdbc, "free");
		seen(o, "stripe", "POST", "/v1/things", Instant.now()); // the change is GET
		seen(o, "stripe", "GET", "/v1/other", Instant.now());
		seen(o, "github", "GET", "/v1/things", Instant.now().minus(40, ChronoUnit.DAYS));
		changeAt("stripe", "/v1/things");
		changeAt("github", "/v1/things");
		matcher.matchAll();
		assertThat(labels(o)).isEmpty();
	}

	@Test
	void theAlertListCountsTheCallsToWhatChangedFromTheLastThirtyDays() {
		Owner o = owner(jdbc, "premium");
		seen(o, "stripe", "GET", "/v1/things", Instant.now());
		calls(o, "stripe", "GET", "/v1/things", "2xx", 5);
		calls(o, "stripe", "GET", "/v1/things", "5xx", 7);
		calls(o, "stripe", "GET", "/v1/elsewhere", "2xx", 100);
		changeAt("stripe", "/v1/things");
		matcher.matchAll();

		AlertService.AlertList list = alerts.list(o.userId(), o.projectId(), false);
		assertThat(list.groups()).singleElement().satisfies(g -> {
			assertThat(g.inTraffic()).isEqualTo(1);
			assertThat(g.trafficCalls()).isEqualTo(12);
			assertThat(g.items()).singleElement().satisfies(i -> assertThat(i.trafficCalls()).isEqualTo(12));
		});
	}
}

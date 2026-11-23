package com.driftline.api.alert;

import static com.driftline.api.alert.AlertFixtures.change;
import static com.driftline.api.alert.AlertFixtures.declare;
import static com.driftline.api.alert.AlertFixtures.owner;
import static com.driftline.api.alert.AlertFixtures.vendor;
import static org.assertj.core.api.Assertions.assertThat;

import com.driftline.api.TestcontainersConfiguration;
import com.driftline.api.alert.AlertFixtures.Owner;
import com.driftline.api.alert.AlertFixtures.RecordingEmail;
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

/** Stage 4 step 5 (decisions/0030): alerts for what a project's code actually uses, with file and line. */
@SpringBootTest
@Import({ TestcontainersConfiguration.class, AlertFixtures.Senders.class })
class CodeMatchTests {

	@Autowired JdbcTemplate jdbc;
	@Autowired ImpactMatcher matcher;
	@Autowired AlertNotifier notifier;
	@Autowired RecordingEmail email;

	static final Instant CONNECTED = Instant.now().minus(2, ChronoUnit.HOURS);
	static final Instant LATER = Instant.now().minus(1, ChronoUnit.MINUTES);

	/** A connected repository with one succeeded scan holding the given usage. */
	private UUID scanned(Owner o, String repoName, Instant connectedAt, Usage... usage) {
		UUID repo = jdbc.queryForObject("""
				insert into repositories (project_id, owner, name, created_at) values (?, 'octo', ?, ?) returning id""",
				UUID.class, o.projectId(), repoName, Timestamp.from(connectedAt));
		addScan(repo, Instant.now().minus(30, ChronoUnit.MINUTES), usage);
		return repo;
	}

	private void addScan(UUID repo, Instant finishedAt, Usage... usage) {
		UUID scan = jdbc.queryForObject("""
				insert into scans (repository_id, commit_sha, status, attempts, finished_at)
				values (?, ?, 'succeeded', 1, ?) returning id""", UUID.class, repo,
				String.format("%040x", Math.abs(UUID.randomUUID().getMostSignificantBits())), Timestamp.from(finishedAt));
		for (Usage u : usage) {
			jdbc.update("""
					insert into found_usage (scan_id, vendor_id, http_method, path, file, line, col, kind, symbol, model)
					values (?, ?, ?, ?, ?, ?, 1, ?, 'x', ?)""", scan, vendor(jdbc, u.vendor()), u.method(), u.path(),
					u.file(), u.line(), u.kind(), u.model());
		}
	}

	record Usage(String vendor, String kind, String method, String path, String model, String file, int line) {

		static Usage call(String vendor, String method, String path, String file, int line) {
			return new Usage(vendor, method == null ? "url" : "sdk", method, path, null, file, line);
		}

		static Usage model(String vendor, String model, String file, int line) {
			return new Usage(vendor, "model", null, null, model, file, line);
		}
	}

	private List<String> alerts(Owner o) {
		return jdbc.query("""
				select a.confidence_label, c.summary,
				       (select string_agg(l.file || ':' || l.line, ',' order by l.file, l.line)
				        from alert_locations l where l.alert_id = a.id)
				from alerts a join api_changes c on c.id = a.api_change_id
				where a.project_id = ? order by c.summary, a.confidence_label""",
				(rs, i) -> rs.getString(1) + " " + rs.getString(3), o.projectId());
	}

	/** The fixture's changes touch GET /v1/things. */
	private UUID thingsChange(String vendor) {
		return change(jdbc, vendor, null, "breaking", "high", "accepted", null, LATER);
	}

	@Test
	void aChangeToAnEndpointTheCodeCallsAlertsWithFileAndLine() {
		Owner o = owner(jdbc, "free");
		scanned(o, "shop", CONNECTED, Usage.call("stripe", "GET", "/v1/things", "src/billing.ts", 12),
				Usage.call("stripe", null, "/v1/things", "src/http.ts", 3));
		thingsChange("stripe");
		matcher.matchAll();
		assertThat(alerts(o)).containsExactly("code src/billing.ts:12,src/http.ts:3");
	}

	@Test
	void anotherMethodOnTheSamePathIsNotAHit() {
		Owner o = owner(jdbc, "free");
		scanned(o, "shop", CONNECTED, Usage.call("stripe", "POST", "/v1/things", "src/billing.ts", 12));
		thingsChange("stripe");
		matcher.matchAll();
		assertThat(alerts(o)).isEmpty();
	}

	@Test
	void pathParametersAreComparedByPosition() {
		Owner o = owner(jdbc, "free");
		scanned(o, "shop", CONNECTED, Usage.call("openai", "GET", "/v1/things/{thing_id}", "a.ts", 1));
		UUID changeId = thingsChange("openai");
		jdbc.update("update api_change_endpoints set path = '/v1/things/{id}' where api_change_id = ?", changeId);
		matcher.matchAll();
		assertThat(alerts(o)).containsExactly("code a.ts:1");
	}

	@Test
	void aShutdownOfAModelTheCodeUsesAlerts() {
		Owner o = owner(jdbc, "free");
		scanned(o, "pulsedesk", CONNECTED, Usage.model("gemini", "gemini-2.0-flash", "supabase/functions/ai/index.ts", 1));
		UUID used = change(jdbc, "gemini", null, "deprecation", "high", "accepted", null, LATER);
		UUID other = change(jdbc, "gemini", null, "deprecation", "high", "accepted", null, LATER);
		for (UUID id : List.of(used, other)) {
			jdbc.update("delete from api_change_endpoints where api_change_id = ?", id);
		}
		jdbc.update("update api_changes set models = '{gemini-2.0-flash}' where id = ?", used);
		jdbc.update("update api_changes set models = '{gemini-1.5-pro}' where id = ?", other);
		matcher.matchAll();
		assertThat(alerts(o)).containsExactly("code supabase/functions/ai/index.ts:1");
	}

	@Test
	void onlyChangesAfterTheRepositoryWasConnectedAndOnlyTheNewestScanCount() {
		Owner late = owner(jdbc, "free");
		scanned(late, "shop", Instant.now(), Usage.call("stripe", "GET", "/v1/things", "a.ts", 1));
		Owner removed = owner(jdbc, "free");
		UUID repo = scanned(removed, "shop", CONNECTED, Usage.call("stripe", "GET", "/v1/things", "a.ts", 1));
		addScan(repo, Instant.now().minus(1, ChronoUnit.MINUTES)); // the newer scan no longer finds it
		thingsChange("stripe");
		matcher.matchAll();
		assertThat(alerts(late)).isEmpty();
		assertThat(alerts(removed)).isEmpty();
	}

	@Test
	void aDeclaredVendorStillAlertsAndAHitInCodeTakesTheMoreSpecificLabel() {
		Owner o = owner(jdbc, "free");
		declare(jdbc, o.projectId(), "github", null, CONNECTED);
		scanned(o, "shop", CONNECTED, Usage.call("github", "GET", "/v1/things", "a.ts", 7));
		thingsChange("github"); // touches GET /v1/things
		UUID elsewhere = thingsChange("github");
		jdbc.update("update api_change_endpoints set path = '/v1/other' where api_change_id = ?", elsewhere);
		matcher.matchAll();
		assertThat(alerts(o)).containsExactlyInAnyOrder("code a.ts:7", "declared null");
	}

	@Test
	void messagesSayWhereTheCodeUsesIt() {
		Owner premium = owner(jdbc, "premium");
		jdbc.update("update projects set alert_mode = 'immediate' where id = ?", premium.projectId());
		scanned(premium, "shop", CONNECTED, Usage.call("stripe", "GET", "/v1/things", "src/billing.ts", 12));
		Owner free = owner(jdbc, "free");
		scanned(free, "shop", CONNECTED, Usage.call("stripe", "GET", "/v1/things", "src/billing.ts", 12));
		thingsChange("stripe");
		matcher.matchAll();

		notifier.sendImmediate();
		assertThat(email.to(premium.email())).singleElement()
			.satisfies(sent -> assertThat(sent.text()).contains("Used in your code: shop/src/billing.ts:12"));
		notifier.sendDigest();
		assertThat(email.to(free.email())).singleElement()
			.satisfies(sent -> assertThat(sent.text()).contains("Found in your code: 1 change").doesNotContain("billing.ts"));
	}
}

package com.driftline.api.alert;

import static com.driftline.api.alert.AlertFixtures.alertCount;
import static com.driftline.api.alert.AlertFixtures.change;
import static com.driftline.api.alert.AlertFixtures.declare;
import static com.driftline.api.alert.AlertFixtures.owner;
import static com.driftline.api.alert.AlertFixtures.vendor;
import static org.assertj.core.api.Assertions.assertThat;

import com.driftline.api.TestcontainersConfiguration;
import com.driftline.api.alert.AlertFixtures.Owner;
import com.driftline.api.alert.AlertFixtures.RecordingEmail;
import com.driftline.api.alert.AlertFixtures.RecordingSlack;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest
@Import({ TestcontainersConfiguration.class, AlertFixtures.Senders.class })
class AlertTests {

	@Autowired JdbcTemplate jdbc;
	@Autowired ImpactMatcher matcher;
	@Autowired AlertNotifier notifier;
	@Autowired RecordingEmail email;
	@Autowired RecordingSlack slack;

	static final Instant DECLARED = Instant.now().minus(1, ChronoUnit.HOURS);
	static final Instant LATER = Instant.now().minus(1, ChronoUnit.MINUTES);
	static final LocalDate TODAY = LocalDate.now();

	@AfterEach
	void reset() {
		email.failWith = null;
	}

	private UUID accepted(String vendor, String version, String type, String severity) {
		return change(jdbc, vendor, version, type, severity, "accepted", null, LATER);
	}

	// ---- matcher ------------------------------------------------------------------------------------------------

	@Test
	void matchesSameVendorWhenEitherVersionIsUnknownOrBothAreEqual() {
		Owner known = owner(jdbc, "free");
		declare(jdbc, known.projectId(), "github", "2026-03-10", DECLARED);
		Owner unknown = owner(jdbc, "free");
		declare(jdbc, unknown.projectId(), "github", null, DECLARED);

		accepted("github", "2026-03-10", "breaking", "high"); // both projects
		accepted("github", "2022-11-28", "breaking", "high"); // only the unknown-version project
		accepted("github", null, "additive", "low"); // both
		accepted("stripe", null, "breaking", "high"); // neither
		matcher.matchAll();

		assertThat(alertCount(jdbc, known.projectId())).isEqualTo(2);
		assertThat(alertCount(jdbc, unknown.projectId())).isEqualTo(3);
	}

	@Test
	void onlyAcceptedChangesKnownAfterTheDeclarationMatchAndEachOnlyOnce() {
		Owner o = owner(jdbc, "free");
		declare(jdbc, o.projectId(), "openai", null, DECLARED);

		change(jdbc, "openai", null, "breaking", "high", "accepted", null, DECLARED.minusSeconds(60)); // too old
		change(jdbc, "openai", null, "breaking", "high", "rejected", null, LATER);
		UUID held = change(jdbc, "openai", null, "breaking", "high", "pending_review", null,
				DECLARED.minusSeconds(60));
		accepted("openai", null, "additive", "low");
		matcher.matchAll();
		matcher.matchAll();
		assertThat(alertCount(jdbc, o.projectId())).isEqualTo(1);

		// Held before the project declared the vendor, accepted by the reviewer after: it alerts now.
		jdbc.update("update api_changes set status = 'accepted', reviewed_at = now() where id = ?", held);
		matcher.matchAll();
		assertThat(alertCount(jdbc, o.projectId())).isEqualTo(2);
	}

	// ---- delivery modes -----------------------------------------------------------------------------------------

	@Test
	void freeUsersGetADailyDigestCountedByType() {
		Owner o = owner(jdbc, "free");
		declare(jdbc, o.projectId(), "stripe", null, DECLARED);
		accepted("stripe", null, "breaking", "high");
		accepted("stripe", null, "additive", "low");
		accepted("stripe", null, "additive", "low");
		matcher.matchAll();

		notifier.sendImmediate();
		assertThat(email.to(o.email())).isEmpty();

		notifier.sendDigest();
		notifier.sendDigest();
		assertThat(email.to(o.email())).singleElement().satisfies(sent -> {
			assertThat(sent.subject()).isEqualTo("Driftline daily digest for shop: 3 API changes");
			assertThat(sent.text()).contains("Stripe\n  Breaking: 1\n  Additive: 2\n")
				.contains("/projects/" + o.projectId())
				.doesNotContain("/v1/things");
		});
	}

	@Test
	void premiumUsersGetHighSeverityAtOnceAndTheRestInTheDigest() {
		Owner o = owner(jdbc, "premium");
		declare(jdbc, o.projectId(), "stripe", null, DECLARED);
		accepted("stripe", null, "breaking", "high");
		accepted("stripe", null, "additive", "low");
		matcher.matchAll();

		notifier.sendImmediate();
		notifier.sendImmediate();
		assertThat(email.to(o.email())).singleElement().satisfies(sent -> {
			assertThat(sent.subject()).isEqualTo("Driftline: 1 API change for shop");
			assertThat(sent.text()).contains("[high, Breaking] GET /v1/things: response field `x` breaking")
				.contains("Source: https://example.test/spec.json#/x");
		});

		notifier.sendDigest();
		assertThat(email.to(o.email())).hasSize(2);
		assertThat(email.to(o.email()).get(1).text()).contains("[low, Additive]").doesNotContain("breaking");
	}

	@Test
	void immediateModeIsPremiumOnlySoAFreeUserFallsBackToHighImmediate() {
		Owner o = owner(jdbc, "free");
		jdbc.update("update projects set alert_mode = 'immediate' where id = ?", o.projectId());
		declare(jdbc, o.projectId(), "stripe", null, DECLARED);
		accepted("stripe", null, "breaking", "high");
		accepted("stripe", null, "additive", "low");
		matcher.matchAll();

		notifier.sendImmediate();
		assertThat(email.to(o.email())).singleElement()
			.satisfies(sent -> assertThat(sent.text()).contains("Breaking: 1").doesNotContain("Additive"));
	}

	@Test
	void mutedSnoozedAndAcknowledgedAlertsSendNothing() {
		Owner o = owner(jdbc, "premium");
		jdbc.update("update projects set alert_mode = 'immediate' where id = ?", o.projectId());
		declare(jdbc, o.projectId(), "stripe", null, DECLARED);
		declare(jdbc, o.projectId(), "github", null, DECLARED);
		declare(jdbc, o.projectId(), "openai", null, DECLARED);
		jdbc.update("insert into vendor_mutes (project_id, vendor_id) values (?, ?)", o.projectId(),
				vendor(jdbc, "stripe"));
		accepted("stripe", null, "breaking", "high");
		UUID snoozed = accepted("github", null, "breaking", "high");
		UUID acked = accepted("openai", null, "breaking", "high");
		matcher.matchAll();
		jdbc.update("update alerts set snoozed_until = now() + interval '1 day' where api_change_id = ?", snoozed);
		jdbc.update("update alerts set acknowledged_at = now() where api_change_id = ?", acked);

		notifier.sendImmediate();
		notifier.sendDigest();
		assertThat(email.to(o.email())).isEmpty();
		assertThat(alertCount(jdbc, o.projectId())).as("muted alerts still exist for the dashboard").isEqualTo(3);

		jdbc.update("update alerts set snoozed_until = now() - interval '1 minute' where api_change_id = ?", snoozed);
		notifier.sendImmediate();
		assertThat(email.to(o.email())).singleElement()
			.satisfies(sent -> assertThat(sent.text()).contains("GitHub").doesNotContain("Stripe"));
	}

	@Test
	void aFailedSendIsRetriedUntilTheAttemptLimit() {
		Owner o = owner(jdbc, "free");
		declare(jdbc, o.projectId(), "stripe", null, DECLARED);
		UUID changeId = accepted("stripe", null, "breaking", "high");
		matcher.matchAll();

		email.failWith = new IllegalStateException("Resend said no");
		notifier.sendDigest();
		String sql = """
				select status || ':' || attempts || ':' || coalesce(last_error, '') from alert_deliveries d
				join alerts a on a.id = d.alert_id where a.api_change_id = ? and a.project_id = ?""";
		assertThat(jdbc.queryForObject(sql, String.class, changeId, o.projectId()))
			.isEqualTo("failed:1:IllegalStateException: Resend said no");

		email.failWith = null;
		notifier.sendDigest();
		assertThat(email.to(o.email())).hasSize(1);
		assertThat(jdbc.queryForObject(sql, String.class, changeId, o.projectId())).isEqualTo("sent:2:");

		// A different alert that keeps failing stops after max-attempts (5).
		accepted("stripe", null, "additive", "low");
		matcher.matchAll();
		email.failWith = new IllegalStateException("down");
		for (int i = 0; i < 7; i++) {
			notifier.sendDigest();
		}
		Integer attempts = jdbc.queryForObject("""
				select max(attempts) from alert_deliveries d join alerts a on a.id = d.alert_id
				where a.project_id = ? and d.status = 'failed'""", Integer.class, o.projectId());
		assertThat(attempts).isEqualTo(5);
	}

	@Test
	void oneReminderSevenDaysBeforeTheVendorDateUnlessAcknowledged() {
		Owner o = owner(jdbc, "free");
		declare(jdbc, o.projectId(), "github", null, DECLARED);
		change(jdbc, "github", null, "deprecation", "high", "accepted", TODAY.plusDays(3), LATER);
		change(jdbc, "github", null, "deprecation", "medium", "accepted", TODAY.plusDays(30), LATER);
		UUID acked = change(jdbc, "github", null, "deprecation", "high", "accepted", TODAY.plusDays(2), LATER);
		matcher.matchAll();
		jdbc.update("update alerts set acknowledged_at = now() where api_change_id = ?", acked);

		notifier.sendReminders();
		notifier.sendReminders();
		assertThat(email.to(o.email())).singleElement().satisfies(sent -> {
			assertThat(sent.subject()).isEqualTo("Driftline: deadlines this week for shop");
			assertThat(sent.text()).contains("(" + TODAY.plusDays(3) + ", in 3 days)")
				.doesNotContain(TODAY.plusDays(30).toString());
		});
	}

	@Test
	void slackGetsTheSameMessagesWithVendorTextEscaped() {
		Owner o = owner(jdbc, "free");
		String hook = "https://hooks.slack.com/services/T000/B000/" + UUID.randomUUID();
		jdbc.update("update projects set slack_webhook_url = ?, name = '<!channel> & co' where id = ?", hook,
				o.projectId());
		declare(jdbc, o.projectId(), "github", null, DECLARED);
		accepted("github", null, "breaking", "high");
		matcher.matchAll();

		notifier.sendDigest();
		assertThat(slack.to(hook)).singleElement()
			.satisfies(sent -> assertThat(sent.text()).contains("&lt;!channel&gt; &amp; co").doesNotContain("<!channel>"));
		assertThat(email.to(o.email())).hasSize(1);
	}

	@Test
	void modesFollowThePlanUnlessChosen() {
		assertThat(AlertMode.effective(null, false)).isEqualTo(AlertMode.DIGEST);
		assertThat(AlertMode.effective(null, true)).isEqualTo(AlertMode.HIGH_IMMEDIATE);
		assertThat(AlertMode.effective("digest", true)).isEqualTo(AlertMode.DIGEST);
		assertThat(AlertMode.effective("immediate", false)).isEqualTo(AlertMode.HIGH_IMMEDIATE);
		assertThat(AlertMode.HIGH_IMMEDIATE.sendsImmediately("medium", TODAY.plusDays(7), TODAY)).isTrue();
		assertThat(AlertMode.HIGH_IMMEDIATE.sendsImmediately("medium", TODAY.plusDays(8), TODAY)).isFalse();
	}
}

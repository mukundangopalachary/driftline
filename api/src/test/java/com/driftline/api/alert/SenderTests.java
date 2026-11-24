package com.driftline.api.alert;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.driftline.api.auth.GithubUserService;
import com.driftline.api.config.AppProperties;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

/** The HTTP shapes Driftline sends to Resend, Slack and GitHub, without the network. */
class SenderTests {

	private static AppProperties props(String apiKey, String sender) {
		return new AppProperties("http://localhost:5173",
				new AppProperties.Jwt("k", "k", "driftline", Duration.ofDays(1)), Duration.ofDays(30),
				new AppProperties.Cookie(true), new AppProperties.RateLimit(300, 30), new AppProperties.Limits(3),
				new AppProperties.Github("https://api.github.com", "https://github.com",
						new AppProperties.App(null, null, null, null)),
				new AppProperties.Alerts(false, 5, 50,
						new AppProperties.Resend("https://api.resend.test", apiKey, sender, "Driftline")),
				new AppProperties.Ops(null));
	}

	@Test
	void resendGetsABearerKeyAndAPlainTextBody() {
		RestClient.Builder builder = RestClient.builder();
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		server.expect(requestTo("https://api.resend.test/emails"))
			.andExpect(method(HttpMethod.POST))
			.andExpect(header("Authorization", "Bearer re_secret"))
			.andExpect(content().json("""
					{"from": "Driftline <onboarding@resend.dev>", "to": ["dev@example.test"],
					 "subject": "Hi", "text": "Body"}""", true))
			.andRespond(withSuccess("{\"id\":\"49a3999c\"}", MediaType.APPLICATION_JSON));

		var sender = new ResendEmailSender(props("re_secret", "onboarding@resend.dev"), builder);
		assertThat(sender.enabled()).isTrue();
		sender.send("dev@example.test", "Hi", "Body");
		server.verify();
	}

	@Test
	void resendIsOffWithoutAKeyAndErrorsAreThrownForRetry() {
		assertThat(new ResendEmailSender(props("", "onboarding@resend.dev"), RestClient.builder()).enabled()).isFalse();

		RestClient.Builder builder = RestClient.builder();
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		// What Resend answers when the free sandbox sender writes to someone other than the account owner.
		server.expect(requestTo("https://api.resend.test/emails")).andRespond(withStatus(HttpStatus.FORBIDDEN));
		var sender = new ResendEmailSender(props("re_bad", "onboarding@resend.dev"), builder);
		assertThatThrownBy(() -> sender.send("someone@example.test", "Hi", "Body"))
			.isInstanceOf(HttpClientErrorException.class);
	}

	@Test
	void slackOnlyPostsToSlackWebhooks() {
		RestClient.Builder builder = RestClient.builder();
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		server.expect(requestTo("https://hooks.slack.com/services/T/B/x"))
			.andExpect(content().json("{\"text\": \"hello\"}", true))
			.andRespond(withSuccess());
		var sender = new SlackWebhookSender(builder);
		sender.send("https://hooks.slack.com/services/T/B/x", "hello");
		server.verify();
		assertThatThrownBy(() -> sender.send("https://evil.example.test/x", "hi"))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void githubPrimaryVerifiedEmailIsPicked() {
		RestClient.Builder builder = RestClient.builder();
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		server.expect(requestTo("https://api.github.test/user/emails"))
			.andExpect(header("Authorization", "Bearer gho_token"))
			.andRespond(withSuccess("""
					[{"email": "old@example.test", "primary": false, "verified": true, "visibility": null},
					 {"email": "main@example.test", "primary": true, "verified": true, "visibility": "private"}]""",
					MediaType.APPLICATION_JSON));
		var service = new GithubUserService(builder, "https://api.github.test");
		assertThat(service.primaryVerifiedEmail("gho_token")).isEqualTo("main@example.test");
		server.verify();
	}

	@Test
	void anUnverifiedPrimaryOrAFailedCallGivesNoEmail() {
		RestClient.Builder builder = RestClient.builder();
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		server.expect(requestTo("https://api.github.test/user/emails")).andRespond(withSuccess(
				"[{\"email\": \"x@example.test\", \"primary\": true, \"verified\": false}]", MediaType.APPLICATION_JSON));
		server.expect(requestTo("https://api.github.test/user/emails")).andRespond(withStatus(HttpStatus.FORBIDDEN));
		var service = new GithubUserService(builder, "https://api.github.test");
		assertThat(service.primaryVerifiedEmail("t")).isNull();
		assertThat(service.primaryVerifiedEmail("t")).isNull();
	}
}

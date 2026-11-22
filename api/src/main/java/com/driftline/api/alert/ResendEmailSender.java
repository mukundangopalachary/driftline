package com.driftline.api.alert;

import com.driftline.api.config.AppProperties;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * Resend (decisions/0025): {@code POST /emails} with a bearer API key, checked against resend.com/docs on
 * 2026-11-22. Plain text only, so nothing from a vendor changelog can inject HTML.
 *
 * Without a verified domain the sender must be {@code onboarding@resend.dev}, and Resend only delivers to the
 * address of the Resend account. A verified domain lifts that, with no code change (set ALERT_SENDER_EMAIL).
 */
@Component
public class ResendEmailSender implements EmailSender {

	private final AppProperties.Resend resend;
	private final RestClient client;

	public ResendEmailSender(AppProperties props, RestClient.Builder builder) {
		this.resend = props.alerts().resend();
		this.client = builder.baseUrl(resend.apiUrl()).build();
	}

	@Override
	public boolean enabled() {
		return resend.configured();
	}

	@Override
	public void send(String to, String subject, String text) {
		if (!enabled()) {
			throw new IllegalStateException("Resend is not configured (RESEND_API_KEY)");
		}
		client.post()
			.uri("/emails")
			.header(HttpHeaders.AUTHORIZATION, "Bearer " + resend.apiKey())
			.contentType(MediaType.APPLICATION_JSON)
			.body(Map.of(
				"from", resend.senderName() + " <" + resend.senderEmail() + ">",
				"to", List.of(to),
				"subject", subject,
				"text", text))
			.retrieve()
			.toBodilessEntity();
	}
}

package com.driftline.api.alert;

import com.driftline.api.config.AppProperties;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * Brevo transactional email (decisions/0025): {@code POST /v3/smtp/email} with the {@code api-key} header, checked
 * against developers.brevo.com on 2026-11-22. Plain text only, so nothing from a vendor changelog can inject HTML.
 */
@Component
public class BrevoEmailSender implements EmailSender {

	private final AppProperties.Brevo brevo;
	private final RestClient client;

	public BrevoEmailSender(AppProperties props, RestClient.Builder builder) {
		this.brevo = props.alerts().brevo();
		this.client = builder.baseUrl(brevo.apiUrl()).build();
	}

	@Override
	public boolean enabled() {
		return brevo.configured();
	}

	@Override
	public void send(String to, String subject, String text) {
		if (!enabled()) {
			throw new IllegalStateException("Brevo is not configured (BREVO_API_KEY, ALERT_SENDER_EMAIL)");
		}
		client.post()
			.uri("/v3/smtp/email")
			.header("api-key", brevo.apiKey())
			.contentType(MediaType.APPLICATION_JSON)
			.accept(MediaType.APPLICATION_JSON)
			.body(Map.of(
				"sender", Map.of("email", brevo.senderEmail(), "name", brevo.senderName()),
				"to", List.of(Map.of("email", to)),
				"subject", subject,
				"textContent", text))
			.retrieve()
			.toBodilessEntity();
	}
}

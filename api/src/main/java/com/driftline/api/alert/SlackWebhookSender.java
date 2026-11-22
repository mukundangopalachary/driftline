package com.driftline.api.alert;

import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** Slack incoming webhook: a JSON body with a {@code text} field (decisions/0025). */
@Component
public class SlackWebhookSender implements SlackSender {

	private final RestClient client;

	public SlackWebhookSender(RestClient.Builder builder) {
		this.client = builder.build();
	}

	@Override
	public void send(String webhookUrl, String text) {
		if (webhookUrl == null || !webhookUrl.startsWith("https://hooks.slack.com/")) {
			throw new IllegalArgumentException("not a Slack incoming webhook URL");
		}
		client.post()
			.uri(webhookUrl)
			.contentType(MediaType.APPLICATION_JSON)
			.body(Map.of("text", text))
			.retrieve()
			.toBodilessEntity();
	}
}

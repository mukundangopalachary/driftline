package com.driftline.api.alert;

/** Posts one message to a Slack incoming webhook. Throws on failure, so the delivery is retried. */
public interface SlackSender {

	void send(String webhookUrl, String text);
}

package com.driftline.api.alert;

/** Sends one plain-text email. Throws on failure, so the delivery is recorded as failed and retried. */
public interface EmailSender {

	boolean enabled();

	void send(String to, String subject, String text);
}

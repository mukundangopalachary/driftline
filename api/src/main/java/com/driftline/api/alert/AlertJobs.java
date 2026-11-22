package com.driftline.api.alert;

import com.driftline.api.config.AppProperties;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * The timers (decisions/0024): match and send immediate alerts every poll interval, digest and reminders once a
 * day. Off in tests ({@code driftline.alerts.jobs-enabled}), which call the services directly. Assumes one API
 * instance: with more, a lock is needed so the jobs do not run twice.
 */
@Configuration
@EnableScheduling
public class AlertJobs {

	private static final Logger log = LoggerFactory.getLogger(AlertJobs.class);

	private final ImpactMatcher matcher;
	private final AlertNotifier notifier;
	private final boolean enabled;

	public AlertJobs(ImpactMatcher matcher, AlertNotifier notifier, AppProperties props) {
		this.matcher = matcher;
		this.notifier = notifier;
		this.enabled = props.alerts().jobsEnabled();
	}

	@Bean
	static Clock clock() {
		return Clock.systemUTC();
	}

	@Scheduled(fixedDelayString = "${driftline.alerts.poll-interval}", initialDelayString = "PT30S")
	public void matchAndSendImmediate() {
		if (!enabled) {
			return;
		}
		try {
			matcher.matchAll();
			int sent = notifier.sendImmediate();
			if (sent > 0) {
				log.info("sent {} immediate alert messages", sent);
			}
		}
		catch (RuntimeException ex) {
			log.error("alert job failed, retrying next interval", ex);
		}
	}

	@Scheduled(cron = "${driftline.alerts.digest-cron}", zone = "UTC")
	public void digestAndReminders() {
		if (!enabled) {
			return;
		}
		try {
			matcher.matchAll();
			log.info("sent {} digest and {} reminder messages", notifier.sendDigest(), notifier.sendReminders());
		}
		catch (RuntimeException ex) {
			log.error("digest job failed, retrying tomorrow or on restart", ex);
		}
	}
}

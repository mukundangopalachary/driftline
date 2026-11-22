package com.driftline.scan.worker;

import java.util.UUID;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

/** Queues a scan of a commit: a scans row (once per commit, decisions/0026) and a message to scan.jobs. */
@Component
public class ScanJobs {

	private final ScanStore store;
	private final RabbitTemplate rabbit;

	public ScanJobs(ScanStore store, RabbitTemplate rabbit) {
		this.store = store;
		this.rabbit = rabbit;
	}

	public ScanStore.Queued enqueue(UUID repositoryId, String commitSha) {
		ScanStore.Queued queued = store.queue(repositoryId, commitSha);
		if (queued.created()) {
			rabbit.convertAndSend(QueueConfig.EXCHANGE, QueueConfig.JOB_KEY, queued.scanId().toString());
		}
		return queued;
	}
}

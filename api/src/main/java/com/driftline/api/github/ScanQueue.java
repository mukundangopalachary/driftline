package com.driftline.api.github;

import java.util.List;
import java.util.UUID;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Queues scans for the scan service (decisions/0026): one scans row per repository and commit, then the scan id on
 * {@code scan.jobs}. The exchange and job queue are declared here too (same names and arguments as the scan
 * service), so a job queued before the scan service first starts is not lost.
 */
@Component
public class ScanQueue {

	public static final String EXCHANGE = "driftline.scan";
	public static final String JOBS = "scan.jobs";
	public static final String JOB_KEY = "job";

	public record Queued(UUID scanId, boolean created) {
	}

	private final JdbcTemplate jdbc;
	private final RabbitTemplate rabbit;

	public ScanQueue(JdbcTemplate jdbc, RabbitTemplate rabbit) {
		this.jdbc = jdbc;
		this.rabbit = rabbit;
	}

	@Bean
	static Declarables scanJobQueue() {
		DirectExchange exchange = new DirectExchange(EXCHANGE, true, false);
		Queue jobs = QueueBuilder.durable(JOBS).build();
		Binding binding = BindingBuilder.bind(jobs).to(exchange).with(JOB_KEY);
		return new Declarables(List.of(exchange, jobs, binding));
	}

	/** A commit already scanned or queued is not queued again. */
	public Queued enqueue(UUID repositoryId, String commitSha) {
		List<UUID> inserted = jdbc.queryForList("""
				insert into scans (repository_id, commit_sha) values (?, ?)
				on conflict (repository_id, commit_sha) do nothing returning id""", UUID.class, repositoryId, commitSha);
		if (inserted.isEmpty()) {
			return new Queued(jdbc.queryForObject("select id from scans where repository_id = ? and commit_sha = ?",
					UUID.class, repositoryId, commitSha), false);
		}
		rabbit.convertAndSend(EXCHANGE, JOB_KEY, inserted.get(0).toString());
		return new Queued(inserted.get(0), true);
	}
}

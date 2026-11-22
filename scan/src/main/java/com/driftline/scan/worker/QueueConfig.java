package com.driftline.scan.worker;

import java.util.ArrayList;
import java.util.List;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * RabbitMQ topology for scan jobs (decisions/0026).
 *
 * <pre>
 * driftline.scan --job--> scan.jobs          the worker takes one job at a time, acks after saving
 *                --retry.N--> scan.retry.N   waits retryDelays[N-1] (message TTL), then dead-letters back to "job"
 *                --dead--> scan.dead         jobs that failed every attempt, kept for inspection
 * </pre>
 *
 * A message is the scan id. Unacked messages return to scan.jobs when a worker dies.
 */
@Configuration
public class QueueConfig {

	public static final String EXCHANGE = "driftline.scan";
	public static final String JOBS = "scan.jobs";
	public static final String DEAD = "scan.dead";
	public static final String JOB_KEY = "job";
	public static final String DEAD_KEY = "dead";

	public static String retryQueue(int attempt) {
		return "scan.retry." + attempt;
	}

	public static String retryKey(int attempt) {
		return "retry." + attempt;
	}

	@Bean
	Declarables scanTopology(ScanProperties props) {
		DirectExchange exchange = new DirectExchange(EXCHANGE, true, false);
		List<org.springframework.amqp.core.Declarable> all = new ArrayList<>();
		all.add(exchange);
		Queue jobs = QueueBuilder.durable(JOBS).build();
		Queue dead = QueueBuilder.durable(DEAD).build();
		all.add(jobs);
		all.add(dead);
		all.add(BindingBuilder.bind(jobs).to(exchange).with(JOB_KEY));
		all.add(BindingBuilder.bind(dead).to(exchange).with(DEAD_KEY));
		for (int attempt = 1; attempt <= props.retryDelays().size(); attempt++) {
			Queue retry = QueueBuilder.durable(retryQueue(attempt))
				.ttl((int) props.retryDelays().get(attempt - 1).toMillis())
				.deadLetterExchange(EXCHANGE)
				.deadLetterRoutingKey(JOB_KEY)
				.build();
			all.add(retry);
			Binding binding = BindingBuilder.bind(retry).to(exchange).with(retryKey(attempt));
			all.add(binding);
		}
		return new Declarables(all);
	}
}

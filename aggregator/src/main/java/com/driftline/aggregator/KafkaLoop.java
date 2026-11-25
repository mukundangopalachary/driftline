package com.driftline.aggregator;

import java.time.Duration;
import java.util.List;
import java.util.Properties;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Reads {@code runtime.batches} and applies each message (decisions/0034). Offsets are committed by hand, only after
 * every message of a poll has been applied. A database failure drops the consumer without committing and starts a
 * new one after a pause, so the same messages come again and the batch ids make that safe. A message that can never
 * be applied is skipped and logged, so one bad message cannot block the topic.
 */
@Component
@ConditionalOnProperty(name = "driftline.aggregator.kafka-enabled", havingValue = "true", matchIfMissing = true)
public class KafkaLoop implements SmartLifecycle {

	private static final Logger log = LoggerFactory.getLogger(KafkaLoop.class);

	private final String bootstrap;
	private final String topic;
	private final String group;
	private final BatchProcessor processor;
	private final Duration retryPause;
	private volatile boolean running;
	private Thread thread;

	@org.springframework.beans.factory.annotation.Autowired
	public KafkaLoop(@Value("${driftline.aggregator.kafka-bootstrap}") String bootstrap,
			@Value("${driftline.aggregator.topic}") String topic, @Value("${driftline.aggregator.group}") String group,
			BatchProcessor processor) {
		this(bootstrap, topic, group, processor, Duration.ofSeconds(5));
	}

	public KafkaLoop(String bootstrap, String topic, String group, BatchProcessor processor, Duration retryPause) {
		this.bootstrap = bootstrap;
		this.topic = topic;
		this.group = group;
		this.processor = processor;
		this.retryPause = retryPause;
	}

	@Override
	public synchronized void start() {
		if (running) {
			return;
		}
		running = true;
		thread = new Thread(this::run, "runtime-batches");
		thread.start();
	}

	@Override
	public synchronized void stop() {
		running = false;
		if (thread != null) {
			try {
				thread.join(10_000);
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
		}
	}

	@Override
	public boolean isRunning() {
		return running;
	}

	private void run() {
		while (running) {
			try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(properties())) {
				consumer.subscribe(List.of(topic));
				while (running) {
					ConsumerRecords<String, String> records = consumer.poll(Duration.ofSeconds(1));
					if (records.isEmpty()) {
						continue;
					}
					records.forEach(r -> processor.process(r.value()));
					consumer.commitSync();
				}
			}
			catch (RuntimeException ex) {
				if (!running) {
					return;
				}
				log.error("aggregator loop failed, restarting its consumer after a pause", ex);
				try {
					Thread.sleep(retryPause.toMillis());
				}
				catch (InterruptedException ie) {
					Thread.currentThread().interrupt();
					return;
				}
			}
		}
	}

	private Properties properties() {
		Properties p = new Properties();
		p.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
		p.put(ConsumerConfig.GROUP_ID_CONFIG, group);
		p.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
		p.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
		p.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
		p.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
		p.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, "100");
		return p;
	}
}

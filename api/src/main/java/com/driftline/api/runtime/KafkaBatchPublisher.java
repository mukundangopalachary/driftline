package com.driftline.api.runtime;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Kafka producer for {@code runtime.batches}: key = project id (one project's batches stay in order), acks = all,
 * idempotent producer. The producer is created on first use, so the API starts without a broker. A send that does
 * not finish in 5 seconds fails, the endpoint answers 503, and the library resends the same batch id.
 */
@Component
public class KafkaBatchPublisher implements RuntimeBatchPublisher, DisposableBean {

	public static final String TOPIC = "runtime.batches";
	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final String bootstrap;
	private KafkaProducer<String, String> producer;

	public KafkaBatchPublisher(@Value("${driftline.runtime.kafka-bootstrap:localhost:29092}") String bootstrap) {
		this.bootstrap = bootstrap;
	}

	private synchronized KafkaProducer<String, String> producer() {
		if (producer == null) {
			Properties p = new Properties();
			p.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
			p.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
			p.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
			p.put(ProducerConfig.ACKS_CONFIG, "all");
			p.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, "true");
			p.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, "3000");
			p.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, "5000");
			p.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, "4000");
			producer = new KafkaProducer<>(p);
		}
		return producer;
	}

	@Override
	public void publish(UUID projectId, IngestBatch batch) {
		Map<String, Object> message = new LinkedHashMap<>();
		message.put("projectId", projectId);
		message.put("batchId", batch.batchId());
		message.put("windowStart", batch.windowStart());
		message.put("receivedAt", Instant.now());
		message.put("counters", batch.counters());
		try {
			producer().send(new ProducerRecord<>(TOPIC, projectId.toString(), JSON.writeValueAsString(message)))
				.get(6, TimeUnit.SECONDS);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("interrupted while publishing", ex);
		}
		catch (Exception ex) {
			throw new IllegalStateException("could not publish the batch", ex);
		}
	}

	@Override
	public synchronized void destroy() {
		if (producer != null) {
			producer.close(java.time.Duration.ofSeconds(2));
		}
	}
}

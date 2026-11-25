package com.driftline.aggregator;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/** decisions/0034: counts add up, redelivery changes nothing, restarts lose nothing, windows are enforced. */
@SpringBootTest
@Import(Infrastructure.class)
class AggregatorTests {

	@Autowired JdbcTemplate jdbc;
	@Autowired BatchProcessor processor;
	@Autowired Retention retention;

	private UUID project() {
		long n = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
		UUID user = jdbc.queryForObject("insert into users (github_id, github_login) values (?, ?) returning id", UUID.class, n, "u" + n);
		return jdbc.queryForObject("insert into projects (user_id, name) values (?, 'p') returning id", UUID.class, user);
	}

	private static String message(UUID project, UUID batch, Instant window, String counters) {
		return "{\"projectId\":\"" + project + "\",\"batchId\":\"" + batch + "\",\"windowStart\":\"" + window
				+ "\",\"receivedAt\":\"" + Instant.now() + "\",\"counters\":[" + counters + "]}";
	}

	private static String counter(String path, String status, long count, String deprecation) {
		return "{\"vendor\":\"stripe\",\"method\":\"GET\",\"path\":\"" + path + "\",\"statusClass\":\"" + status
				+ "\",\"apiVersion\":null,\"count\":" + count + ",\"deprecation\":" + (deprecation == null ? "null" : "\"" + deprecation + "\"")
				+ ",\"sunset\":null}";
	}

	private long calls(UUID project, String path) {
		Long n = jdbc.queryForObject("select coalesce(sum(calls), 0) from runtime_hourly where project_id = ? and path = ?", Long.class, project, path);
		return n == null ? 0 : n;
	}

	@Test
	void countsAddUpAndARedeliveredBatchChangesNothing() {
		UUID p = project();
		Instant w = Instant.now().minusSeconds(60);
		UUID batch = UUID.randomUUID();
		String m = message(p, batch, w, counter("/v1/customers", "2xx", 3, "true") + "," + counter("/v1/customers", "4xx", 1, null));
		assertThat(processor.process(m)).isEqualTo(BatchProcessor.Outcome.APPLIED);
		assertThat(processor.process(m)).isEqualTo(BatchProcessor.Outcome.DUPLICATE);
		assertThat(processor.process(message(p, UUID.randomUUID(), w, counter("/v1/customers", "2xx", 2, null))))
			.isEqualTo(BatchProcessor.Outcome.APPLIED);
		assertThat(calls(p, "/v1/customers")).isEqualTo(6);
		assertThat(jdbc.queryForObject("select count(*) from runtime_batches where project_id = ?", Integer.class, p)).isEqualTo(2);
		// last seen and the deprecation header seen earlier survive a later batch without one.
		assertThat(jdbc.queryForObject("select deprecation from runtime_endpoints where project_id = ?", String.class, p)).isEqualTo("true");
		assertThat(jdbc.queryForObject("select count(*) from runtime_endpoints where project_id = ?", Integer.class, p)).isEqualTo(1);
	}

	@Test
	void unreadableMessagesAndUnknownProjectsAreSkippedNotRetried() {
		assertThat(processor.process("not json")).isEqualTo(BatchProcessor.Outcome.REJECTED);
		assertThat(processor.process("{\"counters\":[]}")).isEqualTo(BatchProcessor.Outcome.REJECTED);
		assertThat(processor.process(message(UUID.randomUUID(), UUID.randomUUID(), Instant.now(), counter("/v1/x", "2xx", 1, null))))
			.isEqualTo(BatchProcessor.Outcome.REJECTED);
	}

	@Test
	void retentionRollsOldHourlyIntoDailyAndDeletesWhatIsPastItsWindow() {
		UUID p = project();
		Instant old = Instant.now().minus(40, ChronoUnit.DAYS);
		processor.process(message(p, UUID.randomUUID(), old, counter("/v1/old", "2xx", 5, null)));
		processor.process(message(p, UUID.randomUUID(), old.plus(1, ChronoUnit.HOURS), counter("/v1/old", "2xx", 7, null)));
		processor.process(message(p, UUID.randomUUID(), Instant.now().minusSeconds(60), counter("/v1/new", "2xx", 2, null)));
		jdbc.update("update runtime_batches set processed_at = now() - interval '8 days' where project_id = ?", p);
		jdbc.update("""
				insert into runtime_daily (project_id, vendor, method, path, api_version, status_class, day, calls)
				values (?, 'stripe', 'GET', '/v1/ancient', '', '2xx', current_date - 500, 9)""", p);
		jdbc.update("""
				insert into runtime_endpoints (project_id, vendor, method, path, api_version, first_seen, last_seen)
				values (?, 'stripe', 'GET', '/v1/gone', '', now() - interval '500 days', now() - interval '400 days')""", p);

		retention.run();

		assertThat(calls(p, "/v1/old")).isZero();
		assertThat(jdbc.queryForObject("select sum(calls) from runtime_daily where project_id = ? and path = '/v1/old'", Long.class, p)).isEqualTo(12);
		assertThat(calls(p, "/v1/new")).isEqualTo(2);
		assertThat(jdbc.queryForObject("select count(*) from runtime_daily where project_id = ? and path = '/v1/ancient'", Integer.class, p)).isZero();
		assertThat(jdbc.queryForObject("select count(*) from runtime_endpoints where project_id = ? and path = '/v1/gone'", Integer.class, p)).isZero();
		assertThat(jdbc.queryForObject("select count(*) from runtime_batches where project_id = ?", Integer.class, p)).isZero();
	}

	@Test
	void deletingAProjectRemovesItsRollups() {
		UUID p = project();
		processor.process(message(p, UUID.randomUUID(), Instant.now(), counter("/v1/x", "2xx", 1, null)));
		jdbc.update("delete from projects where id = ?", p);
		assertThat(jdbc.queryForObject("select count(*) from runtime_hourly where project_id = ?", Integer.class, p)).isZero();
		assertThat(jdbc.queryForObject("select count(*) from runtime_endpoints where project_id = ?", Integer.class, p)).isZero();
	}

	@Test
	void restartsAndDuplicateDeliveryOnKafkaNeverDoubleCount() throws Exception {
		UUID p = project();
		String topic = "runtime.batches";
		String group = "test-" + UUID.randomUUID();
		String bootstrap = Infrastructure.KAFKA.getBootstrapServers();
		UUID a = UUID.randomUUID();
		UUID b = UUID.randomUUID();
		Instant w = Instant.now().minusSeconds(60);
		Properties props = new Properties();
		props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
		props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
		props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
		try (KafkaProducer<String, String> producer = new KafkaProducer<>(props)) {
			send(producer, topic, p, message(p, a, w, counter("/v1/kafka", "2xx", 4, null)));
			send(producer, topic, p, message(p, a, w, counter("/v1/kafka", "2xx", 4, null))); // same batch again
			KafkaLoop first = new KafkaLoop(bootstrap, topic, group, processor, Duration.ofMillis(200));
			first.start();
			await(() -> calls(p, "/v1/kafka") == 4);
			first.stop();
			// While the aggregator is down, more arrives, including another copy of an old batch.
			send(producer, topic, p, message(p, b, w, counter("/v1/kafka", "2xx", 6, null)));
			send(producer, topic, p, message(p, a, w, counter("/v1/kafka", "2xx", 4, null)));
			KafkaLoop second = new KafkaLoop(bootstrap, topic, group, processor, Duration.ofMillis(200));
			second.start();
			await(() -> calls(p, "/v1/kafka") == 10);
			Thread.sleep(1500); // give a wrongly counted duplicate time to show up
			second.stop();
		}
		assertThat(calls(p, "/v1/kafka")).isEqualTo(10);
	}

	private static void send(KafkaProducer<String, String> producer, String topic, UUID project, String value) throws Exception {
		producer.send(new ProducerRecord<>(topic, project.toString(), value)).get();
	}

	private static void await(java.util.function.BooleanSupplier condition) throws InterruptedException {
		Instant until = Instant.now().plusSeconds(60);
		while (!condition.getAsBoolean()) {
			if (Instant.now().isAfter(until)) {
				throw new AssertionError("condition not reached in 60 seconds");
			}
			Thread.sleep(200);
		}
	}
}

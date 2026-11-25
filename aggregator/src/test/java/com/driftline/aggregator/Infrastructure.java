package com.driftline.aggregator;

import org.flywaydb.core.Flyway;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** Real Postgres (schema from the API's migrations) and a real single-node Kafka, shared by every test context. */
@TestConfiguration(proxyBeanMethods = false)
public class Infrastructure {

	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:16"));
	static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("apache/kafka:3.9.1"));

	static {
		POSTGRES.start();
		KAFKA.start();
		Flyway.configure()
			.dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
			.locations("filesystem:../api/src/main/resources/db/migration")
			.load()
			.migrate();
	}

	@Bean
	DynamicPropertyRegistrar infrastructureProperties() {
		return registry -> {
			registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
			registry.add("spring.datasource.username", POSTGRES::getUsername);
			registry.add("spring.datasource.password", POSTGRES::getPassword);
			registry.add("driftline.aggregator.kafka-bootstrap", KAFKA::getBootstrapServers);
			// The tests start their own loops, so the application's one stays off.
			registry.add("driftline.aggregator.kafka-enabled", () -> "false");
		};
	}
}

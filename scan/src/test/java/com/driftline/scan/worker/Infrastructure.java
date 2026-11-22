package com.driftline.scan.worker;

import java.nio.file.Files;
import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** Real Postgres (schema from the API's migrations) and RabbitMQ, shared by every test context. */
@TestConfiguration(proxyBeanMethods = false)
public class Infrastructure {

	static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:16"));
	static final RabbitMQContainer RABBIT = new RabbitMQContainer(DockerImageName.parse("rabbitmq:4.2-management"));
	static final Path ARCHIVES;

	static {
		POSTGRES.start();
		RABBIT.start();
		Flyway.configure()
			.dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
			.locations("filesystem:../api/src/main/resources/db/migration")
			.load()
			.migrate();
		try {
			ARCHIVES = Files.createTempDirectory("scan-archives");
		}
		catch (java.io.IOException ex) {
			throw new IllegalStateException(ex);
		}
	}

	@Bean
	DynamicPropertyRegistrar infrastructureProperties() {
		return registry -> {
			registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
			registry.add("spring.datasource.username", POSTGRES::getUsername);
			registry.add("spring.datasource.password", POSTGRES::getPassword);
			registry.add("spring.rabbitmq.host", RABBIT::getHost);
			registry.add("spring.rabbitmq.port", RABBIT::getAmqpPort);
			registry.add("spring.rabbitmq.username", RABBIT::getAdminUsername);
			registry.add("spring.rabbitmq.password", RABBIT::getAdminPassword);
			registry.add("driftline.scan.archive-dir", ARCHIVES::toString);
			registry.add("driftline.scan.retry-delays", () -> "200ms,200ms,200ms");
		};
	}
}

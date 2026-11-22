package com.driftline.scan;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Scan service (plan.md Stage 4). For now it holds the scanner (analysis) and the SDK table generator (sdk). The
 * RabbitMQ worker that pulls scan jobs comes next (decisions/0026).
 */
@SpringBootApplication
public class ScanApplication {

	public static void main(String[] args) {
		SpringApplication.run(ScanApplication.class, args);
	}
}

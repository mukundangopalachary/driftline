package com.driftline.aggregator;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Rolls runtime call metadata up per endpoint (plan.md Stage 6, decisions/0034). */
@SpringBootApplication
@EnableScheduling
public class AggregatorApplication {

	public static void main(String[] args) {
		SpringApplication.run(AggregatorApplication.class, args);
	}
}

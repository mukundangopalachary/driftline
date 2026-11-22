package com.driftline.scan.analysis;

/**
 * One place in a repository where vendor API usage was found (plan.md Stage 4: "here is the file and line").
 *
 * @param kind {@code sdk} for an SDK call resolved through the vendor's method table, {@code url} for a vendor URL
 * written in the code
 * @param symbol what was matched, e.g. {@code stripe.customers.create} or the URL text
 * @param line 1-based
 * @param column 1-based
 */
public record UsageHit(String vendor, String httpMethod, String path, String file, int line, int column, String kind,
		String symbol) {
}

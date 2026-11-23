package com.driftline.scan.analysis;

/**
 * One place in a repository where vendor API usage was found (plan.md Stage 4: "here is the file and line").
 *
 * @param kind {@code sdk} for an SDK call resolved through the vendor's method table, {@code url} for a vendor URL
 * written in the code, {@code model} for a model name written in the code (decisions/0029; path is null)
 * @param symbol what was matched, e.g. {@code stripe.customers.create}, the URL text (no query string, secrets
 * masked), or the model name
 * @param snippet the line before, the line, and the line after, secrets masked (decisions/0031)
 * @param line 1-based
 * @param column 1-based
 */
public record UsageHit(String vendor, String httpMethod, String path, String file, int line, int column, String kind,
		String symbol, String model, String snippet) {

	public UsageHit(String vendor, String httpMethod, String path, String file, int line, int column, String kind,
			String symbol) {
		this(vendor, httpMethod, path, file, line, column, kind, symbol, null, null);
	}

	public UsageHit withSnippet(String snippet) {
		return new UsageHit(vendor, httpMethod, path, file, line, column, kind, symbol, model, snippet);
	}
}

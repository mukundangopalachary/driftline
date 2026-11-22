package com.driftline.scan.analysis;

import java.util.regex.Pattern;

/** Path helpers shared by the scanner and the table generator. */
public final class Paths {

	private static final Pattern PARAM = Pattern.compile("\\$\\{[^}]*\\}|\\{[^}]*\\}");

	private Paths() {
	}

	/** Path parameters are compared by position: {@code /v1/customers/${id}} equals {@code /v1/customers/{customer}}. */
	public static String normalise(String path) {
		return PARAM.matcher(path).replaceAll("{}");
	}
}

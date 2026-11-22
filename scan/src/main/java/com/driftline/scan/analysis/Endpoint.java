package com.driftline.scan.analysis;

/** An HTTP operation of a vendor API. {@code method} is null when the code does not say (a URL with no method). */
public record Endpoint(String method, String path) {
}

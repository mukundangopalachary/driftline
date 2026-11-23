package com.driftline.scan.analysis;

import java.util.List;

/**
 * How a vendor's SDK is imported and its API addressed. Hand-maintained in {@code sdk/vendors.json}.
 *
 * @param modules npm package names that export the client, e.g. {@code stripe}, {@code @octokit/rest}
 * @param constructors exports that create a client: {@code default} for the default export, or named exports
 * @param stripPrefix a first call segment that is not part of the method table key ({@code rest} in
 * {@code octokit.rest.repos.get}), or null
 * @param host the API host as written in URLs
 * @param basePath the part of URL paths that the vendor's spec leaves out ({@code /v1} for OpenAI)
 * @param modelPattern model names worth recording when written as string literals in a file that uses this vendor
 * (decisions/0029), or null
 */
public record VendorProfile(String vendor, List<String> modules, List<String> constructors, String stripPrefix,
		String host, String basePath, String modelPattern) {
}

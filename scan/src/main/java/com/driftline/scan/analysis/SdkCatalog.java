package com.driftline.scan.analysis;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Vendor profiles ({@code sdk/vendors.json}, hand-maintained) and generated SDK tables ({@code sdk/tables/*.json}),
 * read from the classpath.
 */
public record SdkCatalog(List<VendorProfile> profiles, List<SdkTable> tables) {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	public static SdkCatalog load(String base) {
		var resolver = new PathMatchingResourcePatternResolver();
		try {
			List<VendorProfile> profiles;
			try (InputStream in = resolver.getResource("classpath:" + base + "/vendors.json").getInputStream()) {
				profiles = JSON.readValue(in, new TypeReference<List<VendorProfile>>() {
				});
			}
			List<SdkTable> tables = new ArrayList<>();
			for (Resource resource : resolver.getResources("classpath*:" + base + "/tables/*.json")) {
				try (InputStream in = resource.getInputStream()) {
					tables.add(JSON.readValue(in, SdkTable.class));
				}
			}
			return new SdkCatalog(profiles, tables);
		}
		catch (IOException ex) {
			throw new IllegalStateException("Cannot read the SDK catalog under " + base, ex);
		}
	}
}

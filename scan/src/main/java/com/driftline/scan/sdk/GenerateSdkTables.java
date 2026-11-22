package com.driftline.scan.sdk;

import com.driftline.scan.analysis.SdkTable;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code ./gradlew generateSdkTables --args="VENDOR PACKAGE_DIR OUT_DIR [SPEC.json]"}. Usually run by
 * scripts/generate-sdk-tables.sh. Writes OUT_DIR/VENDOR.json and lists entries that are not in the spec.
 */
public final class GenerateSdkTables {

	private static final JsonMapper JSON = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();
	private static final List<String> METHODS = List.of("get", "put", "post", "delete", "patch", "head", "options");

	private GenerateSdkTables() {
	}

	public static void main(String[] args) throws Exception {
		if (args.length < 3) {
			System.err.println("usage: VENDOR PACKAGE_DIR OUT_DIR [SPEC.json]");
			System.exit(2);
		}
		SdkTable table = SdkTableGenerator.generate(args[0], Path.of(args[1]));
		Path out = Path.of(args[2]).resolve(args[0] + ".json");
		Files.createDirectories(out.getParent());
		JSON.writeValue(out.toFile(), table);
		System.out.printf("%s: %d methods from %s %s -> %s%n", args[0], table.methods().size(), table.sdk(),
				table.sdkVersion(), out);
		if (args.length > 3) {
			List<String> unmatched = SdkTableGenerator.unmatched(table, specOperations(Path.of(args[3])));
			System.out.printf("  %d (%.0f%%) map to an operation in the spec; %d do not:%n",
					table.methods().size() - unmatched.size(),
					100.0 * (table.methods().size() - unmatched.size()) / Math.max(1, table.methods().size()),
					unmatched.size());
			unmatched.forEach(u -> System.out.println("    " + u));
		}
	}

	static Set<String> specOperations(Path spec) throws Exception {
		JsonNode paths = JSON.readTree(spec.toFile()).path("paths");
		Set<String> operations = new HashSet<>();
		for (Map.Entry<String, JsonNode> path : paths.properties()) {
			for (String method : METHODS) {
				if (path.getValue().has(method)) {
					operations.add(method.toUpperCase(Locale.ROOT) + " " + path.getKey());
				}
			}
		}
		return operations;
	}
}

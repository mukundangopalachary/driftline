package com.driftline.scan.analysis;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.core.json.JsonReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Resolves imports between a repository's own files for the scanner's second pass: relative specifiers
 * ({@code ./openai}, {@code ../lib/stripe}) and the root tsconfig.json {@code paths} aliases
 * ({@code "@/*": ["./*"]}). When there is no tsconfig, the common {@code @/} and {@code ~/} aliases are tried
 * against the root and {@code src/}. npm packages resolve to nothing.
 */
final class RepoModules implements FileAnalyzer.ModuleResolver {

	private static final List<String> SUFFIXES = List.of("", ".ts", ".tsx", ".js", ".jsx", ".mjs", ".cjs", ".mts",
			".cts", "/index.ts", "/index.tsx", "/index.js", "/index.jsx");
	private static final JsonMapper LENIENT = JsonMapper.builder()
		.enable(JsonReadFeature.ALLOW_JAVA_COMMENTS)
		.enable(JsonReadFeature.ALLOW_TRAILING_COMMA)
		.build();

	private record Alias(String prefix, List<String> targets) {
	}

	/** relative path -> its exports (only files that export a client or factory are present). */
	private final Map<String, Map<String, FileAnalyzer.Export>> exports;
	private final List<Alias> aliases;

	RepoModules(Map<String, Map<String, FileAnalyzer.Export>> exports, List<Alias> aliases) {
		this.exports = exports;
		this.aliases = aliases;
	}

	static RepoModules of(Path root, Map<String, Map<String, FileAnalyzer.Export>> exports) {
		return new RepoModules(exports, readAliases(root));
	}

	boolean isEmpty() {
		return exports.isEmpty();
	}

	@Override
	public Map<String, FileAnalyzer.Export> exportsOf(String fromFile, String specifier) {
		if (exports.isEmpty()) {
			return null;
		}
		List<String> bases = new ArrayList<>();
		if (specifier.startsWith(".")) {
			Path parent = Path.of(fromFile).getParent();
			bases.add((parent == null ? Path.of(specifier) : parent.resolve(specifier)).normalize().toString());
		}
		else {
			for (Alias alias : aliases) {
				if (specifier.startsWith(alias.prefix())) {
					for (String target : alias.targets()) {
						bases.add(Path.of(target).resolve(specifier.substring(alias.prefix().length())).normalize().toString());
					}
				}
			}
		}
		for (String base : bases) {
			for (String suffix : SUFFIXES) {
				Map<String, FileAnalyzer.Export> found = exports.get((base + suffix).replace('\\', '/'));
				if (found != null) {
					return found;
				}
			}
		}
		return null;
	}

	/** tsconfig.json compilerOptions.paths, e.g. {@code "@/*": ["./*"]} becomes prefix "@/" -> target "". */
	static List<Alias> readAliases(Path root) {
		List<Alias> aliases = new ArrayList<>();
		Path tsconfig = root.resolve("tsconfig.json");
		if (Files.isRegularFile(tsconfig)) {
			try {
				JsonNode options = LENIENT.readTree(Files.readString(tsconfig)).path("compilerOptions");
				String baseUrl = options.path("baseUrl").asString(".");
				for (Map.Entry<String, JsonNode> entry : options.path("paths").properties()) {
					String prefix = entry.getKey().replaceAll("\\*$", "");
					List<String> targets = new ArrayList<>();
					for (JsonNode target : entry.getValue()) {
						targets.add(Path.of(baseUrl).resolve(target.asString("").replaceAll("\\*$", "")).normalize().toString());
					}
					if (!prefix.isEmpty() && !targets.isEmpty()) {
						aliases.add(new Alias(prefix, targets));
					}
				}
			}
			catch (IOException | RuntimeException ex) {
				// An unreadable tsconfig only means fewer imports are followed.
			}
		}
		if (aliases.isEmpty()) {
			aliases.add(new Alias("@/", List.of("", "src")));
			aliases.add(new Alias("~/", List.of("", "src")));
		}
		return aliases;
	}

	static Map<String, Map<String, FileAnalyzer.Export>> newIndex() {
		return new HashMap<>();
	}
}

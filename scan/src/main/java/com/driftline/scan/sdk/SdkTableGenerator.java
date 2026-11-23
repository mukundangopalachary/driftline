package com.driftline.scan.sdk;

import com.driftline.scan.analysis.Endpoint;
import com.driftline.scan.analysis.Paths;
import com.driftline.scan.analysis.SdkTable;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Builds SDK method to endpoint tables from an unpacked npm package (research/sdk-endpoint-tables.md). Each SDK
 * keeps the mapping in generated, regular code, so reading it as text is reliable. The result is checked against
 * the vendor spec by {@link #unmatched}.
 *
 * <ul>
 * <li>{@code stripe}: resource classes call {@code this._makeRequest('POST', `/v1/...`)}; {@code resources.js}
 * names them ({@code customers}, {@code billingPortal.sessions}).</li>
 * <li>{@code openai}: resource classes call {@code this._client.post('/...')} and wire sub-resources with
 * {@code this.completions = new Mod.Completions(...)}, starting from the {@code OpenAI} class in {@code client.js}.</li>
 * <li>{@code @octokit/plugin-rest-endpoint-methods}: a ready table in {@code dist-src/generated/endpoints.js}.</li>
 * <li>{@code @google/genai} (decisions/0029): each method of a module class has a Vertex AI branch and a Gemini API
 * branch, each with {@code formatMap('{model}:generateContent', ...)} and {@code httpMethod: 'POST'}. Only the Gemini
 * API branch is read, and paths are written as in the v1beta Discovery document ({@code /v1beta/models/{model}...}).
 * The client names the modules: {@code this.models = new Models(this.apiClient)}.</li>
 * </ul>
 */
public final class SdkTableGenerator {

	private SdkTableGenerator() {
	}

	public static SdkTable generate(String vendor, Path packageDir) {
		String sdk = packageName(packageDir);
		String version = packageVersion(packageDir);
		Map<String, Endpoint> methods = switch (sdk) {
			case "stripe" -> stripe(packageDir);
			case "openai" -> openai(packageDir);
			case "@octokit/plugin-rest-endpoint-methods" -> octokit(packageDir);
			case "@google/genai" -> googleGenai(packageDir);
			default -> throw new IllegalArgumentException("No extractor for package " + sdk);
		};
		return new SdkTable(vendor, sdk, version, new TreeMap<>(methods));
	}

	/** Table entries whose endpoint is not in the spec, for review. */
	public static List<String> unmatched(SdkTable table, Set<String> specOperations) {
		Set<String> normalised = new HashSet<>();
		specOperations.forEach(op -> normalised.add(Paths.normalise(op)));
		List<String> missing = new ArrayList<>();
		table.methods().forEach((method, endpoint) -> {
			if (!normalised.contains(endpoint.method() + " " + Paths.normalise(endpoint.path()))) {
				missing.add(method + " -> " + endpoint.method() + " " + endpoint.path());
			}
		});
		return missing;
	}

	// ---- package.json --------------------------------------------------------------------------------------------

	private static final Pattern NAME = Pattern.compile("\"name\"\\s*:\\s*\"([^\"]+)\"");
	private static final Pattern VERSION = Pattern.compile("\"version\"\\s*:\\s*\"([^\"]+)\"");

	private static String packageName(Path dir) {
		return find(NAME, read(dir.resolve("package.json")), "package name");
	}

	private static String packageVersion(Path dir) {
		return find(VERSION, read(dir.resolve("package.json")), "package version");
	}

	private static String find(Pattern pattern, String text, String what) {
		Matcher m = pattern.matcher(text);
		if (!m.find()) {
			throw new IllegalArgumentException("No " + what + " in package.json");
		}
		return m.group(1);
	}

	private static String read(Path file) {
		try {
			return Files.readString(file);
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}

	private static List<Path> jsFiles(Path dir) {
		try (Stream<Path> files = Files.walk(dir)) {
			return files.filter(p -> p.toString().endsWith(".js") && Files.isRegularFile(p)).sorted().toList();
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}

	/** {@code /v1/customers/${encodeURIComponent(id)}} becomes {@code /v1/customers/{id}}. */
	static String cleanPath(String raw) {
		Matcher m = Pattern.compile("\\$\\{([^}]*)\\}").matcher(raw);
		StringBuilder out = new StringBuilder();
		while (m.find()) {
			String expression = m.group(1);
			Matcher name = Pattern.compile("([A-Za-z_$][\\w$]*)\\)?\\s*$").matcher(expression);
			String param = name.find() ? name.group(1) : "param";
			m.appendReplacement(out, Matcher.quoteReplacement("{" + param + "}"));
		}
		m.appendTail(out);
		return out.toString();
	}

	/** The client property for a resource export: {@code Customers} is {@code customers}, {@code OAuth} is {@code oauth}. */
	private static String camel(String name) {
		if (name.equals("OAuth")) {
			return "oauth"; // the one export Stripe names by hand (this.oauth = new OAuthResource(this))
		}
		return name.isEmpty() ? name : Character.toLowerCase(name.charAt(0)) + name.substring(1);
	}

	// ---- Stripe ----------------------------------------------------------------------------------------------------

	private static final Pattern STRIPE_CLASS = Pattern.compile("class (\\w+) extends");
	private static final Pattern STRIPE_METHOD = Pattern.compile(
			"^    (\\w+)\\([^)]*\\) \\{\\s*return this\\._makeRequest\\('(\\w+)', [`'\"]([^`'\"]+)", Pattern.MULTILINE);
	private static final Pattern REQUIRE = Pattern.compile(
			"(?:const|var) (\\w+) = (?:tslib_1\\.__importStar\\()?require\\(\"(\\.[^\"]+)\"\\)");
	private static final Pattern EXPORT_GETTER = Pattern.compile(
			"Object\\.defineProperty\\(exports, \"(\\w+)\", \\{ enumerable: true, get: function \\(\\) \\{ return (\\w+)\\.(\\w+); \\} \\}\\)");
	private static final Pattern STRIPE_NAMESPACE = Pattern.compile("resourceNamespace\\)\\('(\\w+)', \\{(.*?)\\}\\);",
			Pattern.DOTALL);
	private static final Pattern NAMESPACE_ENTRY = Pattern.compile("(\\w+): (\\w+)\\.(\\w+)");

	private record ClassRef(Path file, String name) {
	}

	private static Map<String, Endpoint> stripe(Path dir) {
		Path base = dir.resolve("cjs");
		Map<ClassRef, Map<String, Endpoint>> classes = new HashMap<>();
		for (Path file : jsFiles(base.resolve("resources"))) {
			String text = read(file);
			Matcher cls = STRIPE_CLASS.matcher(text);
			if (!cls.find()) {
				continue;
			}
			Map<String, Endpoint> methods = new TreeMap<>();
			Matcher m = STRIPE_METHOD.matcher(text);
			while (m.find()) {
				methods.put(m.group(1), new Endpoint(m.group(2).toUpperCase(Locale.ROOT), cleanPath(m.group(3))));
			}
			classes.put(new ClassRef(file.toAbsolutePath().normalize(), cls.group(1)), methods);
		}
		Path resourcesFile = base.resolve("resources.js");
		String resources = read(resourcesFile);
		Map<String, Path> vars = requires(resourcesFile, resources);
		Map<String, Endpoint> table = new TreeMap<>();
		Matcher exported = EXPORT_GETTER.matcher(resources);
		while (exported.find()) {
			String prefix = camel(exported.group(1).replace("Resource", ""));
			addAll(table, prefix, classes.get(new ClassRef(vars.get(exported.group(2)), exported.group(3))));
		}
		Matcher namespace = STRIPE_NAMESPACE.matcher(resources);
		while (namespace.find()) {
			Matcher entry = NAMESPACE_ENTRY.matcher(namespace.group(2));
			while (entry.find()) {
				addAll(table, namespace.group(1) + "." + camel(entry.group(1)),
						classes.get(new ClassRef(vars.get(entry.group(2)), entry.group(3))));
			}
		}
		return table;
	}

	private static void addAll(Map<String, Endpoint> table, String prefix, Map<String, Endpoint> methods) {
		if (methods != null) {
			methods.forEach((name, endpoint) -> table.put(prefix + "." + name, endpoint));
		}
	}

	private static Map<String, Path> requires(Path file, String text) {
		Map<String, Path> vars = new HashMap<>();
		Matcher m = REQUIRE.matcher(text);
		while (m.find()) {
			vars.put(m.group(1), file.getParent().resolve(m.group(2)).toAbsolutePath().normalize());
		}
		return vars;
	}

	// ---- OpenAI ----------------------------------------------------------------------------------------------------

	private static final Pattern JS_CLASS = Pattern.compile("^class (\\w+)(?: extends [\\w.]+)? \\{(.*?)^\\}",
			Pattern.MULTILINE | Pattern.DOTALL);
	private static final Pattern JS_METHOD = Pattern.compile("^    (\\w+)\\([^)]*\\) \\{(.*?)^    \\}",
			Pattern.MULTILINE | Pattern.DOTALL);
	private static final Pattern CLIENT_CALL = Pattern.compile(
			"_client\\s*\\.(get|post|put|patch|delete|getAPIList)\\((?:\\(0, path_1\\.path\\) )?[`'\"]([^`'\"]+)[`'\"]([^;]*)");
	private static final Pattern PAGER_METHOD = Pattern.compile("method:\\s*'(\\w+)'");
	private static final Pattern CHILD = Pattern.compile("this\\.(\\w+) = new (\\w+)\\.(\\w+)\\(");
	private static final Pattern EXPORT_STAR = Pattern.compile("__exportStar\\(require\\(\"(\\.[^\"]+)\"\\)");

	private record JsClass(Map<String, Endpoint> methods, Map<String, ClassRef> children) {
	}

	private static Map<String, Endpoint> openai(Path dir) {
		Map<ClassRef, JsClass> classes = new HashMap<>();
		Map<Path, Map<String, ClassRef>> reexports = new HashMap<>();
		Map<Path, List<Path>> stars = new HashMap<>();
		List<Path> files = new ArrayList<>(jsFiles(dir.resolve("resources")));
		files.add(dir.resolve("client.js"));
		for (Path file : files) {
			Path key = file.toAbsolutePath().normalize();
			String text = read(file);
			Map<String, Path> vars = requires(file, text);
			Map<String, ClassRef> exports = new HashMap<>();
			Matcher ex = EXPORT_GETTER.matcher(text);
			while (ex.find()) {
				exports.put(ex.group(1), new ClassRef(vars.get(ex.group(2)), ex.group(3)));
			}
			reexports.put(key, exports);
			List<Path> starTargets = new ArrayList<>();
			Matcher star = EXPORT_STAR.matcher(text);
			while (star.find()) {
				starTargets.add(file.getParent().resolve(star.group(1)).toAbsolutePath().normalize());
			}
			stars.put(key, starTargets);
			Matcher cls = JS_CLASS.matcher(text);
			while (cls.find()) {
				Map<String, Endpoint> methods = new TreeMap<>();
				Matcher m = JS_METHOD.matcher(cls.group(2));
				while (m.find()) {
					Matcher call = CLIENT_CALL.matcher(m.group(2));
					if (m.group(1).equals("constructor") || !call.find()) {
						continue;
					}
					String verb = call.group(1);
					if (verb.equals("getAPIList")) {
						// Pagers default to GET; a few (search) pass method: 'post'.
						Matcher pager = PAGER_METHOD.matcher(call.group(3));
						verb = pager.find() ? pager.group(1) : "get";
					}
					methods.put(m.group(1), new Endpoint(verb.toUpperCase(Locale.ROOT), cleanPath(call.group(2))));
				}
				Map<String, ClassRef> children = new TreeMap<>();
				Matcher child = CHILD.matcher(cls.group(2));
				while (child.find()) {
					Path target = vars.get(child.group(2));
					if (target != null) {
						children.put(child.group(1), new ClassRef(target, child.group(3)));
					}
				}
				classes.put(new ClassRef(key, cls.group(1)), new JsClass(methods, children));
			}
		}
		Map<String, Endpoint> table = new TreeMap<>();
		walk(new ClassRef(dir.resolve("client.js").toAbsolutePath().normalize(), "OpenAI"), "", classes, reexports,
				stars, table, new HashSet<>());
		return table;
	}

	private static ClassRef resolve(ClassRef ref, Map<ClassRef, JsClass> classes, Map<Path, Map<String, ClassRef>> reexports,
			Map<Path, List<Path>> stars, int depth) {
		if (ref == null || ref.file() == null || depth > 6) {
			return null;
		}
		for (Path candidate : List.of(ref.file(), Path.of(ref.file() + ".js"), ref.file().resolve("index.js"))) {
			Path file = candidate.toAbsolutePath().normalize();
			ClassRef direct = new ClassRef(file, ref.name());
			if (classes.containsKey(direct)) {
				return direct;
			}
			ClassRef exported = reexports.getOrDefault(file, Map.of()).get(ref.name());
			if (exported != null) {
				return resolve(exported, classes, reexports, stars, depth + 1);
			}
			for (Path star : stars.getOrDefault(file, List.of())) {
				ClassRef found = resolve(new ClassRef(star, ref.name()), classes, reexports, stars, depth + 1);
				if (found != null) {
					return found;
				}
			}
		}
		return null;
	}

	private static void walk(ClassRef ref, String prefix, Map<ClassRef, JsClass> classes,
			Map<Path, Map<String, ClassRef>> reexports, Map<Path, List<Path>> stars, Map<String, Endpoint> table,
			Set<ClassRef> seen) {
		ClassRef resolved = resolve(ref, classes, reexports, stars, 0);
		if (resolved == null || !seen.add(resolved)) {
			return;
		}
		JsClass cls = classes.get(resolved);
		cls.methods().forEach((name, endpoint) -> table.put(prefix.isEmpty() ? name : prefix + "." + name, endpoint));
		cls.children().forEach((property, child) -> walk(child, prefix.isEmpty() ? property : prefix + "." + property,
				classes, reexports, stars, table, new HashSet<>(seen)));
	}

	// ---- Octokit ---------------------------------------------------------------------------------------------------

	private static final Pattern OCTOKIT_GROUP = Pattern.compile("^  (\\w+): \\{(.*?)^  \\}", Pattern.MULTILINE | Pattern.DOTALL);
	private static final Pattern OCTOKIT_ENTRY = Pattern.compile("^    (\\w+): \\[\\s*\"(\\w+) ([^\"]+)\"", Pattern.MULTILINE);

	private static Map<String, Endpoint> octokit(Path dir) {
		String text = read(dir.resolve("dist-src/generated/endpoints.js"));
		Map<String, Endpoint> table = new TreeMap<>();
		Matcher group = OCTOKIT_GROUP.matcher(text);
		while (group.find()) {
			Matcher entry = OCTOKIT_ENTRY.matcher(group.group(2));
			while (entry.find()) {
				table.put(group.group(1) + "." + entry.group(1), new Endpoint(entry.group(2), entry.group(3)));
			}
		}
		return table;
	}

	// ---- Google Gemini (@google/genai) -----------------------------------------------------------------------------

	private static final Pattern GENAI_MODULE = Pattern.compile(
			"^(?:class (\\w+)|let (\\w+\\$\\d+) = class \\w+) extends BaseModule \\{(.*?)^\\}",
			Pattern.MULTILINE | Pattern.DOTALL);
	private static final Pattern GENAI_METHOD = Pattern.compile("^    async (\\w+)\\(params\\) \\{(.*?)^    \\}",
			Pattern.MULTILINE | Pattern.DOTALL);
	private static final Pattern GENAI_PATH = Pattern.compile("formatMap\\('([^']+)'");
	private static final Pattern GENAI_VERB = Pattern.compile("httpMethod: '(\\w+)'");
	private static final Pattern GENAI_WIRING = Pattern.compile("this\\.(\\w+) = new (\\w+(?:\\$\\d+)?)\\(this\\.apiClient\\)");
	/** The collection a module's {@code {name}} placeholder stands for (resource names look like cachedContents/abc). */
	private static final Map<String, String> GENAI_COLLECTIONS = Map.of("Models", "models", "Caches", "cachedContents",
			"Files$1", "files", "Batches", "batches", "Operations", "operations", "Tunings", "tunedModels",
			"FileSearchStores", "fileSearchStores", "Tokens", "authTokens");

	private static Map<String, Endpoint> googleGenai(Path dir) {
		String text = read(dir.resolve("dist/index.cjs"));
		int client = text.indexOf("\nclass GoogleGenAI {");
		if (client < 0) {
			throw new IllegalArgumentException("@google/genai: GoogleGenAI class not found");
		}
		Map<String, String> propertyOf = new HashMap<>();
		Matcher wiring = GENAI_WIRING.matcher(text.substring(client, Math.min(text.length(), client + 20_000)));
		while (wiring.find()) {
			propertyOf.put(wiring.group(2), wiring.group(1));
		}
		Map<String, Endpoint> table = new TreeMap<>();
		Matcher module = GENAI_MODULE.matcher(text);
		while (module.find()) {
			String cls = module.group(1) != null ? module.group(1) : module.group(2);
			String property = propertyOf.get(cls);
			String collection = GENAI_COLLECTIONS.get(cls);
			if (property == null || collection == null) {
				continue;
			}
			Matcher method = GENAI_METHOD.matcher(module.group(3));
			while (method.find()) {
				String body = method.group(2);
				// The Gemini API branch: the else of `if (this.apiClient.isVertexAI())`, or the whole body if there is none.
				int vertex = body.indexOf("isVertexAI()");
				String gemini = vertex >= 0 && body.indexOf("else {", vertex) >= 0 ? body.substring(body.indexOf("else {", vertex)) : body;
				Matcher path = GENAI_PATH.matcher(gemini);
				Matcher verb = GENAI_VERB.matcher(gemini);
				if (!path.find() || !verb.find()) {
					continue;
				}
				String name = method.group(1).replaceAll("Internal$", "");
				String resolved = genaiPath(cls, name, path.group(1).replaceAll("\\?.*$", ""), collection);
				if (resolved != null) {
					table.put(property + "." + name, new Endpoint(verb.group(1).toUpperCase(Locale.ROOT), resolved));
				}
			}
		}
		return table;
	}

	/** {@code {model}:countTokens} becomes {@code /v1beta/models/{model}:countTokens}, as the Discovery document writes it. */
	static String genaiPath(String cls, String method, String template, String collection) {
		if (template.startsWith("upload/") || template.contains("{api_version}")) {
			return null; // media uploads go to a separate upload URL, not an API method in the spec
		}
		String path = switch (template) {
			case "{models_url}" -> "models";
			case "{operationName}", "{resourceName}" -> "operations/{name}";
			default -> template;
		};
		if (cls.equals("Models") && (method.equals("update") || method.equals("delete")) && path.startsWith("{name}")) {
			path = "tunedModels/" + path; // the Gemini API updates and deletes tuned models
		}
		else if (path.startsWith("{name}")) {
			path = collection + "/" + path;
		}
		path = path.replace("{model}", "models/{model}").replace("{file_search_store_name}", "fileSearchStores/{name}");
		return "/v1beta/" + path;
	}
}

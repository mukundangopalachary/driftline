package com.driftline.scan.analysis;

import io.github.treesitter.jtreesitter.Node;
import io.github.treesitter.jtreesitter.Parser;
import io.github.treesitter.jtreesitter.Tree;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Finds vendor API usage in one TypeScript or JavaScript file (decisions/0026, 0027). Syntax only, within one file:
 *
 * <ol>
 * <li>Imports and requires of a vendor SDK give constructor names ({@code import Stripe from 'stripe'}).</li>
 * <li>Clients are what those constructors create: {@code const stripe = new Stripe(key)},
 * {@code require('stripe')(key)}, {@code this.openai = new OpenAI()}, class fields. Simple aliases follow:
 * {@code const customers = stripe.customers}, {@code const { customers } = stripe}.</li>
 * <li>Calls on a client are looked up in the vendor's generated method table:
 * {@code stripe.customers.create(...)} gives {@code POST /v1/customers}.</li>
 * <li>Vendor URLs in strings are matched against the vendor's spec paths:
 * {@code fetch('https://api.openai.com/v1/responses', {method: 'POST'})}.</li>
 * </ol>
 *
 * <li>Model names written as string literals ({@code 'gemini-2.5-flash'}) are recorded for vendors with a model
 * pattern, but only in files that use that vendor (a client or a vendor URL), so unrelated strings do not count
 * (decisions/0029).</li>
 *
 * Across files (RepoScanner, two passes): a file that exports a client ({@code export const openai = new OpenAI()})
 * or a function that returns one ({@code export const stripeInstance = () => stripeNew}) is recorded first; files
 * that import those names from the repo (relative paths or tsconfig aliases such as {@code @/lib/openai}) then
 * treat them as clients. Functions returning a client also work within one file. Deeper wrappers (functions that
 * call the vendor themselves) are still not followed (the false-negative risk in plan.md).
 */
public class FileAnalyzer {

	private static final Set<String> HTTP_VERBS = Set.of("get", "post", "put", "patch", "delete", "head", "options");

	private final TreeSitterLanguages languages;
	private final Map<String, VendorProfile> profiles;
	private final Map<String, SdkTable> tables;
	/** vendor -> normalised spec path -> spec path. A vendor without an entry keeps URL paths as written. */
	private final Map<String, Map<String, String>> specPaths;

	public FileAnalyzer(TreeSitterLanguages languages, List<VendorProfile> profiles, List<SdkTable> tables,
			Map<String, ? extends Iterable<String>> specPaths) {
		this.languages = languages;
		this.profiles = new LinkedHashMap<>();
		profiles.forEach(p -> this.profiles.put(p.vendor(), p));
		this.tables = new HashMap<>();
		tables.forEach(t -> this.tables.put(t.vendor(), t));
		this.specPaths = new HashMap<>();
		specPaths.forEach((vendor, paths) -> {
			Map<String, String> byNorm = new HashMap<>();
			paths.forEach(p -> byNorm.putIfAbsent(Paths.normalise(p), p));
			this.specPaths.put(vendor, byNorm);
		});
	}

	/** What a file exports that matters to the scan: a client, or a function that returns one. */
	public record Export(String vendor, boolean factory) {
	}

	/** Finds what an import from inside the repository refers to. Null for npm packages and unknown files. */
	public interface ModuleResolver {

		Map<String, Export> exportsOf(String fromFile, String specifier);
	}

	/** A client or alias: which vendor, and the call segments it already stands for. */
	private record Binding(String vendor, List<String> prefix) {
	}

	/** Per-file state. */
	private final class Scope {

		final String file;
		/** constructor or namespace name -> vendor */
		final Map<String, String> constructors = new HashMap<>();
		/** binding key ("stripe", "this.stripe") -> binding */
		final Map<String, Binding> bindings = new HashMap<>();
		/** function name -> vendor of the client it returns ({@code stripeInstance()}) */
		final Map<String, String> factories = new HashMap<>();
		final Map<String, UsageHit> hits = new LinkedHashMap<>();
		final ModuleResolver resolver;

		Scope(String file, ModuleResolver resolver) {
			this.file = file;
			this.resolver = resolver;
		}

		void hit(String vendor, Endpoint endpoint, Node at, String kind, String symbol) {
			int line = at.getStartPoint().row() + 1;
			int column = at.getStartPoint().column() + 1;
			hits.putIfAbsent(line + ":" + column + ":" + kind,
					new UsageHit(vendor, endpoint.method(), endpoint.path(), file, line, column, kind, symbol));
		}
	}

	public List<UsageHit> analyze(String file, String source) {
		return analyze(file, source, null);
	}

	public List<UsageHit> analyze(String file, String source, ModuleResolver resolver) {
		try (Parser parser = new Parser(languages.forFile(file))) {
			Optional<Tree> parsed = parser.parse(source);
			if (parsed.isEmpty()) {
				return List.of();
			}
			try (Tree tree = parsed.get()) {
				Scope scope = new Scope(file, resolver);
				List<Node> nodes = preorder(tree.getRootNode());
				bindAll(nodes, scope);
				nodes.forEach(n -> collectUsage(n, scope));
				collectModels(nodes, scope);
				String[] lines = source.split("\\R", -1);
				return scope.hits.values().stream().map(h -> h.withSnippet(snippet(lines, h.line()))).toList();
			}
		}
	}

	/** Pass 1 of a repository scan: the clients and client-returning functions this file exports. */
	public Map<String, Export> exports(String file, String source) {
		try (Parser parser = new Parser(languages.forFile(file))) {
			Optional<Tree> parsed = parser.parse(source);
			if (parsed.isEmpty()) {
				return Map.of();
			}
			try (Tree tree = parsed.get()) {
				Scope scope = new Scope(file, null);
				List<Node> nodes = preorder(tree.getRootNode());
				bindAll(nodes, scope);
				Map<String, Export> out = new HashMap<>();
				for (Node node : tree.getRootNode().getNamedChildren()) {
					if (!node.getType().equals("export_statement")) {
						continue;
					}
					Node value = field(node, "value").orElse(null);
					if (value != null && node.getText().startsWith("export default")) {
						exportName("default", value.getText(), value, scope, out);
					}
					for (Node child : node.getNamedChildren()) {
						switch (child.getType()) {
							case "lexical_declaration", "variable_declaration" -> {
								for (Node declarator : child.getNamedChildren()) {
									Node name = field(declarator, "name").orElse(null);
									if (name != null && name.getType().equals("identifier")) {
										exportName(name.getText(), name.getText(), null, scope, out);
									}
								}
							}
							case "function_declaration" -> field(child, "name")
								.ifPresent(name -> exportName(name.getText(), name.getText(), null, scope, out));
							case "export_clause" -> {
								for (Node spec : child.getNamedChildren()) {
									String local = field(spec, "name").map(Node::getText).orElse(null);
									String alias = field(spec, "alias").map(Node::getText).orElse(local);
									if (local != null) {
										exportName(alias, local, null, scope, out);
									}
								}
							}
							default -> {
							}
						}
					}
				}
				return out;
			}
		}
	}

	private static void exportName(String exported, String local, Node value, Scope scope, Map<String, Export> out) {
		Binding binding = scope.bindings.get(local);
		if (binding != null && binding.prefix().isEmpty()) {
			out.put(exported, new Export(binding.vendor(), false));
		}
		else if (scope.factories.containsKey(local)) {
			out.put(exported, new Export(scope.factories.get(local), true));
		}
	}

	/** Constructors, then clients, then functions returning clients, then clients those functions create. */
	private void bindAll(List<Node> nodes, Scope scope) {
		nodes.forEach(n -> collectConstructors(n, scope));
		nodes.forEach(n -> collectBindings(n, scope));
		nodes.forEach(n -> collectFactories(n, scope));
		if (!scope.factories.isEmpty()) {
			nodes.forEach(n -> collectBindings(n, scope));
		}
	}

	/** {@code const f = () => client}, {@code function f() { return cond ? a : b; }} where a and b are clients. */
	private void collectFactories(Node node, Scope scope) {
		Node function = null;
		String name = null;
		if (node.getType().equals("function_declaration")) {
			function = node;
			name = field(node, "name").map(Node::getText).orElse(null);
		}
		else if (node.getType().equals("variable_declarator")) {
			Node value = field(node, "value").orElse(null);
			if (value != null && (value.getType().equals("arrow_function") || value.getType().equals("function_expression")
					|| value.getType().equals("function"))) {
				function = value;
				name = field(node, "name").filter(n -> n.getType().equals("identifier")).map(Node::getText).orElse(null);
			}
		}
		if (function == null || name == null) {
			return;
		}
		String vendor = returnedClient(function, scope);
		if (vendor != null) {
			scope.factories.put(name, vendor);
		}
	}

	private String returnedClient(Node function, Scope scope) {
		Node body = field(function, "body").orElse(null);
		if (body == null) {
			return null;
		}
		List<Node> returned = new ArrayList<>();
		if (!body.getType().equals("statement_block")) {
			returned.add(body);
		}
		else {
			Deque<Node> stack = new ArrayDeque<>(body.getNamedChildren());
			while (!stack.isEmpty()) {
				Node n = stack.pop();
				if (n.getType().equals("return_statement")) {
					n.getNamedChildren().stream().findFirst().ifPresent(returned::add);
				}
				else if (!n.getType().contains("function") && !n.getType().equals("class_declaration")) {
					stack.addAll(n.getNamedChildren());
				}
			}
		}
		for (Node expression : returned) {
			String vendor = clientOf(expression, scope);
			if (vendor != null) {
				return vendor;
			}
		}
		return null;
	}

	/** The vendor of a client expression: a bound client, a newly created one, or either side of a ternary. */
	private String clientOf(Node expression, Scope scope) {
		switch (expression.getType()) {
			case "identifier": {
				Binding b = scope.bindings.get(expression.getText());
				return b != null && b.prefix().isEmpty() ? b.vendor() : null;
			}
			case "ternary_expression": {
				for (String part : List.of("consequence", "alternative")) {
					String vendor = field(expression, part).map(n -> clientOf(n, scope)).orElse(null);
					if (vendor != null) {
						return vendor;
					}
				}
				return null;
			}
			case "parenthesized_expression":
				return expression.getNamedChildren().isEmpty() ? null : clientOf(expression.getNamedChild(0).orElseThrow(), scope);
			default:
				return createdClient(expression, scope);
		}
	}

	private static List<Node> preorder(Node root) {
		List<Node> out = new ArrayList<>();
		Deque<Node> stack = new ArrayDeque<>();
		stack.push(root);
		while (!stack.isEmpty()) {
			Node node = stack.pop();
			out.add(node);
			List<Node> children = node.getNamedChildren();
			for (int i = children.size() - 1; i >= 0; i--) {
				stack.push(children.get(i));
			}
		}
		return out;
	}

	private static Optional<Node> field(Node node, String name) {
		return node.getChildByFieldName(name);
	}

	private static String stringValue(Node node) {
		String text = node.getText();
		if (text == null || text.length() < 2) {
			return null;
		}
		char quote = text.charAt(0);
		if ((quote == '\'' || quote == '"' || quote == '`') && text.charAt(text.length() - 1) == quote) {
			return text.substring(1, text.length() - 1);
		}
		return null;
	}

	private VendorProfile vendorForModule(String module) {
		for (VendorProfile profile : profiles.values()) {
			if (profile.modules().contains(module)) {
				return profile;
			}
		}
		return null;
	}

	// ---- 1. constructors from imports and requires --------------------------------------------------------------

	private void collectConstructors(Node node, Scope scope) {
		switch (node.getType()) {
			case "import_statement" -> importStatement(node, scope);
			case "variable_declarator" -> requireDeclarator(node, scope);
			default -> {
			}
		}
	}

	private void importStatement(Node node, Scope scope) {
		String source = field(node, "source").map(FileAnalyzer::stringValue).orElse(null);
		VendorProfile profile = source == null ? null : vendorForModule(source);
		if (profile == null) {
			if (source != null && scope.resolver != null) {
				importFromRepo(node, scope.resolver.exportsOf(scope.file, source), scope);
			}
			return;
		}
		for (Node child : node.getNamedChildren()) {
			if (!child.getType().equals("import_clause")) {
				continue;
			}
			for (Node part : child.getNamedChildren()) {
				switch (part.getType()) {
					case "identifier" -> {
						if (profile.constructors().contains("default")) {
							scope.constructors.put(part.getText(), profile.vendor());
						}
					}
					case "namespace_import" -> part.getNamedChildren().stream()
						.filter(n -> n.getType().equals("identifier"))
						.forEach(n -> scope.constructors.put(n.getText(), profile.vendor()));
					case "named_imports" -> {
						for (Node spec : part.getNamedChildren()) {
							if (!spec.getType().equals("import_specifier")) {
								continue;
							}
							String name = field(spec, "name").map(Node::getText).orElse(null);
							String local = field(spec, "alias").map(Node::getText).orElse(name);
							if (name != null && (profile.constructors().contains(name) || name.equals("default"))) {
								scope.constructors.put(local, profile.vendor());
							}
						}
					}
					default -> {
					}
				}
			}
		}
	}

	/** {@code import { openai } from "@/lib/openai"}: names another file of the repo exports as clients or factories. */
	private static void importFromRepo(Node node, Map<String, Export> exports, Scope scope) {
		if (exports == null || exports.isEmpty()) {
			return;
		}
		for (Node child : node.getNamedChildren()) {
			if (!child.getType().equals("import_clause")) {
				continue;
			}
			for (Node part : child.getNamedChildren()) {
				if (part.getType().equals("identifier")) {
					bindImport(exports.get("default"), part.getText(), scope);
				}
				else if (part.getType().equals("named_imports")) {
					for (Node spec : part.getNamedChildren()) {
						String name = field(spec, "name").map(Node::getText).orElse(null);
						String local = field(spec, "alias").map(Node::getText).orElse(name);
						if (name != null) {
							bindImport(exports.get(name), local, scope);
						}
					}
				}
			}
		}
	}

	private static void bindImport(Export export, String local, Scope scope) {
		if (export == null) {
			return;
		}
		if (export.factory()) {
			scope.factories.put(local, export.vendor());
		}
		else {
			scope.bindings.put(local, new Binding(export.vendor(), List.of()));
		}
	}

	/** {@code require('stripe')}, or null. */
	private VendorProfile requiredModule(Node node) {
		if (node == null || !node.getType().equals("call_expression")) {
			return null;
		}
		Node function = field(node, "function").orElse(null);
		if (function == null || !function.getType().equals("identifier") || !function.getText().equals("require")) {
			return null;
		}
		return field(node, "arguments").flatMap(a -> a.getNamedChildren().stream().findFirst())
			.map(FileAnalyzer::stringValue).map(this::vendorForModule).orElse(null);
	}

	private void requireDeclarator(Node node, Scope scope) {
		Node value = field(node, "value").orElse(null);
		Node name = field(node, "name").orElse(null);
		if (value == null || name == null) {
			return;
		}
		// const Stripe = require('stripe') / const { Octokit } = require('@octokit/rest') / .default
		Node target = value;
		if (value.getType().equals("member_expression")) {
			target = field(value, "object").orElse(value);
		}
		VendorProfile profile = requiredModule(target);
		if (profile == null) {
			return;
		}
		if (name.getType().equals("identifier")) {
			scope.constructors.put(name.getText(), profile.vendor());
		}
		else if (name.getType().equals("object_pattern")) {
			for (Node property : name.getNamedChildren()) {
				String exported = switch (property.getType()) {
					case "shorthand_property_identifier_pattern" -> property.getText();
					case "pair_pattern" -> field(property, "key").map(Node::getText).orElse(null);
					default -> null;
				};
				String local = property.getType().equals("pair_pattern")
					? field(property, "value").map(Node::getText).orElse(exported)
					: exported;
				if (exported != null && profile.constructors().contains(exported)) {
					scope.constructors.put(local, profile.vendor());
				}
			}
		}
	}

	// ---- 2. clients and aliases ---------------------------------------------------------------------------------

	/** The vendor whose client this expression creates, or null. */
	private String createdClient(Node value, Scope scope) {
		if (value == null) {
			return null;
		}
		switch (value.getType()) {
			case "await_expression", "parenthesized_expression", "as_expression", "non_null_expression":
				return value.getNamedChildren().isEmpty() ? null : createdClient(value.getNamedChild(0).orElse(null), scope);
			case "new_expression": {
				Node constructor = field(value, "constructor").orElse(null);
				return constructor == null ? null : constructorVendor(constructor, scope);
			}
			case "call_expression": {
				Node function = field(value, "function").orElse(null);
				if (function == null) {
					return null;
				}
				// Stripe(key) without new, or require('stripe')(key)
				VendorProfile required = requiredModule(function);
				if (required != null) {
					return required.vendor();
				}
				if (!function.getType().equals("identifier")) {
					return null;
				}
				String vendor = scope.constructors.get(function.getText());
				return vendor != null ? vendor : scope.factories.get(function.getText()); // stripeInstance(...)
			}
			default:
				return null;
		}
	}

	private String constructorVendor(Node constructor, Scope scope) {
		return switch (constructor.getType()) {
			case "identifier" -> scope.constructors.get(constructor.getText());
			// import * as sdk from 'openai'; new sdk.OpenAI()
			case "member_expression" -> field(constructor, "object").filter(o -> o.getType().equals("identifier"))
				.map(o -> scope.constructors.get(o.getText())).orElse(null);
			default -> null;
		};
	}

	private void collectBindings(Node node, Scope scope) {
		switch (node.getType()) {
			case "variable_declarator" -> bind(field(node, "name").orElse(null), field(node, "value").orElse(null), scope);
			case "assignment_expression" -> bind(field(node, "left").orElse(null), field(node, "right").orElse(null), scope);
			case "public_field_definition" -> field(node, "name").ifPresent(name -> {
				String vendor = createdClient(field(node, "value").orElse(null), scope);
				if (vendor != null) {
					scope.bindings.put("this." + name.getText(), new Binding(vendor, List.of()));
				}
			});
			default -> {
			}
		}
	}

	private void bind(Node name, Node value, Scope scope) {
		if (name == null || value == null) {
			return;
		}
		String vendor = createdClient(value, scope);
		if (vendor != null) {
			if (name.getType().equals("identifier") || name.getType().equals("member_expression")) {
				scope.bindings.put(name.getText(), new Binding(vendor, List.of()));
			}
			return;
		}
		// Aliases: const customers = stripe.customers / const { customers } = stripe
		Resolved resolved = resolveChain(value, scope);
		if (resolved == null) {
			return;
		}
		if (name.getType().equals("identifier")) {
			scope.bindings.put(name.getText(), new Binding(resolved.vendor(), resolved.segments()));
		}
		else if (name.getType().equals("object_pattern")) {
			for (Node property : name.getNamedChildren()) {
				if (property.getType().equals("shorthand_property_identifier_pattern")) {
					List<String> prefix = new ArrayList<>(resolved.segments());
					prefix.add(property.getText());
					scope.bindings.put(property.getText(), new Binding(resolved.vendor(), prefix));
				}
			}
		}
	}

	// ---- 3. calls and URLs --------------------------------------------------------------------------------------

	/** A member chain rooted at a client: the vendor and the call segments after the client. */
	private record Resolved(String vendor, List<String> segments) {
	}

	/** Resolves {@code stripe.customers.create}, {@code this.stripe.customers.create}, aliases. */
	private Resolved resolveChain(Node expression, Scope scope) {
		Deque<String> segments = new ArrayDeque<>();
		Node current = expression;
		while (current != null && current.getType().equals("member_expression")) {
			Node property = field(current, "property").orElse(null);
			if (property == null) {
				return null;
			}
			segments.addFirst(property.getText());
			current = field(current, "object").orElse(null);
			// A binding can be a member path itself (this.stripe): check before going further.
			if (current != null && current.getType().equals("member_expression") && scope.bindings.containsKey(current.getText())) {
				break;
			}
		}
		if (current == null) {
			return null;
		}
		Binding binding = null;
		String createdVendor = null;
		if (current.getType().equals("identifier") || current.getType().equals("member_expression")) {
			binding = scope.bindings.get(current.getText());
		}
		else {
			createdVendor = createdClient(current, scope); // new OpenAI().chat.completions.create()
		}
		if (binding == null && createdVendor == null) {
			return null;
		}
		List<String> all = new ArrayList<>(binding != null ? binding.prefix() : List.of());
		all.addAll(segments);
		return new Resolved(binding != null ? binding.vendor() : createdVendor, all);
	}

	private void collectUsage(Node node, Scope scope) {
		switch (node.getType()) {
			case "call_expression" -> sdkCall(node, scope);
			case "string", "template_string" -> urlLiteral(node, scope);
			default -> {
			}
		}
	}

	private void sdkCall(Node call, Scope scope) {
		Node function = field(call, "function").orElse(null);
		if (function == null || !function.getType().equals("member_expression")) {
			return;
		}
		Resolved resolved = resolveChain(function, scope);
		if (resolved == null || resolved.segments().isEmpty()) {
			return;
		}
		VendorProfile profile = profiles.get(resolved.vendor());
		SdkTable table = tables.get(resolved.vendor());
		if (profile == null || table == null) {
			return;
		}
		List<String> segments = resolved.segments();
		if (profile.stripPrefix() != null && segments.size() > 1 && segments.get(0).equals(profile.stripPrefix())) {
			segments = segments.subList(1, segments.size());
		}
		String key = String.join(".", segments);
		Endpoint endpoint = table.methods().get(key);
		if (endpoint == null) {
			return;
		}
		// Report the path as the spec writes it ({customer}, not the SDK's {id}) when the spec is known.
		Map<String, String> known = specPaths.get(resolved.vendor());
		if (known != null) {
			String specPath = known.get(Paths.normalise(endpoint.path()));
			if (specPath != null) {
				endpoint = new Endpoint(endpoint.method(), specPath);
			}
		}
		scope.hit(resolved.vendor(), endpoint, call, "sdk", resolved.vendor() + "." + key);
	}

	private void urlLiteral(Node literal, Scope scope) {
		String text = stringValue(literal);
		if (text == null) {
			return;
		}
		for (VendorProfile profile : profiles.values()) {
			int at = text.indexOf("://" + profile.host());
			if (at < 0) {
				continue;
			}
			String path = text.substring(at + 3 + profile.host().length());
			int end = indexOfAny(path, "?#\"'` ");
			if (end >= 0) {
				path = path.substring(0, end);
			}
			if (profile.basePath() != null && !profile.basePath().isEmpty()) {
				if (!path.startsWith(profile.basePath())) {
					continue;
				}
				path = path.substring(profile.basePath().length());
			}
			if (path.isEmpty() || !path.startsWith("/")) {
				continue;
			}
			String specPath = path;
			Map<String, String> known = specPaths.get(profile.vendor());
			if (known != null) {
				specPath = known.get(Paths.normalise(path));
				if (specPath == null) {
					continue; // a vendor URL that is not an API operation (docs links, dashboards)
				}
			}
			scope.hit(profile.vendor(), new Endpoint(httpMethodFor(literal), specPath), literal, "url", SecretMasker.url(text));
			return;
		}
	}

	/** Model names as string literals, for vendors this file uses. */
	private void collectModels(List<Node> nodes, Scope scope) {
		Set<String> used = new java.util.HashSet<>(scope.constructors.values());
		scope.hits.values().forEach(h -> used.add(h.vendor()));
		for (String vendor : used) {
			VendorProfile profile = profiles.get(vendor);
			if (profile == null || profile.modelPattern() == null) {
				continue;
			}
			java.util.regex.Pattern pattern = java.util.regex.Pattern.compile(profile.modelPattern());
			for (Node node : nodes) {
				if (!node.getType().equals("string") && !node.getType().equals("template_string")) {
					continue;
				}
				String value = stringValue(node);
				if (value == null || value.contains("${") || !pattern.matcher(value).matches()) {
					continue;
				}
				String model = value.startsWith("models/") ? value.substring("models/".length()) : value;
				int line = node.getStartPoint().row() + 1;
				int column = node.getStartPoint().column() + 1;
				scope.hits.putIfAbsent(line + ":" + column + ":model", new UsageHit(vendor, null, null, scope.file, line,
						column, "model", model, model, null));
			}
		}
	}

	static final int SNIPPET_CONTEXT = 1;
	static final int SNIPPET_LINE_MAX = 200;

	/** The line and one on each side, each cut to 200 characters, secrets masked (decisions/0031). */
	static String snippet(String[] lines, int line) {
		StringBuilder out = new StringBuilder();
		for (int i = Math.max(1, line - SNIPPET_CONTEXT); i <= Math.min(lines.length, line + SNIPPET_CONTEXT); i++) {
			String text = lines[i - 1];
			if (text.length() > SNIPPET_LINE_MAX) {
				text = text.substring(0, SNIPPET_LINE_MAX) + "…";
			}
			out.append(out.isEmpty() ? "" : "\n").append(text);
		}
		return SecretMasker.mask(out.toString());
	}

	private static int indexOfAny(String text, String chars) {
		for (int i = 0; i < text.length(); i++) {
			if (chars.indexOf(text.charAt(i)) >= 0) {
				return i;
			}
		}
		return -1;
	}

	/**
	 * The HTTP method of the call the URL is passed to: {@code fetch(url)} is GET unless its options say otherwise,
	 * {@code axios.post(url)} and similar clients name it. Null when the code does not say.
	 */
	private static String httpMethodFor(Node literal) {
		Node arguments = literal.getParent().orElse(null);
		if (arguments == null || !arguments.getType().equals("arguments")) {
			return null;
		}
		Node call = arguments.getParent().orElse(null);
		Node function = call == null ? null : field(call, "function").orElse(null);
		if (function == null) {
			return null;
		}
		if (function.getType().equals("member_expression")) {
			String verb = field(function, "property").map(Node::getText).map(s -> s.toLowerCase(Locale.ROOT)).orElse("");
			return HTTP_VERBS.contains(verb) ? verb.toUpperCase(Locale.ROOT) : null;
		}
		if (function.getType().equals("identifier") && function.getText().equals("fetch")) {
			List<Node> args = arguments.getNamedChildren();
			if (args.size() > 1 && args.get(1).getType().equals("object")) {
				for (Node pair : args.get(1).getNamedChildren()) {
					if (pair.getType().equals("pair")
							&& field(pair, "key").map(Node::getText).map(k -> k.replace("'", "").replace("\"", ""))
								.filter("method"::equals).isPresent()) {
						String value = field(pair, "value").map(FileAnalyzer::stringValue).orElse(null);
						return value == null ? null : value.toUpperCase(Locale.ROOT);
					}
				}
			}
			return "GET";
		}
		return null;
	}
}

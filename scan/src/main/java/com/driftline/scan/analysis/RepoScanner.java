package com.driftline.scan.analysis;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Walks an unpacked repository and runs the file analyzer on its TypeScript and JavaScript files, within the limits
 * of decisions/0026. Reads files only: nothing from the repository is ever run. Symlinks are never followed.
 */
public class RepoScanner {

	public record Limits(int maxFiles, long maxFileBytes, Duration maxTime) {

		/** decisions/0026: 50,000 files, 10 minutes. Single files over 1 MB are skipped (generated or bundled code). */
		public static final Limits DEFAULT = new Limits(50_000, 1_000_000, Duration.ofMinutes(10));
	}

	/**
	 * @param truncated why the scan stopped early ({@code max_files}, {@code max_time}), or null when it read
	 * everything
	 */
	public record Result(List<UsageHit> hits, int filesScanned, int filesSkipped, String truncated) {
	}

	public static final Set<String> SKIPPED_DIRECTORIES = Set.of("node_modules", "dist", "build", "out", ".next", ".nuxt",
			"coverage", "vendor", ".git", ".turbo", ".cache", "bower_components");
	static final List<String> EXTENSIONS = List.of(".ts", ".tsx", ".js", ".jsx", ".mjs", ".cjs", ".mts", ".cts");

	private final FileAnalyzer analyzer;
	private final Limits limits;

	public RepoScanner(FileAnalyzer analyzer, Limits limits) {
		this.analyzer = analyzer;
		this.limits = limits;
	}

	public static boolean wanted(String name) {
		if (name.endsWith(".d.ts") || name.endsWith(".d.mts") || name.endsWith(".d.cts") || name.contains(".min.")) {
			return false;
		}
		return EXTENSIONS.stream().anyMatch(name::endsWith);
	}

	public Result scan(Path root) throws IOException {
		Instant deadline = Instant.now().plus(limits.maxTime());
		List<Path> files = new ArrayList<>();
		Files.walkFileTree(root, new SimpleFileVisitor<>() {
			@Override
			public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
				return !dir.equals(root) && SKIPPED_DIRECTORIES.contains(dir.getFileName().toString())
					? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
				if (attrs.isRegularFile() && !attrs.isSymbolicLink() && wanted(file.getFileName().toString())) {
					files.add(file);
				}
				return FileVisitResult.CONTINUE;
			}
		});
		// Sorted, so the same commit always gives the same hits in the same order (plan.md exit criterion).
		files.sort(Comparator.comparing(p -> root.relativize(p).toString()));

		// Pass 1: which files export a client or a function returning one, so imports of them count in pass 2.
		Map<String, Map<String, FileAnalyzer.Export>> exports = RepoModules.newIndex();
		int indexed = 0;
		for (Path file : files) {
			if (indexed++ >= limits.maxFiles() || Instant.now().isAfter(deadline)) {
				break;
			}
			String source = read(file);
			if (source == null) {
				continue;
			}
			Map<String, FileAnalyzer.Export> fileExports = analyzer.exports(relative(root, file), source);
			if (!fileExports.isEmpty()) {
				exports.put(relative(root, file), fileExports);
			}
		}
		RepoModules modules = RepoModules.of(root, exports);

		List<UsageHit> hits = new ArrayList<>();
		int scanned = 0;
		int skipped = 0;
		String truncated = null;
		for (Path file : files) {
			if (scanned >= limits.maxFiles()) {
				truncated = "max_files";
				break;
			}
			if (Instant.now().isAfter(deadline)) {
				truncated = "max_time";
				break;
			}
			String source = read(file);
			if (source == null) {
				skipped++;
				continue;
			}
			scanned++;
			hits.addAll(analyzer.analyze(relative(root, file), source, modules.isEmpty() ? null : modules));
		}
		return new Result(hits, scanned, skipped, truncated);
	}

	private static String relative(Path root, Path file) {
		return root.relativize(file).toString().replace('\\', '/');
	}

	/** The file as text, or null when it is too big, binary, or minified. */
	private String read(Path file) throws IOException {
		if (Files.size(file) > limits.maxFileBytes()) {
			return null;
		}
		byte[] bytes;
		try (InputStream in = Files.newInputStream(file)) {
			bytes = in.readAllBytes();
		}
		for (int i = 0; i < Math.min(bytes.length, 8192); i++) {
			if (bytes[i] == 0) {
				return null;
			}
		}
		String text = new String(bytes, StandardCharsets.UTF_8);
		long lines = text.lines().count();
		if (lines > 0 && text.length() / lines > 500) {
			return null; // minified or bundled without a .min name
		}
		return text;
	}
}

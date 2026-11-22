package com.driftline.scan.analysis;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RepoScannerTests {

	@TempDir Path repo;

	private static final String CALL = "import Stripe from 'stripe';\nconst s = new Stripe('k');\ns.customers.create();\n";

	private static FileAnalyzer analyzer() {
		return new FileAnalyzer(TreeSitterLanguages.fromSystemProperty(), SdkCatalog.load("sdk").profiles(),
				List.of(FileAnalyzerTests.STRIPE), Map.of());
	}

	private void write(String path, String content) throws Exception {
		Path file = repo.resolve(path);
		Files.createDirectories(file.getParent());
		Files.writeString(file, content);
	}

	@Test
	void readsSourceFilesAndSkipsDependenciesBuildOutputTypesMinifiedAndBinary() throws Exception {
		write("src/b.ts", CALL);
		write("src/a.js", CALL);
		write("node_modules/stripe/index.js", CALL);
		write("dist/bundle.js", CALL);
		write("types/stripe.d.ts", CALL);
		write("public/app.min.js", CALL);
		write("src/one-line.js", "x".repeat(2000) + CALL.replace("\n", ";"));
		write("src/blob.js", "\0\0binary" + CALL);
		write("README.md", CALL);
		Files.createSymbolicLink(repo.resolve("src/link.ts"), repo.resolve("node_modules/stripe/index.js"));

		var result = new RepoScanner(analyzer(), RepoScanner.Limits.DEFAULT).scan(repo);
		assertThat(result.hits()).extracting(UsageHit::file).containsExactly("src/a.js", "src/b.ts");
		assertThat(result.filesScanned()).isEqualTo(2);
		assertThat(result.filesSkipped()).isEqualTo(2); // the one-line file and the binary
		assertThat(result.truncated()).isNull();
	}

	@Test
	void theSameRepoScannedTwiceGivesTheSameHits() throws Exception {
		for (int i = 0; i < 20; i++) {
			write("src/f" + i + ".ts", CALL);
		}
		var scanner = new RepoScanner(analyzer(), RepoScanner.Limits.DEFAULT);
		assertThat(scanner.scan(repo).hits()).isEqualTo(scanner.scan(repo).hits());
	}

	@Test
	void stopsAtTheFileLimit() throws Exception {
		for (int i = 0; i < 5; i++) {
			write("src/f" + i + ".ts", CALL);
		}
		var result = new RepoScanner(analyzer(), new RepoScanner.Limits(3, 1_000_000, Duration.ofMinutes(1))).scan(repo);
		assertThat(result.filesScanned()).isEqualTo(3);
		assertThat(result.truncated()).isEqualTo("max_files");
	}
}

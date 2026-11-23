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

	/** Shapes from a real repo (mfts/papermark, 2026-11-23): a shared client and a function returning a client. */
	@Test
	void clientsCreatedInOneFileAndUsedInOthersAreFollowed() throws Exception {
		write("tsconfig.json", """
				{
				  // comments and trailing commas are allowed in tsconfig
				  "compilerOptions": { "paths": { "@/*": ["./*"], }, },
				}""");
		write("lib/openai.ts", "import OpenAI from 'openai';\nexport const openai = new OpenAI({ apiKey: 'k' });\n");
		write("ee/stripe/index.ts", """
				import Stripe from "stripe";
				const stripeOld = new Stripe("a");
				const stripeNew = new Stripe("b");
				export const stripeInstance = (old: boolean = false) => {
				  return old ? stripeOld : stripeNew;
				};
				export async function cancel(id: string) {
				  const stripe = stripeInstance();
				  return stripe.customers.retrieve(id);
				}
				""");
		write("app/ai.ts", "import { openai } from '@/lib/openai';\nexport const m = () => openai.models.list();\n");
		write("app/billing/route.ts", """
				import { stripeInstance } from "../../ee/stripe";
				export async function POST() {
				  const stripeClient = stripeInstance(true);
				  await stripeClient.customers.create({});
				}
				""");
		write("app/other.ts", "import { openai } from '@ai-sdk/openai';\nopenai.models.list();\n");

		var analyzer = new FileAnalyzer(TreeSitterLanguages.fromSystemProperty(), SdkCatalog.load("sdk").profiles(),
				List.of(FileAnalyzerTests.STRIPE, FileAnalyzerTests.OPENAI), Map.of());
		var result = new RepoScanner(analyzer, RepoScanner.Limits.DEFAULT).scan(repo);
		assertThat(result.hits()).extracting(h -> h.file() + ":" + h.line() + " " + h.httpMethod() + " " + h.path())
			.containsExactlyInAnyOrder(
					"app/ai.ts:2 GET /models",
					"app/billing/route.ts:4 POST /v1/customers",
					"ee/stripe/index.ts:9 GET /v1/customers/{customer}");
	}
}

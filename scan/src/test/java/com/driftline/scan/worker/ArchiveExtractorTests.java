package com.driftline.scan.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ArchiveExtractorTests {

	@TempDir Path dir;

	@Test
	void writesOnlySourceFilesInsideTheTargetAndScansInsideTheTopFolder() throws Exception {
		Map<String, String> files = new LinkedHashMap<>();
		files.put("acme-shop-abc123/src/app.ts", "code");
		files.put("acme-shop-abc123/src/view.tsx", "code");
		files.put("acme-shop-abc123/README.md", "docs");
		files.put("acme-shop-abc123/node_modules/stripe/index.js", "dep");
		files.put("acme-shop-abc123/src/types.d.ts", "types");
		files.put("acme-shop-abc123/../../evil.ts", "escape");
		files.put("acme-shop-abc123/src/link.ts", "SYMLINK:/etc/passwd");
		Path archive = dir.resolve("a.tar.gz");
		Archives.write(archive, files);

		var result = ArchiveExtractor.extract(archive, dir.resolve("out"), 1_000_000, 10_000_000);
		assertThat(result.root().getFileName().toString()).isEqualTo("acme-shop-abc123");
		assertThat(result.filesWritten()).isEqualTo(2);
		assertThat(Files.exists(result.root().resolve("src/app.ts"))).isTrue();
		assertThat(Files.exists(result.root().resolve("src/link.ts"))).isFalse();
		assertThat(Files.exists(dir.resolve("evil.ts"))).isFalse();
		try (var all = Files.walk(dir.resolve("out"))) {
			assertThat(all.filter(Files::isRegularFile).count()).isEqualTo(2);
		}
	}

	@Test
	void absoluteNamesStayInsideTheTarget() throws Exception {
		Path archive = dir.resolve("abs.tar.gz");
		Archives.write(archive, Map.of("/etc/evil.ts", "absolute"));
		var result = ArchiveExtractor.extract(archive, dir.resolve("out"), 1_000_000, 10_000_000);
		assertThat(result.filesWritten()).isEqualTo(1);
		assertThat(Files.exists(dir.resolve("out/etc/evil.ts"))).isTrue();
		assertThat(Files.exists(Path.of("/etc/evil.ts"))).isFalse();
	}

	@Test
	void stopsAtTheTotalSizeLimit() throws IOException {
		Map<String, String> files = new LinkedHashMap<>();
		for (int i = 0; i < 10; i++) {
			files.put("r/src/f" + i + ".ts", "x".repeat(1000));
		}
		Path archive = dir.resolve("big.tar.gz");
		Archives.write(archive, files);
		assertThatThrownBy(() -> ArchiveExtractor.extract(archive, dir.resolve("out"), 1_000_000, 5_000))
			.isInstanceOf(IOException.class).hasMessageContaining("more than 5000 bytes");
	}
}

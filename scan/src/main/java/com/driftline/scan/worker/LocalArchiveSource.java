package com.driftline.scan.worker;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Archives from a local folder, laid out as {@code OWNER/NAME/SHA.tar.gz}. For development and tests until the
 * GitHub App connection exists (Stage 4 step 4).
 */
public class LocalArchiveSource implements ArchiveSource {

	private final Path root;

	public LocalArchiveSource(Path root) {
		this.root = root;
	}

	@Override
	public void fetch(Repository repository, String commitSha, Path target, long maxBytes) throws IOException {
		Path archive = root.resolve(repository.owner()).resolve(repository.name()).resolve(commitSha + ".tar.gz").normalize();
		if (!archive.startsWith(root)) {
			throw new IOException("archive path escapes the archive folder");
		}
		if (!Files.isRegularFile(archive)) {
			throw new NoSuchFileException(archive.toString());
		}
		if (Files.size(archive) > maxBytes) {
			throw new IOException("archive is larger than " + maxBytes + " bytes");
		}
		Files.copy(archive, target, StandardCopyOption.REPLACE_EXISTING);
	}
}

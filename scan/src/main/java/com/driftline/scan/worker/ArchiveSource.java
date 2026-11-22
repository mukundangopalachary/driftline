package com.driftline.scan.worker;

import java.io.IOException;
import java.nio.file.Path;

/** Where a commit's source archive (.tar.gz) comes from. GitHub's tarball API in production (decisions/0026). */
public interface ArchiveSource {

	/** Downloads or copies the archive into {@code target}, refusing more than {@code maxBytes}. */
	void fetch(Repository repository, String commitSha, Path target, long maxBytes) throws IOException;

	record Repository(String provider, String owner, String name, Long installationId) {
	}
}

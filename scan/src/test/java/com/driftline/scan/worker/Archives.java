package com.driftline.scan.worker;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;

/** Builds .tar.gz test archives laid out like GitHub's tarball API (one OWNER-NAME-SHA/ folder). */
final class Archives {

	private Archives() {
	}

	static void write(Path archive, Map<String, String> files) throws IOException {
		Files.createDirectories(archive.getParent());
		try (OutputStream out = Files.newOutputStream(archive);
				TarArchiveOutputStream tar = new TarArchiveOutputStream(new GzipCompressorOutputStream(out))) {
			tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
			for (var file : files.entrySet()) {
				if (file.getValue().startsWith("SYMLINK:")) {
					TarArchiveEntry link = new TarArchiveEntry(file.getKey(), TarArchiveEntry.LF_SYMLINK);
					link.setLinkName(file.getValue().substring("SYMLINK:".length()));
					tar.putArchiveEntry(link);
					tar.closeArchiveEntry();
					continue;
				}
				byte[] content = file.getValue().getBytes(StandardCharsets.UTF_8);
				TarArchiveEntry entry = new TarArchiveEntry(file.getKey());
				entry.setSize(content.length);
				tar.putArchiveEntry(entry);
				tar.write(content);
				tar.closeArchiveEntry();
			}
		}
	}
}

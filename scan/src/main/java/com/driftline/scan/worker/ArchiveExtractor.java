package com.driftline.scan.worker;

import com.driftline.scan.analysis.RepoScanner;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;

/**
 * Unpacks an untrusted .tar.gz (decisions/0026). Only regular files the scanner would read are written: no
 * symlinks or hard links, nothing outside the target folder (absolute names lose their leading slash in
 * commons-compress, so they land inside it), no dependency or build folders, nothing over the
 * per-file limit, and at most {@code maxExtractedBytes} in total (archive bombs).
 */
public final class ArchiveExtractor {

	public record Result(Path root, int filesWritten, int entriesSkipped) {
	}

	private ArchiveExtractor() {
	}

	public static Result extract(Path archive, Path target, long maxFileBytes, long maxExtractedBytes)
			throws IOException {
		Files.createDirectories(target);
		Path base = target.toRealPath();
		long written = 0;
		int files = 0;
		int skipped = 0;
		try (InputStream raw = new BufferedInputStream(Files.newInputStream(archive));
				TarArchiveInputStream tar = new TarArchiveInputStream(new GzipCompressorInputStream(raw))) {
			TarArchiveEntry entry;
			while ((entry = tar.getNextEntry()) != null) {
				if (!entry.isFile() || entry.isSymbolicLink() || entry.isLink()) {
					skipped++;
					continue;
				}
				String name = entry.getName().replace('\\', '/');
				Path out = base.resolve(name).normalize();
				if (!out.startsWith(base) || name.startsWith("/") || !wanted(name) || entry.getSize() > maxFileBytes) {
					skipped++;
					continue;
				}
				if (written + entry.getSize() > maxExtractedBytes) {
					throw new IOException("archive unpacks to more than " + maxExtractedBytes + " bytes of source");
				}
				Files.createDirectories(out.getParent());
				try (OutputStream os = Files.newOutputStream(out)) {
					written += copyAtMost(tar, os, maxFileBytes);
				}
				files++;
			}
		}
		return new Result(singleTopFolder(base), files, skipped);
	}

	private static boolean wanted(String name) {
		String[] parts = name.split("/");
		for (int i = 0; i < parts.length - 1; i++) {
			if (RepoScanner.SKIPPED_DIRECTORIES.contains(parts[i])) {
				return false;
			}
		}
		return RepoScanner.wanted(parts[parts.length - 1]);
	}

	/** The declared size can lie, so the copy stops at the limit regardless. */
	private static long copyAtMost(InputStream in, OutputStream out, long limit) throws IOException {
		byte[] buffer = new byte[64 * 1024];
		long total = 0;
		int n;
		while ((n = in.read(buffer)) > 0) {
			total += n;
			if (total > limit) {
				throw new IOException("an archive entry is larger than it declares");
			}
			out.write(buffer, 0, n);
		}
		return total;
	}

	/** GitHub tarballs hold one folder, {@code OWNER-NAME-SHA/}. Scan inside it so paths read like the repo. */
	private static Path singleTopFolder(Path base) throws IOException {
		try (var children = Files.list(base)) {
			var list = children.toList();
			return list.size() == 1 && Files.isDirectory(list.get(0)) ? list.get(0) : base;
		}
	}
}

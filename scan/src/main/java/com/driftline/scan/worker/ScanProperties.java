package com.driftline.scan.worker;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings under {@code driftline.scan} (decisions/0026).
 *
 * @param maxRetries retries after the first attempt (0026: 3)
 * @param retryDelays wait before each retry, increasing
 * @param maxArchiveBytes the downloaded archive (0026: 200 MB)
 * @param maxExtractedBytes what may be written to disk from one archive, against archive bombs
 * @param maxFiles files read (0026: 50,000)
 * @param maxTime per scan (0026: 10 minutes)
 * @param archiveDir where {@link LocalArchiveSource} finds archives (development and tests)
 * @param workDir where archives are unpacked; each scan gets its own folder, deleted afterwards
 */
@ConfigurationProperties("driftline.scan")
public record ScanProperties(int maxRetries, List<Duration> retryDelays, long maxArchiveBytes, long maxExtractedBytes,
		int maxFiles, Duration maxTime, Path archiveDir, Path workDir) {
}

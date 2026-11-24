package com.driftline.scan.worker;

import com.driftline.scan.analysis.FileAnalyzer;
import com.driftline.scan.analysis.RepoScanner;
import com.driftline.scan.analysis.SdkCatalog;
import com.driftline.scan.analysis.TreeSitterLanguages;
import com.rabbitmq.client.Channel;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.UUID;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

/**
 * Pulls scan jobs one at a time (decisions/0026): download the commit's archive, unpack it safely, scan, save the
 * usage, and only then ack. If the worker dies before the ack, RabbitMQ hands the job to the next worker.
 *
 * Failures are retried {@code maxRetries} times through the delayed retry queues, then the job goes to scan.dead
 * and the scan is marked failed. Every start counts as an attempt, so a job that keeps killing workers also stops.
 */
@Component
public class ScanWorker {

	private static final Logger log = LoggerFactory.getLogger(ScanWorker.class);

	private final ScanStore store;
	private final ArchiveSource archives;
	private final VendorSpecs specs;
	private final TreeSitterLanguages languages;
	private final SdkCatalog catalog;
	private final RabbitTemplate rabbit;
	private final ScanProperties props;

	public ScanWorker(ScanStore store, ArchiveSource archives, VendorSpecs specs, TreeSitterLanguages languages,
			SdkCatalog catalog, RabbitTemplate rabbit, ScanProperties props) {
		this.store = store;
		this.archives = archives;
		this.specs = specs;
		this.languages = languages;
		this.catalog = catalog;
		this.rabbit = rabbit;
		this.props = props;
	}

	@RabbitListener(queues = QueueConfig.JOBS, ackMode = "MANUAL")
	public void onJob(Message message, Channel channel) throws IOException {
		long tag = message.getMessageProperties().getDeliveryTag();
		String body = new String(message.getBody(), StandardCharsets.UTF_8).trim();
		UUID scanId;
		try {
			scanId = UUID.fromString(body);
		}
		catch (IllegalArgumentException ex) {
			log.warn("not a scan id, sent to {}: {}", QueueConfig.DEAD, body);
			rabbit.convertAndSend(QueueConfig.EXCHANGE, QueueConfig.DEAD_KEY, body);
			channel.basicAck(tag, false);
			return;
		}
		process(scanId);
		channel.basicAck(tag, false);
	}

	void process(UUID scanId) {
		ScanStore.Job job = store.start(scanId).orElse(null);
		if (job == null) {
			log.info("scan {} is unknown or already finished, nothing to do", scanId);
			return;
		}
		int maxAttempts = props.maxRetries() + 1;
		if (job.attempts() > maxAttempts) {
			fail(scanId, "gave up after " + maxAttempts + " attempts (a worker stopped during the scan each time)");
			return;
		}
		try {
			RepoScanner.Result result = scan(job);
			int stored = store.succeed(scanId, result, specs.get().vendorIds());
			store.audit(scanId, "scan.finished", "{\"files_scanned\":" + result.filesScanned() + ",\"usages\":" + stored
					+ ",\"attempts\":" + job.attempts() + "}");
			log.info("scan {} of {}/{}@{}: {} files, {} usages{}", scanId, job.repository().owner(),
					job.repository().name(), job.commitSha().substring(0, 7), result.filesScanned(), stored,
					result.truncated() == null ? "" : " (stopped early: " + result.truncated() + ")");
		}
		catch (Exception ex) {
			String error = ex.getClass().getSimpleName() + ": " + ex.getMessage();
			if (job.attempts() <= props.maxRetries() && job.attempts() <= props.retryDelays().size()) {
				store.retrying(scanId, error);
				rabbit.convertAndSend(QueueConfig.EXCHANGE, QueueConfig.retryKey(job.attempts()), scanId.toString());
				log.warn("scan {} attempt {} failed, retrying in {}: {}", scanId, job.attempts(),
						props.retryDelays().get(job.attempts() - 1), error);
			}
			else {
				fail(scanId, error);
			}
		}
	}

	private void fail(UUID scanId, String error) {
		store.fail(scanId, error);
		store.audit(scanId, "scan.failed", "{}");
		rabbit.convertAndSend(QueueConfig.EXCHANGE, QueueConfig.DEAD_KEY, scanId.toString());
		log.error("scan {} failed for good, sent to {}: {}", scanId, QueueConfig.DEAD, error);
	}

	private RepoScanner.Result scan(ScanStore.Job job) throws IOException {
		Files.createDirectories(props.workDir());
		Path work = Files.createTempDirectory(props.workDir(), "scan-");
		try {
			Path archive = work.resolve("source.tar.gz");
			archives.fetch(job.repository(), job.commitSha(), archive, props.maxArchiveBytes());
			if (job.repository().installationId() != null) { // a download from GitHub, not a local test archive
				store.audit(job.scanId(), "archive.downloaded", "{\"bytes\":" + Files.size(archive) + "}");
			}
			RepoScanner.Limits limits = new RepoScanner.Limits(props.maxFiles(), RepoScanner.Limits.DEFAULT.maxFileBytes(),
					props.maxTime());
			ArchiveExtractor.Result unpacked = ArchiveExtractor.extract(archive, work.resolve("src"),
					limits.maxFileBytes(), props.maxExtractedBytes());
			Files.delete(archive);
			VendorSpecs.Snapshot snapshot = specs.get();
			FileAnalyzer analyzer = new FileAnalyzer(languages, catalog.profiles(), catalog.tables(), snapshot.specPaths());
			return new RepoScanner(analyzer, limits).scan(unpacked.root());
		}
		finally {
			deleteTree(work);
		}
	}

	private static void deleteTree(Path dir) {
		try (Stream<Path> paths = Files.walk(dir)) {
			paths.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
		}
		catch (IOException ex) {
			log.warn("could not delete {}: {}", dir, ex.getMessage());
		}
	}
}

package com.driftline.scan.worker;

import static org.assertj.core.api.Assertions.assertThat;

import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest
@Import(Infrastructure.class)
class ScanWorkerTests {

	@Autowired JdbcTemplate jdbc;
	@Autowired ScanJobs jobs;
	@Autowired ScanStore store;
	@Autowired RabbitTemplate rabbit;
	@Autowired AmqpAdmin admin;
	@Autowired RabbitListenerEndpointRegistry listeners;
	@Autowired VendorSpecs specs;
	@Autowired com.driftline.scan.analysis.TreeSitterLanguages languages;
	@Autowired com.driftline.scan.analysis.SdkCatalog catalog;
	@Autowired ScanProperties props;

	static final String APP = """
			import Stripe from 'stripe';
			import OpenAI from 'openai';
			const stripe = new Stripe(process.env.KEY!);
			const ai = new OpenAI();
			export async function run(id: string) {
			  await stripe.subscriptions.update(id, {});
			  return ai.responses.create({ model: 'gpt-5', input: 'hi' });
			}
			""";

	private record Repo(UUID id, String owner, String name) {
	}

	private Repo repo() {
		long n = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
		UUID user = jdbc.queryForObject("insert into users (github_id, github_login) values (?, ?) returning id",
				UUID.class, n, "u" + n);
		UUID project = jdbc.queryForObject("insert into projects (user_id, name) values (?, 'p') returning id",
				UUID.class, user);
		String name = "shop" + n;
		UUID repo = jdbc.queryForObject(
				"insert into repositories (project_id, owner, name) values (?, 'acme', ?) returning id", UUID.class,
				project, name);
		return new Repo(repo, "acme", name);
	}

	private static String sha() {
		StringBuilder s = new StringBuilder();
		for (int i = 0; i < 40; i++) {
			s.append(Character.forDigit(ThreadLocalRandom.current().nextInt(16), 16));
		}
		return s.toString();
	}

	private void archive(Repo repo, String sha, Map<String, String> files) throws Exception {
		Map<String, String> prefixed = new LinkedHashMap<>();
		files.forEach((path, content) -> prefixed.put(repo.owner() + "-" + repo.name() + "-" + sha.substring(0, 7) + "/" + path, content));
		Archives.write(Infrastructure.ARCHIVES.resolve(repo.owner()).resolve(repo.name()).resolve(sha + ".tar.gz"), prefixed);
	}

	private String status(UUID scanId) {
		return jdbc.queryForObject("select status || ':' || attempts from scans where id = ?", String.class, scanId);
	}

	private String awaitFinished(UUID scanId) throws InterruptedException {
		Instant until = Instant.now().plus(Duration.ofSeconds(30));
		while (Instant.now().isBefore(until)) {
			String s = status(scanId);
			if (s.startsWith("succeeded") || s.startsWith("failed")) {
				return s;
			}
			Thread.sleep(100);
		}
		return status(scanId);
	}

	@Test
	void aQueuedScanStoresUsageWithFileAndLineInTheSpecsSpelling() throws Exception {
		// A stored Stripe spec, as the collector keeps it, so paths use the spec's parameter names.
		UUID stripe = jdbc.queryForObject("select id from vendors where slug = 'stripe'", UUID.class);
		UUID source = jdbc.queryForObject("""
				insert into sources (source_key, vendor_id, kind, url) values (?, ?, 'openapi_spec', 'https://x.test')
				returning id""", UUID.class, "stripe-test-" + UUID.randomUUID(), stripe);
		ByteArrayOutputStream gz = new ByteArrayOutputStream();
		try (GZIPOutputStream out = new GZIPOutputStream(gz)) {
			out.write("{\"openapi\":\"3.0.0\",\"paths\":{\"/v1/subscriptions/{subscription_exposed_id}\":{\"post\":{}}}}"
				.getBytes(StandardCharsets.UTF_8));
		}
		jdbc.update("""
				insert into source_snapshots (source_id, fetched_at, content_sha256, size_bytes, content_gzip)
				values (?, now(), ?, 1, ?)""", source, UUID.randomUUID().toString(), gz.toByteArray());

		Repo repo = repo();
		String sha = sha();
		archive(repo, sha, Map.of("src/billing.ts", APP, "node_modules/openai/index.js", APP));

		var queued = jobs.enqueue(repo.id(), sha);
		assertThat(queued.created()).isTrue();
		assertThat(awaitFinished(queued.scanId())).isEqualTo("succeeded:1");

		List<String> usage = jdbc.query("""
				select v.slug, f.http_method, f.path, f.file, f.line, f.kind from found_usage f
				join vendors v on v.id = f.vendor_id where f.scan_id = ? order by f.line""",
				(rs, i) -> rs.getString(1) + " " + rs.getString(2) + " " + rs.getString(3) + " " + rs.getString(4)
						+ ":" + rs.getInt(5) + " " + rs.getString(6),
				queued.scanId());
		assertThat(usage).containsExactly(
				"stripe POST /v1/subscriptions/{subscription_exposed_id} src/billing.ts:6 sdk",
				"openai POST /responses src/billing.ts:7 sdk");

		// decisions/0033: the finished scan is in the audit trail, with counts only. A local archive is no GitHub access.
		assertThat(jdbc.queryForList("select action from audit_events where scan_id = ? order by created_at", String.class,
				queued.scanId())).containsExactly("scan.finished");
		assertThat(jdbc.queryForObject("select detail->>'usages' from audit_events where scan_id = ?", String.class,
				queued.scanId())).isEqualTo("2");

		// The same commit is not scanned again.
		var again = jobs.enqueue(repo.id(), sha);
		assertThat(again).isEqualTo(new ScanStore.Queued(queued.scanId(), false));
	}

	@Test
	void aDownloadFromGithubIsAuditedWithItsSize() throws Exception {
		Repo repo = repo();
		jdbc.update("update repositories set installation_id = 4242 where id = ?", repo.id());
		String sha = sha();
		long[] size = new long[1];
		// A worker whose archive source stands in for GitHub (it only needs the repository to carry an installation).
		ArchiveSource github = (repository, commit, target, maxBytes) -> {
			Map<String, String> files = new LinkedHashMap<>();
			files.put("acme-" + repo.name() + "-" + commit.substring(0, 7) + "/src/a.ts", APP);
			Archives.write(target, files);
			size[0] = java.nio.file.Files.size(target);
		};
		ScanWorker worker = new ScanWorker(store, github, specs, languages, catalog, rabbit, props);
		UUID scan = jdbc.queryForObject("insert into scans (repository_id, commit_sha) values (?, ?) returning id",
				UUID.class, repo.id(), sha);
		worker.process(scan);
		assertThat(status(scan)).isEqualTo("succeeded:1");
		assertThat(jdbc.queryForList("select action from audit_events where scan_id = ? order by created_at, id",
				String.class, scan)).containsExactly("archive.downloaded", "scan.finished");
		assertThat(jdbc.queryForObject("select (detail->>'bytes')::bigint from audit_events where scan_id = ? and action = 'archive.downloaded'",
				Long.class, scan)).isEqualTo(size[0]);
	}

	@Test
	void aFailingScanIsRetriedThreeTimesThenDeadLettered() throws Exception {
		Repo repo = repo();
		String sha = sha(); // no archive: every attempt fails
		long deadBefore = deadCount();

		var queued = jobs.enqueue(repo.id(), sha);
		assertThat(awaitFinished(queued.scanId())).isEqualTo("failed:4");
		assertThat(jdbc.queryForObject("select error from scans where id = ?", String.class, queued.scanId()))
			.startsWith("NoSuchFileException");
		assertThat(jdbc.queryForList("select action from audit_events where scan_id = ?", String.class, queued.scanId()))
			.containsExactly("scan.failed");
		Instant until = Instant.now().plusSeconds(5);
		while (deadCount() == deadBefore && Instant.now().isBefore(until)) {
			Thread.sleep(50);
		}
		assertThat(deadCount()).isEqualTo(deadBefore + 1);
	}

	private long deadCount() {
		var info = admin.getQueueInfo(QueueConfig.DEAD);
		return info == null ? 0 : info.getMessageCount();
	}

	@Test
	void aWorkerThatDiesMidScanLosesNoJob() throws Exception {
		Repo repo = repo();
		String sha = sha();
		archive(repo, sha, Map.of("src/billing.ts", APP));

		listeners.stop();
		try {
			var queued = jobs.enqueue(repo.id(), sha);
			// A worker takes the job and starts the scan, then dies before acking.
			ConnectionFactory factory = new ConnectionFactory();
			factory.setHost(Infrastructure.RABBIT.getHost());
			factory.setPort(Infrastructure.RABBIT.getAmqpPort());
			factory.setUsername(Infrastructure.RABBIT.getAdminUsername());
			factory.setPassword(Infrastructure.RABBIT.getAdminPassword());
			try (Connection connection = factory.newConnection()) {
				Channel channel = connection.createChannel();
				var delivery = channel.basicGet(QueueConfig.JOBS, false);
				assertThat(new String(delivery.getBody(), StandardCharsets.UTF_8)).isEqualTo(queued.scanId().toString());
				assertThat(store.start(queued.scanId())).isPresent();
				assertThat(status(queued.scanId())).isEqualTo("running:1");
			} // connection closed without an ack: the "kill"
			listeners.start();
			assertThat(awaitFinished(queued.scanId())).isEqualTo("succeeded:2");
		}
		finally {
			listeners.start();
		}
	}
}

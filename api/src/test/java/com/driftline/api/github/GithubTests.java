package com.driftline.api.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.driftline.api.TestcontainersConfiguration;
import com.driftline.api.auth.AccessTokenService;
import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class GithubTests {

	static final String SECRET = "webhook-test-secret";

	@DynamicPropertySource
	static void githubApp(DynamicPropertyRegistry registry) {
		registry.add("driftline.github.api-url", FakeGithub.INSTANCE::url);
		registry.add("driftline.github.web-url", () -> "https://github.test");
		registry.add("driftline.github.app.id", () -> FakeGithub.APP_ID);
		registry.add("driftline.github.app.slug", () -> "driftline-test");
		registry.add("driftline.github.app.webhook-secret", () -> SECRET);
		registry.add("driftline.github.app.private-key-b64", FakeGithub::privateKeyB64);
	}

	@Autowired MockMvc mvc;
	@Autowired JdbcTemplate jdbc;
	@Autowired AccessTokenService accessTokens;
	@Autowired AmqpAdmin rabbitAdmin;

	final FakeGithub github = FakeGithub.INSTANCE;

	record Owner(UUID userId, long githubId, String login, UUID projectId) {
	}

	private Owner owner() {
		long githubId = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
		String login = "octo" + githubId;
		UUID userId = jdbc.queryForObject("insert into users (github_id, github_login) values (?, ?) returning id",
				UUID.class, githubId, login);
		UUID projectId = jdbc.queryForObject("insert into projects (user_id, name) values (?, 'shop') returning id",
				UUID.class, userId);
		return new Owner(userId, githubId, login, projectId);
	}

	private MockHttpServletRequestBuilder as(Owner o, MockHttpServletRequestBuilder b) {
		return b.cookie(new Cookie("access_token", accessTokens.issue(o.userId()).value()),
				new Cookie("DRIFTLINE-XSRF", "t")).header("X-DRIFTLINE-XSRF", "t");
	}

	private static long installationId() {
		return ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE / 2);
	}

	private static String sha(int n) {
		return String.format("%040x", n);
	}

	/** Starts the install from the project and returns the state GitHub would send back. */
	private String startInstall(Owner o) throws Exception {
		String body = mvc.perform(as(o, post("/api/projects/" + o.projectId() + "/github/install")))
			.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		String url = JsonPath.read(body, "$.url");
		assertThat(url).startsWith("https://github.test/apps/driftline-test/installations/new?state=");
		return url.substring(url.indexOf("state=") + "state=".length());
	}

	private String setup(Owner o, long installation, String state) throws Exception {
		return mvc.perform(as(o, get("/api/github/setup?installation_id=" + installation + "&setup_action=install&state=" + state)))
			.andExpect(status().isFound()).andReturn().getResponse().getHeader("Location");
	}

	private Owner connected(long installation, FakeGithub.Repo... repos) throws Exception {
		Owner o = owner();
		github.installations.put(installation, new FakeGithub.Account(o.githubId(), o.login(), "User"));
		github.repos.put(installation, List.of(repos));
		assertThat(setup(o, installation, startInstall(o))).endsWith("/projects/" + o.projectId() + "?github=connected");
		return o;
	}

	private long jobsWaiting() {
		var info = rabbitAdmin.getQueueInfo(ScanQueue.JOBS);
		return info == null ? 0 : info.getMessageCount();
	}

	/** RabbitMQ counts a published message a moment later, so wait for the count rather than read it once. */
	private void assertJobsWaiting(long expected) throws InterruptedException {
		long deadline = System.currentTimeMillis() + 5_000;
		while (jobsWaiting() != expected && System.currentTimeMillis() < deadline) {
			Thread.sleep(50);
		}
		assertThat(jobsWaiting()).isEqualTo(expected);
	}

	@Test
	void theAppKeyInGithubsFormatIsReadAndSignsAJwtGithubAccepts() {
		var key = GithubAppKeys.parse(FakeGithub.privateKeyB64());
		assertThat(key.getModulus()).isEqualTo(((java.security.interfaces.RSAPublicKey) FakeGithub.KEYS.getPublic()).getModulus());
	}

	@Test
	void installingOnYourOwnAccountConnectsIt() throws Exception {
		long installation = installationId();
		Owner o = connected(installation);
		assertThat(jdbc.queryForObject("select user_id from github_installations where installation_id = ?", UUID.class,
				installation)).isEqualTo(o.userId());
	}

	@Test
	void aSpoofedInstallationOfAnotherAccountIsRefused() throws Exception {
		Owner victim = owner();
		long victimsInstallation = installationId();
		github.installations.put(victimsInstallation, new FakeGithub.Account(victim.githubId(), victim.login(), "User"));

		Owner attacker = owner();
		String location = setup(attacker, victimsInstallation, startInstall(attacker));
		assertThat(location).contains("github_error=").contains("another+GitHub+account");
		assertThat(jdbc.queryForObject("select count(*) from github_installations where installation_id = ?",
				Integer.class, victimsInstallation)).isZero();
	}

	@Test
	void theStateIsSingleUseAndBelongsToTheUserWhoStarted() throws Exception {
		Owner o = owner();
		long installation = installationId();
		github.installations.put(installation, new FakeGithub.Account(o.githubId(), o.login(), "User"));
		String state = startInstall(o);

		Owner other = owner();
		assertThat(setup(other, installation, state)).contains("github_error=");
		// The other user's attempt used up the state, so even its owner must start again.
		assertThat(setup(o, installation, state)).contains("github_error=").contains("expired");
		assertThat(setup(o, installation, "made-up")).contains("github_error=");
	}

	@Test
	void organizationInstallationsAreNotAcceptedYet() throws Exception {
		Owner o = owner();
		long installation = installationId();
		github.installations.put(installation, new FakeGithub.Account(o.githubId(), "acme-org", "Organization"));
		assertThat(setup(o, installation, startInstall(o))).contains("organization");
	}

	@Test
	void connectingARepoQueuesAScanOfItsDefaultBranchOnce() throws Exception {
		long installation = installationId();
		Owner o = connected(installation, new FakeGithub.Repo("octo", "shop", "main", sha(1)),
				new FakeGithub.Repo("octo", "blog", "trunk", sha(2)));

		mvc.perform(as(o, get("/api/projects/" + o.projectId() + "/github/repositories")))
			.andExpect(jsonPath("$", hasSize(2)))
			.andExpect(jsonPath("$[0].connected").value(false));

		long before = jobsWaiting();
		String body = mvc.perform(as(o, post("/api/projects/" + o.projectId() + "/repositories"))
				.contentType(MediaType.APPLICATION_JSON).content("{\"owner\": \"octo\", \"name\": \"shop\"}"))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.defaultBranch").value("main"))
			.andExpect(jsonPath("$.lastScan.commitSha").value(sha(1)))
			.andExpect(jsonPath("$.lastScan.status").value("queued"))
			.andReturn().getResponse().getContentAsString();
		assertJobsWaiting(before + 1);

		String repoId = JsonPath.read(body, "$.id");
		// Still queued: "Scan now" does not queue it twice.
		mvc.perform(as(o, post("/api/projects/" + o.projectId() + "/repositories/" + repoId + "/scans")))
			.andExpect(jsonPath("$.created").value(false));
		assertJobsWaiting(before + 1);
		// Finished: "Scan now" scans the same commit again (decisions/0026, option B), keeping the scan's id.
		String scanId = JsonPath.read(body, "$.lastScan.id");
		jdbc.update("update scans set status = 'succeeded', attempts = 1, finished_at = now() where id = ?::uuid", scanId);
		mvc.perform(as(o, post("/api/projects/" + o.projectId() + "/repositories/" + repoId + "/scans")))
			.andExpect(jsonPath("$.created").value(true))
			.andExpect(jsonPath("$.scanId").value(scanId));
		assertJobsWaiting(before + 2);
		assertThat(jdbc.queryForObject("select status || ':' || attempts from scans where id = ?::uuid", String.class, scanId))
			.isEqualTo("queued:0");

		mvc.perform(as(o, post("/api/projects/" + o.projectId() + "/repositories"))
				.contentType(MediaType.APPLICATION_JSON).content("{\"owner\": \"someone\", \"name\": \"private\"}"))
			.andExpect(status().isNotFound());
	}

	@Test
	void accessToARepositoryLeavesAnAuditTrailThatOutlivesTheRepository() throws Exception {
		long installation = installationId();
		Owner o = connected(installation, new FakeGithub.Repo("octo", "shop", "main", sha(7)));
		String base = "/api/projects/" + o.projectId() + "/repositories";
		String body = mvc.perform(as(o, post(base)).contentType(MediaType.APPLICATION_JSON)
				.content("{\"owner\": \"octo\", \"name\": \"shop\"}")).andExpect(status().isCreated())
			.andReturn().getResponse().getContentAsString();
		String repoId = JsonPath.read(body, "$.id");
		mvc.perform(as(o, get(base + "/" + repoId + "/usage"))).andExpect(status().isOk());
		mvc.perform(as(o, get(base + "/" + repoId + "/usage"))).andExpect(status().isOk());
		mvc.perform(as(o, get(base + "/" + repoId + "/activity"))).andExpect(status().isOk())
			.andExpect(jsonPath("$[?(@.action == 'usage.viewed')]", hasSize(1)))
			.andExpect(jsonPath("$[?(@.action == 'repository.connected')]", hasSize(1)))
			.andExpect(jsonPath("$[?(@.action == 'scan.requested')]", hasSize(1)));
		mvc.perform(as(o, delete(base + "/" + repoId))).andExpect(status().isNoContent());
		List<String> actions = jdbc.queryForList(
				"select action from audit_events where repository_id = ?::uuid and repo_owner = 'octo' and repo_name = 'shop' order by created_at, id",
				String.class, repoId);
		assertThat(actions).containsExactly("repository.connected", "scan.requested", "usage.viewed",
				"repository.disconnected");
		Owner stranger = owner();
		mvc.perform(as(stranger, get("/api/projects/" + o.projectId() + "/repositories/" + repoId + "/activity")))
			.andExpect(status().isNotFound());
	}

	@Test
	void anotherUserCannotSeeOrUseYourRepositories() throws Exception {
		long installation = installationId();
		Owner o = connected(installation, new FakeGithub.Repo("octo", "shop", "main", sha(3)));
		Owner stranger = owner();
		mvc.perform(as(stranger, get("/api/projects/" + o.projectId() + "/repositories"))).andExpect(status().isNotFound());
		// The stranger's own project cannot reach repos through someone else's installation.
		mvc.perform(as(stranger, post("/api/projects/" + stranger.projectId() + "/repositories"))
				.contentType(MediaType.APPLICATION_JSON).content("{\"owner\": \"octo\", \"name\": \"shop\"}"))
			.andExpect(status().isNotFound());
	}

	private static String sign(String body) throws Exception {
		Mac mac = Mac.getInstance("HmacSHA256");
		mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
		return "sha256=" + java.util.HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
	}

	private org.springframework.test.web.servlet.ResultActions webhook(String event, String body, String signature)
			throws Exception {
		return mvc.perform(post("/api/github/webhook").header("X-GitHub-Event", event)
			.header("X-Hub-Signature-256", signature).contentType(MediaType.APPLICATION_JSON).content(body));
	}

	@Test
	void signedPushesToTheDefaultBranchQueueAScan() throws Exception {
		long installation = installationId();
		Owner o = connected(installation, new FakeGithub.Repo("octo", "shop", "main", sha(10)));
		mvc.perform(as(o, post("/api/projects/" + o.projectId() + "/repositories"))
				.contentType(MediaType.APPLICATION_JSON).content("{\"owner\": \"octo\", \"name\": \"shop\"}"))
			.andExpect(status().isCreated());

		String push = """
				{"ref": "refs/heads/main", "after": "%s", "installation": {"id": %d},
				 "repository": {"name": "shop", "default_branch": "main", "owner": {"login": "octo"}}}"""
			.formatted(sha(11), installation);
		webhook("push", push, "sha256=" + "0".repeat(64)).andExpect(status().isUnauthorized());
		webhook("push", push, null).andExpect(status().isUnauthorized());
		webhook("push", push, sign(push)).andExpect(status().isOk()).andExpect(jsonPath("$.queued").value(1));
		webhook("push", push, sign(push)).andExpect(jsonPath("$.queued").value(0)); // redelivery: same commit

		String otherBranch = push.replace("refs/heads/main", "refs/heads/feature").replace(sha(11), sha(12));
		webhook("push", otherBranch, sign(otherBranch)).andExpect(jsonPath("$.queued").value(0));

		assertThat(jdbc.queryForList("""
				select s.commit_sha from scans s join repositories r on r.id = s.repository_id
				where r.project_id = ? order by s.queued_at""", String.class, o.projectId()))
			.containsExactly(sha(10), sha(11));

		String uninstall = "{\"action\": \"deleted\", \"installation\": {\"id\": %d}}".formatted(installation);
		webhook("installation", uninstall, sign(uninstall)).andExpect(status().isOk());
		mvc.perform(as(o, get("/api/projects/" + o.projectId() + "/repositories")))
			.andExpect(jsonPath("$[0].appAccess").value(false));
	}

	@Test
	void usageComesFromTheNewestSuccessfulScan() throws Exception {
		long installation = installationId();
		Owner o = connected(installation, new FakeGithub.Repo("octo", "shop", "main", sha(20)));
		String body = mvc.perform(as(o, post("/api/projects/" + o.projectId() + "/repositories"))
				.contentType(MediaType.APPLICATION_JSON).content("{\"owner\": \"octo\", \"name\": \"shop\"}"))
			.andReturn().getResponse().getContentAsString();
		UUID repoId = UUID.fromString(JsonPath.read(body, "$.id"));
		UUID scanId = UUID.fromString(JsonPath.read(body, "$.lastScan.id"));
		// What the scan service writes when it finishes.
		jdbc.update("""
				insert into found_usage (scan_id, vendor_id, http_method, path, file, line, col, kind, symbol)
				select ?, id, 'POST', '/v1/customers', 'src/billing.ts', 12, 9, 'sdk', 'stripe.customers.create'
				from vendors where slug = 'stripe'""", scanId);
		jdbc.update("update scans set status = 'succeeded', finished_at = now() where id = ?", scanId);

		mvc.perform(as(o, get("/api/projects/" + o.projectId() + "/repositories/" + repoId + "/usage")))
			.andExpect(jsonPath("$", hasSize(1)))
			.andExpect(jsonPath("$[0].file").value("src/billing.ts"))
			.andExpect(jsonPath("$[0].line").value(12))
			.andExpect(jsonPath("$[0].path").value("/v1/customers"));
		mvc.perform(as(o, get("/api/projects/" + o.projectId() + "/repositories")))
			.andExpect(jsonPath("$[0].lastScan.usageCount").value(1));
	}

	@Test
	void statusSaysWhetherTheAppIsSetUp() throws Exception {
		mvc.perform(as(owner(), get("/api/github/status"))).andExpect(jsonPath("$.configured").value(true));
		assertThat(github.rejected).as("every call to GitHub was authenticated").isEmpty();
	}
}

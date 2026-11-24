package com.driftline.api.github;

import com.driftline.api.project.ProjectService;
import java.time.Instant;
import com.driftline.api.audit.AuditService;
import org.springframework.transaction.annotation.Transactional;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Repositories connected to projects, and their scans (plan.md Stage 4, decisions/0026, 0028). Every user-facing
 * method checks the project belongs to the user (404 otherwise). A repository can only be connected through one of
 * the user's own verified installations, and only if GitHub lists it for that installation.
 */
@Service
public class RepositoryService {

	private static final Logger log = LoggerFactory.getLogger(RepositoryService.class);
	static final int MAX_USAGE_ROWS = 5000;

	public record Available(long installationId, String owner, String name, boolean isPrivate, boolean connected) {
	}

	public record ConnectedRepo(UUID id, String owner, String name, String defaultBranch, boolean appAccess,
			ScanSummary lastScan) {
	}

	public record ScanSummary(UUID id, String commitSha, String status, int attempts, Integer filesScanned,
			String truncated, String error, Instant queuedAt, Instant finishedAt, long usageCount) {
	}

	/** {@code kind} is sdk, url, or model (a model name found in the code, decisions/0029; path is then null). */
	public record Usage(String vendorSlug, String vendorName, String httpMethod, String path, String file, int line,
			int column, String kind, String symbol, String model, String snippet) {
	}

	private final JdbcTemplate jdbc;
	private final GithubAppClient github;
	private final ProjectService projects;
	private final ScanQueue queue;

	private final AuditService audit;

	public RepositoryService(JdbcTemplate jdbc, GithubAppClient github, ProjectService projects, ScanQueue queue,
			AuditService audit) {
		this.audit = audit;
		this.jdbc = jdbc;
		this.github = github;
		this.projects = projects;
		this.queue = queue;
	}

	private List<Long> installations(UUID userId) {
		return jdbc.queryForList("select installation_id from github_installations where user_id = ? order by created_at",
				Long.class, userId);
	}

	public List<Available> available(UUID userId, UUID projectId) {
		projects.get(userId, projectId);
		Set<String> connected = new HashSet<>(jdbc.queryForList(
				"select lower(owner || '/' || name) from repositories where project_id = ?", String.class, projectId));
		List<Available> out = new ArrayList<>();
		for (long installation : installations(userId)) {
			for (GithubAppClient.Repo repo : github.repositories(installation)) {
				out.add(new Available(installation, repo.owner(), repo.name(), repo.isPrivate(),
						connected.contains((repo.owner() + "/" + repo.name()).toLowerCase())));
			}
		}
		return out;
	}

	public ConnectedRepo connect(UUID userId, UUID projectId, String owner, String name) {
		projects.get(userId, projectId);
		for (long installation : installations(userId)) {
			for (GithubAppClient.Repo repo : github.repositories(installation)) {
				if (repo.owner().equalsIgnoreCase(owner) && repo.name().equalsIgnoreCase(name)) {
					List<UUID> inserted = jdbc.queryForList("""
							insert into repositories (project_id, owner, name, installation_id, default_branch)
							values (?, ?, ?, ?, ?)
							on conflict (project_id, provider, owner, name) do nothing returning id""", UUID.class,
							projectId, repo.owner(), repo.name(), installation, repo.defaultBranch());
					if (inserted.isEmpty()) {
						throw new ResponseStatusException(HttpStatus.CONFLICT, "Already connected");
					}
					AuditService.Target target = new AuditService.Target(projectId, inserted.get(0), repo.owner(), repo.name());
					audit.user("repository.connected", userId, target, null, null, Map.of("installation_id", installation));
					scanHead(inserted.get(0), installation, repo.owner(), repo.name(), repo.defaultBranch(), false,
							userId, target);
					return get(projectId, inserted.get(0));
				}
			}
		}
		throw new ResponseStatusException(HttpStatus.NOT_FOUND,
				"Driftline's GitHub App has no access to that repository. Add it to the installation first.");
	}

	public List<ConnectedRepo> list(UUID userId, UUID projectId) {
		projects.get(userId, projectId);
		return jdbc.queryForList("select id from repositories where project_id = ? order by owner, name", UUID.class,
				projectId).stream().map(id -> get(projectId, id)).toList();
	}

	private ConnectedRepo get(UUID projectId, UUID repositoryId) {
		List<ConnectedRepo> rows = jdbc.query("""
				select r.id, r.owner, r.name, r.default_branch,
				       r.installation_id is not null and exists (select 1 from github_installations g
				           where g.installation_id = r.installation_id)
				from repositories r where r.id = ? and r.project_id = ?""",
				(rs, i) -> new ConnectedRepo(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
						rs.getString(4), rs.getBoolean(5), lastScan(rs.getObject(1, UUID.class))),
				repositoryId, projectId);
		if (rows.isEmpty()) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Repository not found");
		}
		return rows.get(0);
	}

	private ScanSummary lastScan(UUID repositoryId) {
		List<ScanSummary> rows = jdbc.query("""
				select s.id, s.commit_sha, s.status, s.attempts, s.files_scanned, s.truncated, s.error, s.queued_at,
				       s.finished_at, (select count(*) from found_usage f where f.scan_id = s.id)
				from scans s where s.repository_id = ? order by s.queued_at desc limit 1""",
				(rs, i) -> new ScanSummary(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getInt(4),
						(Integer) rs.getObject(5), rs.getString(6), rs.getString(7), rs.getTimestamp(8).toInstant(),
						rs.getTimestamp(9) == null ? null : rs.getTimestamp(9).toInstant(), rs.getLong(10)),
				repositoryId);
		return rows.isEmpty() ? null : rows.get(0);
	}

	@Transactional
	public void remove(UUID userId, UUID projectId, UUID repositoryId) {
		projects.get(userId, projectId);
		List<String[]> names = jdbc.query("select owner, name from repositories where id = ? and project_id = ?",
				(rs, i) -> new String[] { rs.getString(1), rs.getString(2) }, repositoryId, projectId);
		if (names.isEmpty() || jdbc.update("delete from repositories where id = ? and project_id = ?", repositoryId, projectId) == 0) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Repository not found");
		}
		audit.user("repository.disconnected", userId,
				new AuditService.Target(projectId, repositoryId, names.get(0)[0], names.get(0)[1]), null, null, Map.of());
	}

	/** Scan the default branch's current commit now, even if it was scanned before (decisions/0026, option B). */
	public ScanQueue.Queued rescan(UUID userId, UUID projectId, UUID repositoryId) {
		projects.get(userId, projectId);
		ConnectedRepo repo = get(projectId, repositoryId);
		List<Long> installation = jdbc.queryForList("""
				select r.installation_id from repositories r
				join github_installations g on g.installation_id = r.installation_id
				where r.id = ? and g.user_id = ?""", Long.class, repositoryId, userId);
		if (installation.isEmpty()) {
			throw new ResponseStatusException(HttpStatus.CONFLICT,
					"Driftline's GitHub App no longer has access. Connect GitHub again from this project.");
		}
		return scanHead(repositoryId, installation.get(0), repo.owner(), repo.name(), repo.defaultBranch(), true,
				userId, new AuditService.Target(projectId, repositoryId, repo.owner(), repo.name()));
	}

	private ScanQueue.Queued scanHead(UUID repositoryId, long installation, String owner, String name, String branch,
			boolean rescan, UUID userId, AuditService.Target target) {
		String sha = github.headSha(installation, owner, name, branch);
		if (sha == null || !sha.matches("[0-9a-f]{40}")) {
			throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "GitHub did not return a commit for " + branch);
		}
		ScanQueue.Queued queued = queue.enqueue(repositoryId, sha, rescan);
		audit.user("scan.requested", userId, target, queued.scanId(), sha,
				Map.of("trigger", rescan ? "rescan" : "connect", "rescan", rescan));
		return queued;
	}

	/** Usage found by the newest successful scan. */
	public List<Usage> usage(UUID userId, UUID projectId, UUID repositoryId) {
		projects.get(userId, projectId);
		ConnectedRepo repo = get(projectId, repositoryId);
		audit.usageViewed(userId, new AuditService.Target(projectId, repositoryId, repo.owner(), repo.name()));
		return jdbc.query("""
				select v.slug, v.name, f.http_method, f.path, f.file, f.line, f.col, f.kind, f.symbol, f.model, f.snippet
				from found_usage f
				join vendors v on v.id = f.vendor_id
				where f.scan_id = (select id from scans where repository_id = ? and status = 'succeeded'
				                   order by finished_at desc limit 1)
				order by v.name, f.kind = 'model', f.file, f.line
				limit ?""",
				(rs, i) -> new Usage(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
						rs.getInt(6), rs.getInt(7), rs.getString(8), rs.getString(9), rs.getString(10), rs.getString(11)),
				repositoryId, MAX_USAGE_ROWS);
	}

	/** The repository's access history, newest first (decisions/0033). */
	public List<AuditService.Event> activity(UUID userId, UUID projectId, UUID repositoryId) {
		projects.get(userId, projectId);
		get(projectId, repositoryId);
		return audit.forRepository(repositoryId, 100);
	}

	// ---- webhooks ------------------------------------------------------------------------------------------------

	/** A push to a connected repository's default branch queues a scan of the pushed commit. Returns scans queued. */
	public int onPush(long installationId, String owner, String name, String ref, String after, String defaultBranch) {
		if (after == null || !after.matches("[0-9a-f]{40}") || after.matches("0{40}")) {
			return 0; // branch deleted, or not a commit
		}
		List<UUID> repos = jdbc.queryForList("""
				select r.id from repositories r
				join github_installations g on g.installation_id = r.installation_id
				where r.installation_id = ? and lower(r.owner) = lower(?) and lower(r.name) = lower(?)""",
				UUID.class, installationId, owner, name);
		if (defaultBranch != null && !ref.equals("refs/heads/" + defaultBranch)) {
			return 0; // only the default branch is scanned
		}
		int queued = 0;
		for (UUID repo : repos) {
			jdbc.update("update repositories set default_branch = ?, updated_at = now() where id = ?", defaultBranch,
					repo);
			ScanQueue.Queued q = queue.enqueue(repo, after);
			if (q.created()) {
				queued++;
				UUID project = jdbc.queryForObject("select project_id from repositories where id = ?", UUID.class, repo);
				audit.record("scan.requested", "github", null, new AuditService.Target(project, repo, owner, name),
						q.scanId(), after, Map.of("trigger", "push", "ref", ref.length() > 100 ? ref.substring(0, 100) : ref));
			}
		}
		if (queued > 0) {
			log.info("push to {}/{} queued {} scans", owner, name, queued);
		}
		return queued;
	}

	/** The app was uninstalled: forget the installation. Repositories stay, marked as without access. */
	@Transactional
	public void onUninstall(long installationId) {
		audit.record("installation.removed", "github", null, null, null, null, Map.of("installation_id", installationId));
		jdbc.update("delete from github_installations where installation_id = ?", installationId);
	}
}

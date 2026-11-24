package com.driftline.api.github;

import com.driftline.api.config.AppProperties;
import com.driftline.api.project.ProjectService;
import com.driftline.api.user.User;
import com.driftline.api.user.UserRepository;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Connecting a GitHub account through the GitHub App (decisions/0028).
 *
 * <ol>
 * <li>The user starts from a project. A one-time state (Redis, 15 minutes) remembers the user and project.</li>
 * <li>GitHub sends the browser back to the setup URL with {@code installation_id} and the state.</li>
 * <li>The state must belong to the signed-in user. Then the installation is looked up as the app: it is accepted
 * only when it is on the user's own GitHub account. GitHub warns that {@code installation_id} can be spoofed.</li>
 * </ol>
 *
 * Organization installations are not accepted yet: they need an org membership check (open in 0028).
 */
@Service
public class GithubInstallService {

	static final Duration STATE_TTL = Duration.ofMinutes(15);
	private static final String STATE_PREFIX = "gh:install-state:";
	private static final SecureRandom RANDOM = new SecureRandom();

	private final GithubAppClient github;
	private final StringRedisTemplate redis;
	private final JdbcTemplate jdbc;
	private final UserRepository users;
	private final ProjectService projects;
	private final AppProperties props;
	private final com.driftline.api.audit.AuditService audit;

	public GithubInstallService(GithubAppClient github, StringRedisTemplate redis, JdbcTemplate jdbc,
			UserRepository users, ProjectService projects, AppProperties props,
			com.driftline.api.audit.AuditService audit) {
		this.audit = audit;
		this.github = github;
		this.redis = redis;
		this.jdbc = jdbc;
		this.users = users;
		this.projects = projects;
		this.props = props;
	}

	/** Where to send the browser to install the app, for this user and project. */
	public String installUrl(UUID userId, UUID projectId) {
		if (!github.configured()) {
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "The GitHub App is not set up");
		}
		projects.get(userId, projectId);
		byte[] bytes = new byte[24];
		RANDOM.nextBytes(bytes);
		String state = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
		redis.opsForValue().set(STATE_PREFIX + state, userId + ":" + projectId, STATE_TTL);
		return props.github().webUrl() + "/apps/" + props.github().app().slug() + "/installations/new?state=" + state;
	}

	public record Completed(UUID projectId, long installationId, String accountLogin) {
	}

	public Completed complete(UUID userId, long installationId, String state) {
		if (state == null || state.isBlank()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Missing state. Start from a project page.");
		}
		String saved = redis.opsForValue().getAndDelete(STATE_PREFIX + state);
		if (saved == null || !saved.startsWith(userId + ":")) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "This link has expired. Start again from the project.");
		}
		UUID projectId = UUID.fromString(saved.substring(saved.indexOf(':') + 1));
		User user = users.findById(userId).orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED));
		GithubAppClient.Installation installation = github.installation(installationId)
			.orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown installation"));
		if (!"User".equals(installation.accountType())) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
					"Installing on an organization is not supported yet. Install the app on your personal account.");
		}
		if (installation.accountId() != user.getGithubId()) {
			throw new ResponseStatusException(HttpStatus.FORBIDDEN, "That installation belongs to another GitHub account");
		}
		jdbc.update("""
				insert into github_installations (installation_id, user_id, account_id, account_login)
				values (?, ?, ?, ?)
				on conflict (installation_id) do update set user_id = excluded.user_id,
				    account_login = excluded.account_login, updated_at = now()""",
				installationId, userId, installation.accountId(), installation.accountLogin());
		audit.user("installation.linked", userId,
				new com.driftline.api.audit.AuditService.Target(projectId, null, null, null), null, null,
				java.util.Map.of("installation_id", installationId));
		return new Completed(projectId, installationId, installation.accountLogin());
	}
}

package com.driftline.api.github;

import com.driftline.api.config.AppProperties;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Connecting GitHub repositories to a project and scanning them (decisions/0026, 0028). */
@RestController
public class GithubController {

	public record ConnectRequest(@NotBlank @Size(max = 100) String owner, @NotBlank @Size(max = 100) String name) {
	}

	private final GithubAppClient github;
	private final GithubInstallService installs;
	private final RepositoryService repositories;
	private final String frontendUrl;

	public GithubController(GithubAppClient github, GithubInstallService installs, RepositoryService repositories,
			AppProperties props) {
		this.github = github;
		this.installs = installs;
		this.repositories = repositories;
		this.frontendUrl = props.frontendUrl();
	}

	private static UUID me(Authentication authentication) {
		return UUID.fromString(authentication.getName());
	}

	@GetMapping("/api/github/status")
	public Map<String, Boolean> status() {
		return Map.of("configured", github.configured());
	}

	@PostMapping("/api/projects/{projectId}/github/install")
	public Map<String, String> install(Authentication authentication, @PathVariable UUID projectId) {
		return Map.of("url", installs.installUrl(me(authentication), projectId));
	}

	/** GitHub's Setup URL. The browser arrives here after installing the app, then goes back to the project page. */
	@GetMapping("/api/github/setup")
	public ResponseEntity<Void> setup(Authentication authentication,
			@RequestParam(name = "installation_id", required = false) Long installationId,
			@RequestParam(required = false) String state) {
		String target;
		try {
			if (installationId == null) {
				throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "No installation");
			}
			var done = installs.complete(me(authentication), installationId, state);
			target = frontendUrl + "/projects/" + done.projectId() + "?github=connected";
		}
		catch (ResponseStatusException ex) {
			String reason = ex.getReason() == null ? "Could not connect GitHub" : ex.getReason();
			target = frontendUrl + "/projects?github_error=" + URLEncoder.encode(reason, StandardCharsets.UTF_8);
		}
		return ResponseEntity.status(HttpStatus.FOUND).header("Location", target).build();
	}

	@GetMapping("/api/projects/{projectId}/github/repositories")
	public List<RepositoryService.Available> available(Authentication authentication, @PathVariable UUID projectId) {
		return repositories.available(me(authentication), projectId);
	}

	@GetMapping("/api/projects/{projectId}/repositories")
	public List<RepositoryService.ConnectedRepo> list(Authentication authentication, @PathVariable UUID projectId) {
		return repositories.list(me(authentication), projectId);
	}

	@PostMapping("/api/projects/{projectId}/repositories")
	@ResponseStatus(HttpStatus.CREATED)
	public RepositoryService.ConnectedRepo connect(Authentication authentication, @PathVariable UUID projectId,
			@Valid @RequestBody ConnectRequest body) {
		return repositories.connect(me(authentication), projectId, body.owner(), body.name());
	}

	@DeleteMapping("/api/projects/{projectId}/repositories/{repositoryId}")
	public ResponseEntity<Void> remove(Authentication authentication, @PathVariable UUID projectId,
			@PathVariable UUID repositoryId) {
		repositories.remove(me(authentication), projectId, repositoryId);
		return ResponseEntity.noContent().build();
	}

	@PostMapping("/api/projects/{projectId}/repositories/{repositoryId}/scans")
	public ScanQueue.Queued rescan(Authentication authentication, @PathVariable UUID projectId,
			@PathVariable UUID repositoryId) {
		return repositories.rescan(me(authentication), projectId, repositoryId);
	}

	@GetMapping("/api/projects/{projectId}/repositories/{repositoryId}/usage")
	public List<RepositoryService.Usage> usage(Authentication authentication, @PathVariable UUID projectId,
			@PathVariable UUID repositoryId) {
		return repositories.usage(me(authentication), projectId, repositoryId);
	}

	@GetMapping("/api/projects/{projectId}/repositories/{repositoryId}/activity")
	public List<com.driftline.api.audit.AuditService.Event> activity(Authentication authentication,
			@PathVariable UUID projectId, @PathVariable UUID repositoryId) {
		return repositories.activity(me(authentication), projectId, repositoryId);
	}
}

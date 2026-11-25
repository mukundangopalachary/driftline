package com.driftline.api.runtime;

import com.driftline.api.project.ProjectService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Create, list and revoke a project's API keys (decisions/0034). The key value is returned once, on creation. */
@RestController
public class ApiKeyController {

	public record CreateKeyRequest(@NotBlank @Size(max = 100) String name) {
	}

	private final ApiKeyService keys;
	private final ProjectService projects;

	public ApiKeyController(ApiKeyService keys, ProjectService projects) {
		this.keys = keys;
		this.projects = projects;
	}

	private static UUID me(Authentication authentication) {
		return UUID.fromString(authentication.getName());
	}

	@PostMapping("/api/projects/{projectId}/api-keys")
	@ResponseStatus(HttpStatus.CREATED)
	public ApiKeyService.Created create(Authentication authentication, @PathVariable UUID projectId,
			@Valid @RequestBody CreateKeyRequest request) {
		projects.get(me(authentication), projectId);
		return keys.create(projectId, request.name());
	}

	@GetMapping("/api/projects/{projectId}/api-keys")
	public List<ApiKeyService.Info> list(Authentication authentication, @PathVariable UUID projectId) {
		projects.get(me(authentication), projectId);
		return keys.list(projectId);
	}

	@DeleteMapping("/api/projects/{projectId}/api-keys/{keyId}")
	public ResponseEntity<Void> revoke(Authentication authentication, @PathVariable UUID projectId,
			@PathVariable UUID keyId) {
		projects.get(me(authentication), projectId);
		keys.revoke(projectId, keyId);
		return ResponseEntity.noContent().build();
	}
}

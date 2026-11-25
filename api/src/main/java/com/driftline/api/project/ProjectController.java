package com.driftline.api.project;

import com.driftline.api.runtime.ApiKeyService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/projects")
public class ProjectController {

	public record CreateProjectRequest(@NotBlank @Size(max = 100) String name) {
	}

	public record DeclareUsageRequest(@NotNull UUID vendorId, @Size(max = 50) String apiVersion) {
	}

	public record ProjectResponse(UUID id, String name, Instant createdAt, long declaredCount) {
	}

	/** The first API key is created with the project and shown once here (decisions/0034). */
	public record CreatedProjectResponse(UUID id, String name, Instant createdAt, long declaredCount, String apiKey) {
	}

	public record UsageResponse(UUID id, UUID vendorId, String vendorSlug, String vendorName, String apiVersion) {
	}

	private final ProjectService service;
	private final ApiKeyService keys;

	public ProjectController(ProjectService service, ApiKeyService keys) {
		this.service = service;
		this.keys = keys;
	}

	private static UUID me(Authentication authentication) {
		return UUID.fromString(authentication.getName());
	}

	private ProjectResponse toResponse(Project p) {
		return new ProjectResponse(p.getId(), p.getName(), p.getCreatedAt(), service.usageCount(p.getId()));
	}

	private static UsageResponse toResponse(DeclaredUsage u) {
		return new UsageResponse(u.getId(), u.getVendor().getId(), u.getVendor().getSlug(), u.getVendor().getName(),
				u.getApiVersion());
	}

	@GetMapping
	public List<ProjectResponse> list(Authentication authentication) {
		return service.list(me(authentication)).stream().map(this::toResponse).toList();
	}

	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	public CreatedProjectResponse create(Authentication authentication, @Valid @RequestBody CreateProjectRequest body) {
		Project project = service.create(me(authentication), body.name());
		ApiKeyService.Created key = keys.create(project.getId(), "default");
		return new CreatedProjectResponse(project.getId(), project.getName(), project.getCreatedAt(), 0, key.key());
	}

	@GetMapping("/{projectId}")
	public ProjectResponse get(Authentication authentication, @PathVariable UUID projectId) {
		return toResponse(service.get(me(authentication), projectId));
	}

	@DeleteMapping("/{projectId}")
	public ResponseEntity<Void> delete(Authentication authentication, @PathVariable UUID projectId) {
		service.delete(me(authentication), projectId);
		return ResponseEntity.noContent().build();
	}

	@GetMapping("/{projectId}/usage")
	public List<UsageResponse> listUsage(Authentication authentication, @PathVariable UUID projectId) {
		return service.listUsage(me(authentication), projectId).stream().map(ProjectController::toResponse).toList();
	}

	@PostMapping("/{projectId}/usage")
	@ResponseStatus(HttpStatus.CREATED)
	public UsageResponse declare(Authentication authentication, @PathVariable UUID projectId,
			@Valid @RequestBody DeclareUsageRequest body) {
		return toResponse(service.declare(me(authentication), projectId, body.vendorId(), body.apiVersion()));
	}

	@DeleteMapping("/{projectId}/usage/{usageId}")
	public ResponseEntity<Void> removeUsage(Authentication authentication, @PathVariable UUID projectId,
			@PathVariable UUID usageId) {
		service.removeUsage(me(authentication), projectId, usageId);
		return ResponseEntity.noContent().build();
	}
}

package com.driftline.api.project;

import com.driftline.api.config.AppProperties;
import com.driftline.api.vendor.Vendor;
import com.driftline.api.vendor.VendorRepository;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Projects and declared usage. Every method takes the signed-in user's id. A project that belongs to
 * someone else looks exactly like one that does not exist (404), so ids cannot be probed.
 */
@Service
@Transactional
public class ProjectService {

	private final ProjectRepository projects;
	private final DeclaredUsageRepository usages;
	private final VendorRepository vendors;

	private final int maxProjects;

	public ProjectService(ProjectRepository projects, DeclaredUsageRepository usages, VendorRepository vendors,
			AppProperties props) {
		this.maxProjects = props.limits().maxProjectsPerUser();
		this.projects = projects;
		this.usages = usages;
		this.vendors = vendors;
	}

	@Transactional(readOnly = true)
	public List<Project> list(UUID userId) {
		return projects.findAllByUserIdOrderByCreatedAtDesc(userId);
	}

	@Transactional(readOnly = true)
	public Project get(UUID userId, UUID projectId) {
		return projects.findByIdAndUserId(projectId, userId)
			.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Project not found"));
	}

	public Project create(UUID userId, String name) {
		String trimmed = name.trim();
		if (projects.existsByUserIdAndName(userId, trimmed)) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "You already have a project with that name");
		}
		if (projects.countByUserId(userId) >= maxProjects) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
					"Project limit reached (" + maxProjects + ")");
		}
		return projects.saveAndFlush(new Project(userId, trimmed));
	}

	public void delete(UUID userId, UUID projectId) {
		projects.delete(get(userId, projectId));
	}

	@Transactional(readOnly = true)
	public List<DeclaredUsage> listUsage(UUID userId, UUID projectId) {
		get(userId, projectId);
		return usages.findForProject(projectId);
	}

	public DeclaredUsage declare(UUID userId, UUID projectId, UUID vendorId, String apiVersion) {
		get(userId, projectId);
		Vendor vendor = vendors.findById(vendorId)
			.orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown vendor"));
		// Blank means the version is unknown. It is stored as null.
		String version = apiVersion == null || apiVersion.isBlank() ? null : apiVersion.trim();
		if (version != null && !vendor.acceptsVersion(version)) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
					vendor.getName() + " versions look like " + vendor.getVersionHint());
		}
		if (usages.existsDeclared(projectId, vendorId, version)) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "Already declared");
		}
		return usages.saveAndFlush(new DeclaredUsage(projectId, vendor, version));
	}

	public void removeUsage(UUID userId, UUID projectId, UUID usageId) {
		get(userId, projectId);
		DeclaredUsage usage = usages.findByIdAndProjectId(usageId, projectId)
			.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Declaration not found"));
		usages.delete(usage);
	}

	@Transactional(readOnly = true)
	public long usageCount(UUID projectId) {
		return usages.countByProjectId(projectId);
	}
}

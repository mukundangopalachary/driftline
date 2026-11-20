package com.driftline.api.project;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface DeclaredUsageRepository extends JpaRepository<DeclaredUsage, UUID> {

	@Query("select u from DeclaredUsage u where u.projectId = :projectId order by u.vendor.name, u.apiVersion")
	List<DeclaredUsage> findForProject(UUID projectId);

	Optional<DeclaredUsage> findByIdAndProjectId(UUID id, UUID projectId);

	boolean existsByProjectIdAndVendorIdAndApiVersion(UUID projectId, UUID vendorId, String apiVersion);

	long countByProjectId(UUID projectId);
}

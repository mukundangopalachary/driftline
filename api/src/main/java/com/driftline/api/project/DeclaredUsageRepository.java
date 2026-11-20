package com.driftline.api.project;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface DeclaredUsageRepository extends JpaRepository<DeclaredUsage, UUID> {

	@Query("select u from DeclaredUsage u where u.projectId = :projectId order by u.vendor.name, u.apiVersion nulls first")
	List<DeclaredUsage> findForProject(UUID projectId);

	Optional<DeclaredUsage> findByIdAndProjectId(UUID id, UUID projectId);

	@Query("""
			select count(u) > 0 from DeclaredUsage u
			where u.projectId = :projectId and u.vendor.id = :vendorId
			and ((:apiVersion is null and u.apiVersion is null) or u.apiVersion = :apiVersion)""")
	boolean existsDeclared(UUID projectId, UUID vendorId, String apiVersion);

	long countByProjectId(UUID projectId);
}

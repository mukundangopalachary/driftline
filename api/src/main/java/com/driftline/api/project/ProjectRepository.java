package com.driftline.api.project;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ProjectRepository extends JpaRepository<Project, UUID> {

	List<Project> findAllByUserIdOrderByCreatedAtDesc(UUID userId);

	Optional<Project> findByIdAndUserId(UUID id, UUID userId);

	long countByUserId(UUID userId);

	boolean existsByUserIdAndName(UUID userId, String name);
}

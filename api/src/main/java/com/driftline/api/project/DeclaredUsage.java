package com.driftline.api.project;

import com.driftline.api.vendor.Vendor;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/** "This project uses vendor X at API version Y" (Y may be unknown). The declared (first, least certain) kind of usage. */
@Entity
@Table(name = "declared_usage")
public class DeclaredUsage {

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@Column(name = "project_id", nullable = false, updatable = false)
	private UUID projectId;

	@ManyToOne(fetch = FetchType.EAGER, optional = false)
	@JoinColumn(name = "vendor_id", nullable = false, updatable = false)
	private Vendor vendor;

	@Column(name = "api_version", updatable = false)
	private String apiVersion;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	protected DeclaredUsage() {
	}

	public DeclaredUsage(UUID projectId, Vendor vendor, String apiVersion) {
		this.projectId = projectId;
		this.vendor = vendor;
		this.apiVersion = apiVersion;
	}

	@PrePersist
	void onCreate() {
		createdAt = Instant.now();
	}

	public UUID getId() {
		return id;
	}

	public UUID getProjectId() {
		return projectId;
	}

	public Vendor getVendor() {
		return vendor;
	}

	public String getApiVersion() {
		return apiVersion;
	}
}

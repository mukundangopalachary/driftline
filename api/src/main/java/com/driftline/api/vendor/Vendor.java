package com.driftline.api.vendor;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;

/** A third-party API vendor from the curated registry. Read-only from the API (decisions/0016). */
@Entity
@Table(name = "vendors")
public class Vendor {

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@Column(nullable = false, unique = true)
	private String slug;

	@Column(nullable = false)
	private String name;

	@Column(name = "version_pattern")
	private String versionPattern;

	@Column(name = "version_hint")
	private String versionHint;

	protected Vendor() {
	}

	public UUID getId() {
		return id;
	}

	public String getSlug() {
		return slug;
	}

	public String getVersionHint() {
		return versionHint;
	}

	/** True when the version fits this vendor's known format. Vendors with no known rule accept any text. */
	public boolean acceptsVersion(String version) {
		return versionPattern == null || version.matches(versionPattern);
	}

	public String getName() {
		return name;
	}
}

package com.driftline.api.vendor;

import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/vendors")
public class VendorController {

	public record VendorResponse(UUID id, String slug, String name, String versionHint) {
	}

	private final VendorRepository vendors;

	public VendorController(VendorRepository vendors) {
		this.vendors = vendors;
	}

	@GetMapping
	public List<VendorResponse> list() {
		return vendors.findAllByOrderByNameAsc().stream()
			.map(v -> new VendorResponse(v.getId(), v.getSlug(), v.getName(), v.getVersionHint()))
			.toList();
	}
}

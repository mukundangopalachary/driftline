package com.driftline.api.runtime;

import com.driftline.api.project.ProjectService;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** What a project's app was seen calling in the last 30 days (decisions/0034), read from the aggregator's rollups. */
@RestController
public class RuntimeUsageController {

	static final int MAX_ROWS = 200;

	public record Endpoint(String vendorSlug, String vendorName, String method, String path, String apiVersion,
			long calls, long errors, Instant lastSeen, String deprecation, String sunset) {
	}

	private final JdbcTemplate jdbc;
	private final ProjectService projects;

	public RuntimeUsageController(JdbcTemplate jdbc, ProjectService projects) {
		this.jdbc = jdbc;
		this.projects = projects;
	}

	/** Endpoints seen in the last 30 days, most called first. Errors are 4xx and 5xx calls. */
	@GetMapping("/api/projects/{projectId}/runtime-usage")
	public List<Endpoint> usage(Authentication authentication, @PathVariable UUID projectId) {
		projects.get(UUID.fromString(authentication.getName()), projectId);
		return jdbc.query("""
				select e.vendor, coalesce(v.name, e.vendor), e.method, e.path, e.api_version, e.last_seen, e.deprecation,
				       e.sunset,
				       coalesce(sum(h.calls), 0) as calls,
				       coalesce(sum(h.calls) filter (where h.status_class in ('4xx', '5xx')), 0) as errors
				from runtime_endpoints e
				left join vendors v on v.slug = e.vendor
				left join runtime_hourly h on h.project_id = e.project_id and h.vendor = e.vendor and h.method = e.method
				     and h.path = e.path and h.api_version = e.api_version and h.bucket >= now() - interval '30 days'
				where e.project_id = ? and e.last_seen >= now() - interval '30 days'
				group by e.vendor, v.name, e.method, e.path, e.api_version, e.last_seen, e.deprecation, e.sunset
				order by calls desc, e.last_seen desc
				limit ?""", (rs, i) -> new Endpoint(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
				rs.getString(5).isEmpty() ? null : rs.getString(5), rs.getLong(9), rs.getLong(10),
				rs.getTimestamp(6).toInstant(), rs.getString(7), rs.getString(8)), projectId, MAX_ROWS);
	}
}

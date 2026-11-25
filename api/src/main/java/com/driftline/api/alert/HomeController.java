package com.driftline.api.alert;

import com.driftline.api.project.Project;
import com.driftline.api.project.ProjectService;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The signed-in user's home: one read across all their projects (alerts feed, deadlines, a line per project). It
 * reuses {@link AlertService#list}, so free users get the grouped view and premium users the per-endpoint detail,
 * exactly as on the project page (decisions/0022).
 */
@RestController
public class HomeController {

	static final int FEED_LIMIT = 50;
	static final int DUE_DAYS = 30;

	public record FeedEntry(UUID projectId, String projectName, AlertService.Group group) {
	}

	public record ProjectLine(UUID id, String name, long declaredCount, int openAlerts, int repositories,
			int endpointsSeen, int apiKeys) {
	}

	public record Home(String plan, boolean perEndpoint, int openAlerts, int inCode, int inTraffic, List<FeedEntry> due,
			List<FeedEntry> feed, List<ProjectLine> projects) {
	}

	private final ProjectService projects;
	private final AlertService alerts;
	private final JdbcTemplate jdbc;

	public HomeController(ProjectService projects, AlertService alerts, JdbcTemplate jdbc) {
		this.projects = projects;
		this.alerts = alerts;
		this.jdbc = jdbc;
	}

	@GetMapping("/api/home")
	public Home home(Authentication authentication) {
		UUID userId = UUID.fromString(authentication.getName());
		Instant now = Instant.now();
		LocalDate today = LocalDate.now(java.time.ZoneOffset.UTC);
		List<FeedEntry> feed = new ArrayList<>();
		List<ProjectLine> lines = new ArrayList<>();
		String plan = "free";
		boolean perEndpoint = false;
		int open = 0;
		int inCode = 0;
		int inTraffic = 0;
		for (Project project : projects.list(userId)) {
			AlertService.AlertList list = alerts.list(userId, project.getId(), false);
			plan = list.plan();
			perEndpoint = list.perEndpoint();
			int projectOpen = 0;
			for (AlertService.Group g : list.groups()) {
				boolean snoozed = g.snoozedUntil() != null && g.snoozedUntil().isAfter(now);
				if (g.muted() || snoozed) {
					continue; // the same alerts the project page hides behind mute and snooze stay out of the feed
				}
				projectOpen += g.count();
				inCode += g.inCode();
				inTraffic += g.inTraffic();
				feed.add(new FeedEntry(project.getId(), project.getName(), g));
			}
			open += projectOpen;
			lines.add(new ProjectLine(project.getId(), project.getName(), projects.usageCount(project.getId()), projectOpen,
					count("select count(*) from repositories where project_id = ?", project.getId()),
					count("select count(*) from runtime_endpoints where project_id = ? and last_seen >= now() - interval '30 days'",
							project.getId()),
					count("select count(*) from project_api_keys where project_id = ? and revoked_at is null", project.getId())));
		}
		List<FeedEntry> due = feed.stream()
			.filter(e -> e.group().effectiveDate() != null && !e.group().effectiveDate().isAfter(today.plusDays(DUE_DAYS)))
			.sorted(Comparator.comparing((FeedEntry e) -> e.group().effectiveDate()))
			.limit(10)
			.toList();
		List<FeedEntry> recent = feed.stream()
			.sorted(Comparator.comparing((FeedEntry e) -> e.group().detectedOn()).reversed())
			.limit(FEED_LIMIT)
			.toList();
		return new Home(plan, perEndpoint, open, inCode, inTraffic, due, recent, lines);
	}

	private int count(String sql, UUID projectId) {
		Integer n = jdbc.queryForObject(sql, Integer.class, projectId);
		return n == null ? 0 : n;
	}
}

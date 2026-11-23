package com.driftline.api.alert;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Message text for email and Slack (decisions/0022, 0025). Free users get each vendor's changes counted by type,
 * premium users get every change with its endpoints. Long lists are cut and point to the dashboard.
 */
class AlertMessages {

	record Message(String subject, String text, String slackText) {
	}

	private static final List<String> TYPE_ORDER = List.of("breaking", "deprecation", "additive", "docs_only");
	private static final List<String> SEVERITY_ORDER = List.of("high", "medium", "low");

	private final String frontendUrl;
	private final int maxItems;

	AlertMessages(String frontendUrl, int maxItems) {
		this.frontendUrl = frontendUrl;
		this.maxItems = maxItems;
	}

	Message build(AlertNotifier.Kind kind, List<AlertNotifier.Row> rows, LocalDate today) {
		AlertNotifier.Row first = rows.get(0);
		String project = first.projectName();
		String subject = switch (kind) {
			case IMMEDIATE -> "Driftline: " + count(rows.size(), "API change") + " for " + project;
			case DIGEST -> "Driftline daily digest for " + project + ": " + count(rows.size(), "API change");
			case REMINDER -> "Driftline: deadlines this week for " + project;
		};
		StringBuilder text = new StringBuilder();
		text.append(switch (kind) {
			case IMMEDIATE -> "New API changes affect your project \"" + project + "\".";
			case DIGEST -> "API changes for your project \"" + project + "\" since the last message.";
			case REMINDER -> "These changes to APIs your project \"" + project + "\" uses take effect within "
					+ AlertMode.SOON_DAYS + " days.";
		}).append("\n");

		Map<String, List<AlertNotifier.Row>> byVendor = new TreeMap<>();
		for (AlertNotifier.Row row : rows) {
			byVendor.computeIfAbsent(row.vendorName(), v -> new java.util.ArrayList<>()).add(row);
		}
		for (var entry : byVendor.entrySet()) {
			text.append("\n").append(entry.getKey()).append("\n");
			if (first.premium() || kind == AlertNotifier.Kind.REMINDER) {
				appendEach(text, entry.getValue(), today);
			}
			else {
				appendCounts(text, entry.getValue(), today);
			}
		}
		text.append("\nDetails: ").append(frontendUrl).append("/projects/").append(first.projectId()).append("\n");
		if (!first.premium() && kind != AlertNotifier.Kind.REMINDER) {
			text.append("Premium lists every affected endpoint in the message.\n");
		}
		String body = text.toString();
		return new Message(subject, body, "*" + slackEscape(subject) + "*\n" + slackEscape(body));
	}

	/** Free tier: counts per change type, plus the earliest deadline. */
	private void appendCounts(StringBuilder text, List<AlertNotifier.Row> rows, LocalDate today) {
		Map<String, Integer> counts = new LinkedHashMap<>();
		for (String type : TYPE_ORDER) {
			int n = (int) rows.stream().filter(r -> r.changeType().equals(type)).count();
			if (n > 0) {
				counts.put(type, n);
			}
		}
		counts.forEach((type, n) -> text.append("  ").append(label(type)).append(": ").append(n).append("\n"));
		long inCode = rows.stream().filter(AlertNotifier.Row::inCode).count();
		if (inCode > 0) {
			text.append("  Found in your code: ").append(inCode).append(inCode == 1 ? " change" : " changes").append("\n");
		}
		rows.stream().map(AlertNotifier.Row::effectiveDate).filter(d -> d != null).min(Comparator.naturalOrder())
			.ifPresent(d -> text.append("  Earliest deadline: ").append(when(d, today)).append("\n"));
	}

	/** Premium tier and reminders: one line per change, most severe first. */
	private void appendEach(StringBuilder text, List<AlertNotifier.Row> rows, LocalDate today) {
		List<AlertNotifier.Row> sorted = rows.stream()
			.sorted(Comparator.comparing((AlertNotifier.Row r) -> SEVERITY_ORDER.indexOf(r.severity()))
				.thenComparing(r -> !r.inCode())
				.thenComparing(r -> TYPE_ORDER.indexOf(r.changeType())))
			.toList();
		for (AlertNotifier.Row row : sorted.subList(0, Math.min(maxItems, sorted.size()))) {
			text.append("  [").append(row.severity()).append(", ").append(label(row.changeType())).append("] ")
				.append(row.summary());
			if (row.effectiveDate() != null) {
				text.append(" (").append(when(row.effectiveDate(), today)).append(")");
			}
			text.append("\n");
			if (row.endpoints() != null && !row.summary().contains(row.endpoints())) {
				text.append("    Endpoints: ").append(row.endpoints()).append("\n");
			}
			if (row.locations() != null) {
				text.append("    Used in your code: ").append(shorten(row.locations(), 5)).append("\n");
			}
			text.append("    Source: ").append(row.sourceUrl()).append("\n");
		}
		if (sorted.size() > maxItems) {
			text.append("  ...and ").append(sorted.size() - maxItems).append(" more, see the dashboard.\n");
		}
	}

	/** The first {@code max} of a comma-separated list, and how many more. */
	static String shorten(String list, int max) {
		String[] parts = list.split(", ");
		if (parts.length <= max) {
			return list;
		}
		return String.join(", ", java.util.Arrays.copyOf(parts, max)) + " and " + (parts.length - max) + " more";
	}

	private static String when(LocalDate date, LocalDate today) {
		long days = ChronoUnit.DAYS.between(today, date);
		if (days < 0) {
			return "since " + date;
		}
		return date + (days == 0 ? ", today" : days == 1 ? ", tomorrow" : ", in " + days + " days");
	}

	private static String label(String changeType) {
		return switch (changeType) {
			case "breaking" -> "Breaking";
			case "deprecation" -> "Deprecation";
			case "additive" -> "Additive";
			default -> "Docs only";
		};
	}

	private static String count(int n, String noun) {
		return n + " " + noun + (n == 1 ? "" : "s");
	}

	/** Vendor text must not turn into Slack mentions or links (Slack's escaping rules for &, < and >). */
	static String slackEscape(String text) {
		return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
	}
}

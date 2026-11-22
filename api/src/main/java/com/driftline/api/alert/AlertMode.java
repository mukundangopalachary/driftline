package com.driftline.api.alert;

import java.time.LocalDate;

/**
 * When a project's alerts are sent (decisions/0025).
 *
 * <ul>
 * <li>{@code digest}: everything in the daily digest. Default for free users.</li>
 * <li>{@code high_immediate}: high severity at once, the rest in the digest. Default for premium users.</li>
 * <li>{@code immediate}: everything at once. Premium only.</li>
 * </ul>
 */
public enum AlertMode {
	DIGEST("digest"), HIGH_IMMEDIATE("high_immediate"), IMMEDIATE("immediate");

	/** A change this close to its vendor date counts as high (the severity table in collector-schema.md). */
	public static final int SOON_DAYS = 7;

	private final String value;

	AlertMode(String value) {
		this.value = value;
	}

	public String value() {
		return value;
	}

	public static AlertMode parse(String value) {
		for (AlertMode mode : values()) {
			if (mode.value.equals(value)) {
				return mode;
			}
		}
		throw new IllegalArgumentException("unknown alert mode " + value);
	}

	/** Whether a user on this plan may choose the mode. */
	public boolean allowedFor(boolean premium) {
		return premium || this != IMMEDIATE;
	}

	/**
	 * The mode that applies. No explicit choice follows the plan, so upgrading changes it with nothing to migrate.
	 * A premium-only choice falls back to high_immediate if the user is no longer premium.
	 */
	public static AlertMode effective(String chosen, boolean premium) {
		if (chosen == null) {
			return premium ? HIGH_IMMEDIATE : DIGEST;
		}
		AlertMode mode = parse(chosen);
		return mode.allowedFor(premium) ? mode : HIGH_IMMEDIATE;
	}

	/** Whether a change goes out at once rather than in the digest. */
	public boolean sendsImmediately(String severity, LocalDate effectiveDate, LocalDate today) {
		return switch (this) {
			case IMMEDIATE -> true;
			case DIGEST -> false;
			case HIGH_IMMEDIATE -> "high".equals(severity)
					|| (effectiveDate != null && !effectiveDate.isAfter(today.plusDays(SOON_DAYS)));
		};
	}
}

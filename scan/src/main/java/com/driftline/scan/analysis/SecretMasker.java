package com.driftline.scan.analysis;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Masks credentials in code before any of it is stored (decisions/0031). Keeps a short prefix so a reader can tell
 * what kind of value was there ({@code sk_live_[masked]}), never the value itself. Errs on the side of masking.
 */
public final class SecretMasker {

	private static final String MASK = "[masked]";

	private record Rule(Pattern pattern, int keepGroup) {
	}

	private static final List<Rule> RULES = List.of(
			// Stripe secret, restricted and publishable keys
			new Rule(Pattern.compile("\\b((?:sk|rk|pk)_(?:live|test)_)[A-Za-z0-9]{8,}"), 1),
			// OpenAI and Anthropic style keys (sk-..., sk-proj-..., sk-ant-...)
			new Rule(Pattern.compile("\\b(sk-(?:proj-|ant-)?)[A-Za-z0-9_\\-]{16,}"), 1),
			// Google API keys (Gemini)
			new Rule(Pattern.compile("\\b(AIza)[0-9A-Za-z_\\-]{30,}"), 1),
			// GitHub tokens
			new Rule(Pattern.compile("\\b(gh[pousr]_)[A-Za-z0-9]{30,}"), 1),
			new Rule(Pattern.compile("\\b(github_pat_)[A-Za-z0-9_]{20,}"), 1),
			// Slack tokens
			new Rule(Pattern.compile("\\b(xox[abposr]-)[A-Za-z0-9\\-]{10,}"), 1),
			// JWTs
			new Rule(Pattern.compile("\\b(eyJ)[A-Za-z0-9_\\-]{8,}\\.[A-Za-z0-9_\\-]{8,}\\.[A-Za-z0-9_\\-]{8,}"), 1),
			// Bearer tokens
			new Rule(Pattern.compile("(?i)(bearer\\s+)[A-Za-z0-9._~+/\\-]{16,}=*"), 1),
			// key = "value" assignments with a credential-like name
			new Rule(Pattern.compile("(?i)((?:api[_-]?key|secret|token|password|passwd)[\"']?\\s*[:=]\\s*[\"'`])(?![^\"'`]*\\[masked\\])[^\"'`\\s$]{8,}"), 1));

	private SecretMasker() {
	}

	public static String mask(String text) {
		if (text == null || text.isEmpty()) {
			return text;
		}
		String out = text;
		for (Rule rule : RULES) {
			Matcher m = rule.pattern().matcher(out);
			StringBuilder sb = new StringBuilder();
			while (m.find()) {
				m.appendReplacement(sb, Matcher.quoteReplacement(m.group(rule.keepGroup()) + MASK));
			}
			m.appendTail(sb);
			out = sb.toString();
		}
		return out;
	}

	/** URL text as stored: no query string or fragment (where keys usually travel), and masked. */
	public static String url(String text) {
		int cut = text.length();
		for (char c : new char[] { '?', '#' }) {
			int i = text.indexOf(c);
			if (i >= 0 && i < cut) {
				cut = i;
			}
		}
		return mask(text.substring(0, cut));
	}
}

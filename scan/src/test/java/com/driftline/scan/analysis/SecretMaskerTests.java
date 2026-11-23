package com.driftline.scan.analysis;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** decisions/0031: nothing that looks like a credential is stored from customer code. */
class SecretMaskerTests {

	@Test
	void credentialsAreMaskedKeepingOnlyTheirKind() {
		// Fake values shaped like real ones.
		assertThat(SecretMasker.mask("new Stripe('sk_live_51HxYzAbCdEfGhIjKlMnOp')")).isEqualTo("new Stripe('sk_live_[masked]')");
		assertThat(SecretMasker.mask("apiKey: 'sk-proj-abcdefghijklmnopqrstuvwxyz012345'")).contains("sk-proj-[masked]")
			.doesNotContain("abcdefghij");
		assertThat(SecretMasker.mask("key=AIzaSyA1234567890abcdefghijklmnopqrstuv")).isEqualTo("key=AIza[masked]");
		assertThat(SecretMasker.mask("auth: 'ghp_abcdefghijklmnopqrstuvwxyz0123456789'")).isEqualTo("auth: 'ghp_[masked]'");
		assertThat(SecretMasker.mask("github_pat_11ABCDEFG0123456789_abcdefghij")).isEqualTo("github_pat_[masked]");
		assertThat(SecretMasker.mask("token: 'xoxb-1234567890-abcdefghij'")).contains("xoxb-[masked]");
		assertThat(SecretMasker.mask("Authorization: `Bearer abcdef0123456789abcdef`")).isEqualTo("Authorization: `Bearer [masked]`");
		assertThat(SecretMasker.mask("eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTYifQ.c2lnbmF0dXJlLXZhbHVl")).isEqualTo("eyJ[masked]");
		assertThat(SecretMasker.mask("const password = \"hunter2hunter2\";")).isEqualTo("const password = \"[masked]\";");
	}

	@Test
	void ordinaryCodeIsLeftAlone() {
		for (String code : List.of("await stripe.customers.create({ email });", "const key = process.env.STRIPE_KEY!;",
				"apiKey: process.env.OPENAI_API_KEY", "const token = `${prefix}`;", "model: 'gemini-2.5-flash'",
				"fetch(`https://api.openai.com/v1/responses`, { method: 'POST' })", "const sk = 'sk-short';")) {
			assertThat(SecretMasker.mask(code)).as(code).isEqualTo(code);
		}
	}

	@Test
	void urlsLoseTheirQueryString() {
		assertThat(SecretMasker.url("https://generativelanguage.googleapis.com/v1beta/models/x:generateContent?key=AIzaSyA1234567890abcdefghijklmnopqrstuv"))
			.isEqualTo("https://generativelanguage.googleapis.com/v1beta/models/x:generateContent");
	}

	@Test
	void scannedHitsCarryAMaskedThreeLineSnippet() {
		var analyzer = new FileAnalyzer(TreeSitterLanguages.fromSystemProperty(), SdkCatalog.load("sdk").profiles(),
				List.of(FileAnalyzerTests.STRIPE), Map.of());
		var hits = analyzer.analyze("pay.ts", """
				import Stripe from 'stripe';
				const stripe = new Stripe('sk_live_51HxYzAbCdEfGhIjKlMnOp');
				export const pay = (email: string) =>
				  stripe.customers.create({ email });
				// end
				""");
		assertThat(hits).singleElement().satisfies(h -> assertThat(h.snippet()).isEqualTo("""
				export const pay = (email: string) =>
				  stripe.customers.create({ email });
				// end"""));
		var keyLine = analyzer.analyze("a.ts", "import Stripe from 'stripe';\nconst s = new Stripe('sk_test_abcdefghijklmnop'); s.customers.create();\n");
		assertThat(keyLine).singleElement().satisfies(h -> assertThat(h.snippet()).contains("sk_test_[masked]")
			.doesNotContain("abcdefghijklmnop"));
	}
}

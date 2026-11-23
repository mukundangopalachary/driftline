package com.driftline.scan.analysis;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

/** The generated tables shipped in src/main/resources/sdk, on code shaped like a real app. */
class RealTablesTests {

	@Test
	void shippedTablesResolveCommonCalls() {
		SdkCatalog catalog = SdkCatalog.load("sdk");
		assertThat(catalog.tables()).extracting(SdkTable::vendor).containsExactlyInAnyOrder("stripe", "openai", "github", "gemini");
		var analyzer = new FileAnalyzer(TreeSitterLanguages.fromSystemProperty(), catalog.profiles(), catalog.tables(),
				Map.of());
		var withSpec = new FileAnalyzer(TreeSitterLanguages.fromSystemProperty(), catalog.profiles(), catalog.tables(),
				Map.of("stripe", java.util.List.of("/v1/subscriptions/{subscription_exposed_id}")));
		assertThat(withSpec.analyze("a.ts", "import Stripe from 'stripe';\nconst s = new Stripe('k');\ns.subscriptions.update('sub_1');\n"))
			.as("the spec's spelling of the path when the spec is known")
			.extracting(UsageHit::path).containsExactly("/v1/subscriptions/{subscription_exposed_id}");

		var hits = analyzer.analyze("server/routes.ts", """
				import Stripe from 'stripe';
				import OpenAI from 'openai';
				import { Octokit } from 'octokit';

				const stripe = new Stripe(process.env.STRIPE_SECRET_KEY!);
				const openai = new OpenAI();
				const octokit = new Octokit({ auth: process.env.GITHUB_TOKEN });

				export async function upgrade(subscriptionId: string, price: string) {
				  await stripe.subscriptions.update(subscriptionId, { items: [{ price }] });
				  const session = await stripe.checkout.sessions.create({ mode: 'subscription' });
				  const summary = await openai.responses.create({ model: 'gpt-5', input: session.url });
				  await octokit.rest.issues.create({ owner: 'acme', repo: 'shop', title: summary.output_text });
				  await stripe.oauth.token({ grant_type: 'authorization_code', code: 'x' });
				}
				""");
		assertThat(hits).extracting(h -> h.line() + " " + h.httpMethod() + " " + h.path()).containsExactly(
				"10 POST /v1/subscriptions/{id}",
				"11 POST /v1/checkout/sessions",
				"12 POST /responses",
				"13 POST /repos/{owner}/{repo}/issues",
				"14 POST /oauth/token");
	}
}

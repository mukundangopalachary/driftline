package com.driftline.scan.analysis;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class FileAnalyzerTests {

	static FileAnalyzer analyzer;

	static final SdkTable STRIPE = new SdkTable("stripe", "stripe", "test", Map.of(
			"customers.create", new Endpoint("POST", "/v1/customers"),
			"customers.retrieve", new Endpoint("GET", "/v1/customers/{customer}"),
			"billingPortal.sessions.create", new Endpoint("POST", "/v1/billing_portal/sessions")));
	static final SdkTable OPENAI = new SdkTable("openai", "openai", "test", Map.of(
			"chat.completions.create", new Endpoint("POST", "/chat/completions"),
			"responses.create", new Endpoint("POST", "/responses"),
			"models.list", new Endpoint("GET", "/models")));
	static final SdkTable GITHUB = new SdkTable("github", "@octokit/plugin-rest-endpoint-methods", "test", Map.of(
			"repos.get", new Endpoint("GET", "/repos/{owner}/{repo}"),
			"rateLimit.get", new Endpoint("GET", "/rate_limit")));

	@BeforeAll
	static void setUp() {
		analyzer = new FileAnalyzer(TreeSitterLanguages.fromSystemProperty(), SdkCatalog.load("sdk").profiles(),
				List.of(STRIPE, OPENAI, GITHUB), Map.of(
						"stripe", List.of("/v1/customers", "/v1/customers/{customer}"),
						"openai", List.of("/responses", "/chat/completions")));
	}

	private static List<String> found(String file, String source) {
		return analyzer.analyze(file, source).stream()
			.map(h -> h.line() + " " + h.kind() + " " + h.vendor() + " " + h.httpMethod() + " " + h.path())
			.toList();
	}

	@Test
	void esmImportNewClientAndCalls() {
		assertThat(found("billing.ts", """
				import Stripe from 'stripe';
				const stripe = new Stripe(process.env.STRIPE_KEY!, { apiVersion: '2024-09-30.acacia' });
				export async function signUp(email: string) {
				  const customer = await stripe.customers.create({ email });
				  return stripe.billingPortal.sessions.create({ customer: customer.id });
				}
				""")).containsExactly(
				"4 sdk stripe POST /v1/customers",
				"5 sdk stripe POST /v1/billing_portal/sessions");
	}

	@Test
	void commonJsRequireCalledDirectly() {
		assertThat(found("legacy.js", """
				const stripe = require('stripe')(process.env.KEY);
				module.exports = (id) => stripe.customers.retrieve(id);
				""")).containsExactly("2 sdk stripe GET /v1/customers/{customer}");
		assertThat(found("legacy2.js", """
				const Stripe = require('stripe');
				const client = Stripe('sk_test');
				client.customers.create();
				""")).containsExactly("3 sdk stripe POST /v1/customers");
	}

	@Test
	void openAiClientsInClassesAndInline() {
		assertThat(found("ai.service.ts", """
				import OpenAI from 'openai';
				export class AiService {
				  private client = new OpenAI();
				  private other: OpenAI;
				  constructor() { this.other = new OpenAI({ apiKey: 'x' }); }
				  ask() { return this.client.chat.completions.create({ model: 'gpt-5', messages: [] }); }
				  answer() { return this.other.responses.create({ model: 'gpt-5', input: 'hi' }); }
				}
				export const models = () => new OpenAI().models.list();
				""")).containsExactly(
				"6 sdk openai POST /chat/completions",
				"7 sdk openai POST /responses",
				"9 sdk openai GET /models");
	}

	@Test
	void octokitWithAndWithoutTheRestPrefix() {
		assertThat(found("gh.ts", """
				import { Octokit } from '@octokit/rest';
				const octokit = new Octokit({ auth: token });
				await octokit.rest.repos.get({ owner, repo });
				await octokit.rateLimit.get();
				""")).containsExactly(
				"3 sdk github GET /repos/{owner}/{repo}",
				"4 sdk github GET /rate_limit");
	}

	@Test
	void simpleAliasesAreFollowed() {
		assertThat(found("alias.ts", """
				import Stripe from 'stripe';
				const stripe = new Stripe('k');
				const customers = stripe.customers;
				const { billingPortal } = stripe;
				customers.create();
				billingPortal.sessions.create();
				""")).containsExactly(
				"5 sdk stripe POST /v1/customers",
				"6 sdk stripe POST /v1/billing_portal/sessions");
	}

	@Test
	void vendorUrlsMatchTheSpecWithTheirHttpMethod() {
		assertThat(found("http.ts", """
				const r = await fetch('https://api.openai.com/v1/responses', { method: 'POST', body });
				const c = await axios.get(`https://api.stripe.com/v1/customers/${id}?expand[]=x`);
				const list = await fetch("https://api.stripe.com/v1/customers");
				const docs = 'https://api.stripe.com/docs/api';
				const unknown = got('https://api.openai.com/v1/chat/completions');
				""")).containsExactly(
				"1 url openai POST /responses",
				"2 url stripe GET /v1/customers/{customer}",
				"3 url stripe GET /v1/customers",
				"5 url openai null /chat/completions");
	}

	@Test
	void lookAlikesAreNotUsage() {
		assertThat(found("fake.ts", """
				const stripe = { customers: { create() { return 1; } } };
				stripe.customers.create();
				import Stripe from 'stripe';
				const real = new Stripe('k');
				real.customers.del('x');      // not in the table: ignored
				real.customers;               // not a call
				""")).isEmpty();
	}

	@Test
	void jsxFilesParseWithTheTsxDialect() {
		assertThat(found("Checkout.tsx", """
				import OpenAI from 'openai';
				const ai = new OpenAI();
				export const Button = () => <button onClick={() => ai.models.list()}>List</button>;
				""")).containsExactly("3 sdk openai GET /models");
	}
}

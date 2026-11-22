package com.driftline.scan.sdk;

import static org.assertj.core.api.Assertions.assertThat;

import com.driftline.scan.analysis.Endpoint;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Miniature copies of each SDK's generated code layout (checked against the real packages on 2026-11-22). */
class SdkTableGeneratorTests {

	@TempDir Path dir;

	private void write(String path, String content) throws Exception {
		Path file = dir.resolve(path);
		Files.createDirectories(file.getParent());
		Files.writeString(file, content);
	}

	@Test
	void pathParametersBecomeNamedPlaceholders() {
		assertThat(SdkTableGenerator.cleanPath("/v1/customers/${encodeURIComponent(id)}/sources/${sourceID}"))
			.isEqualTo("/v1/customers/{id}/sources/{sourceID}");
	}

	@Test
	void stripeResourcesAndNamespaces() throws Exception {
		write("package.json", "{\"name\": \"stripe\", \"version\": \"23.2.0\"}");
		write("cjs/resources/Customers.js", """
				class CustomerResource extends StripeResource_js_1.StripeResource {
				    del(id, params, options) {
				        return this._makeRequest('DELETE', `/v1/customers/${encodeURIComponent(id)}`, params, options);
				    }
				    create(params, options) {
				        return this._makeRequest('POST', '/v1/customers', params, options);
				    }
				}
				""");
		write("cjs/resources/BillingPortal/Sessions.js", """
				class SessionResource extends StripeResource_js_1.StripeResource {
				    create(params, options) {
				        return this._makeRequest('POST', '/v1/billing_portal/sessions', params, options);
				    }
				}
				""");
		write("cjs/resources.js", """
				const Sessions_js_1 = require("./resources/BillingPortal/Sessions.js");
				var Customers_js_2 = require("./resources/Customers.js");
				Object.defineProperty(exports, "Customers", { enumerable: true, get: function () { return Customers_js_2.CustomerResource; } });
				exports.BillingPortal = (0, ResourceNamespace_js_1.resourceNamespace)('billingPortal', {
				    Sessions: Sessions_js_1.SessionResource,
				});
				""");
		var table = SdkTableGenerator.generate("stripe", dir);
		assertThat(table.sdkVersion()).isEqualTo("23.2.0");
		assertThat(table.methods()).containsExactly(
				java.util.Map.entry("billingPortal.sessions.create", new Endpoint("POST", "/v1/billing_portal/sessions")),
				java.util.Map.entry("customers.create", new Endpoint("POST", "/v1/customers")),
				java.util.Map.entry("customers.del", new Endpoint("DELETE", "/v1/customers/{id}")));
		assertThat(SdkTableGenerator.unmatched(table, Set.of("POST /v1/customers", "DELETE /v1/customers/{customer}")))
			.containsExactly("billingPortal.sessions.create -> POST /v1/billing_portal/sessions");
	}

	@Test
	void openaiResourceTreeThroughReexportsAndPagers() throws Exception {
		write("package.json", "{\"name\": \"openai\", \"version\": \"7.62.0\"}");
		write("client.js", """
				const API = tslib_1.__importStar(require("./resources/index.js"));
				class OpenAI {
				    constructor() {
				        this.chat = new API.Chat(this);
				        this.vectorStores = new API.VectorStores(this);
				    }
				}
				""");
		write("resources/index.js", """
				tslib_1.__exportStar(require("./chat/index.js"), exports);
				var vector_stores_1 = require("./vector-stores.js");
				Object.defineProperty(exports, "VectorStores", { enumerable: true, get: function () { return vector_stores_1.VectorStores; } });
				""");
		write("resources/chat/index.js", """
				var chat_1 = require("./chat.js");
				Object.defineProperty(exports, "Chat", { enumerable: true, get: function () { return chat_1.Chat; } });
				""");
		write("resources/chat/chat.js", """
				const CompletionsAPI = tslib_1.__importStar(require("./completions/completions.js"));
				class Chat extends resource_1.APIResource {
				    constructor() {
				        super(...arguments);
				        this.completions = new CompletionsAPI.Completions(this._client);
				    }
				}
				""");
		write("resources/chat/completions/completions.js", """
				class Completions extends resource_1.APIResource {
				    create(body, options) {
				        return this._client
				            .post('/chat/completions', options);
				    }
				    retrieve(completionID, options) {
				        return this._client.get((0, path_1.path) `/chat/completions/${completionID}`, options);
				    }
				}
				""");
		write("resources/vector-stores.js", """
				class VectorStores extends resource_1.APIResource {
				    search(vectorStoreID, body, options) {
				        return this._client.getAPIList((0, path_1.path) `/vector_stores/${vectorStoreID}/search`, Page, { body, method: 'post', ...options });
				    }
				}
				""");
		var table = SdkTableGenerator.generate("openai", dir);
		assertThat(table.methods()).containsOnly(
				java.util.Map.entry("chat.completions.create", new Endpoint("POST", "/chat/completions")),
				java.util.Map.entry("chat.completions.retrieve", new Endpoint("GET", "/chat/completions/{completionID}")),
				java.util.Map.entry("vectorStores.search", new Endpoint("POST", "/vector_stores/{vectorStoreID}/search")));
	}

	@Test
	void octokitReadyTable() throws Exception {
		write("package.json", "{\"name\": \"@octokit/plugin-rest-endpoint-methods\", \"version\": \"18.0.0\"}");
		write("dist-src/generated/endpoints.js", """
				const Endpoints = {
				  rateLimit: {
				    get: ["GET /rate_limit"]
				  },
				  repos: {
				    get: ["GET /repos/{owner}/{repo}"],
				    addCollaborator: [
				      "PUT /repos/{owner}/{repo}/collaborators/{username}"
				    ],
				  },
				};
				""");
		var table = SdkTableGenerator.generate("github", dir);
		assertThat(table.methods()).containsOnly(
				java.util.Map.entry("rateLimit.get", new Endpoint("GET", "/rate_limit")),
				java.util.Map.entry("repos.get", new Endpoint("GET", "/repos/{owner}/{repo}")),
				java.util.Map.entry("repos.addCollaborator", new Endpoint("PUT", "/repos/{owner}/{repo}/collaborators/{username}")));
	}
}

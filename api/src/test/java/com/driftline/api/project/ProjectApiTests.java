package com.driftline.api.project;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.driftline.api.TestcontainersConfiguration;
import com.driftline.api.auth.AccessTokenService;
import com.driftline.api.user.User;
import com.driftline.api.user.UserRepository;
import com.driftline.api.vendor.Vendor;
import com.driftline.api.vendor.VendorRepository;
import jakarta.servlet.http.Cookie;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ProjectApiTests {

	@Autowired MockMvc mvc;
	@Autowired UserRepository users;
	@Autowired VendorRepository vendors;
	@Autowired ProjectRepository projects;
	@Autowired DeclaredUsageRepository usages;
	@Autowired AccessTokenService accessTokens;

	private record Login(User user, Cookie access) {
	}

	private Login login() {
		long githubId = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
		User user = users.save(new User(githubId, "octo-" + githubId, "Octo", null));
		return new Login(user, new Cookie("access_token", accessTokens.issue(user.getId()).value()));
	}

	private static MockHttpServletRequestBuilder withAuth(MockHttpServletRequestBuilder b, Login login) {
		return b.cookie(login.access(), new Cookie("XSRF-TOKEN", "t")).header("X-XSRF-TOKEN", "t");
	}

	private String createProject(Login login, String name) throws Exception {
		String body = mvc.perform(withAuth(post("/api/projects"), login)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"" + name + "\"}"))
			.andExpect(status().isCreated())
			.andReturn().getResponse().getContentAsString();
		return com.jayway.jsonpath.JsonPath.read(body, "$.id");
	}

	private UUID anyVendor() {
		return vendors.findAllByOrderByNameAsc().getFirst().getId();
	}

	private String declareBody(UUID vendorId, String version) {
		return "{\"vendorId\":\"" + vendorId + "\",\"apiVersion\":\"" + version + "\"}";
	}

	// ---- vendors ----

	@Test
	void vendorListIsSeededAndSorted() throws Exception {
		Login me = login();
		mvc.perform(withAuth(get("/api/vendors"), me))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(8))
			.andExpect(jsonPath("$[0].name").value("Anthropic"));
	}

	@Test
	void vendorListNeedsLogin() throws Exception {
		mvc.perform(get("/api/vendors")).andExpect(status().isUnauthorized());
	}

	// ---- projects ----

	@Test
	void createListGetDeleteProject() throws Exception {
		Login me = login();
		String id = createProject(me, "Billing service");

		mvc.perform(withAuth(get("/api/projects"), me))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(1))
			.andExpect(jsonPath("$[0].name").value("Billing service"))
			.andExpect(jsonPath("$[0].declaredCount").value(0));
		mvc.perform(withAuth(get("/api/projects/" + id), me)).andExpect(status().isOk());

		mvc.perform(withAuth(delete("/api/projects/" + id), me)).andExpect(status().isNoContent());
		mvc.perform(withAuth(get("/api/projects/" + id), me)).andExpect(status().isNotFound());
	}

	@Test
	void nameIsTrimmedAndBlankOrTooLongIsRejected() throws Exception {
		Login me = login();
		mvc.perform(withAuth(post("/api/projects"), me).contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"  Spaced  \"}"))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.name").value("Spaced"));
		mvc.perform(withAuth(post("/api/projects"), me).contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"   \"}"))
			.andExpect(status().isBadRequest());
		mvc.perform(withAuth(post("/api/projects"), me).contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"" + "x".repeat(101) + "\"}"))
			.andExpect(status().isBadRequest());
	}

	@Test
	void duplicateProjectNameIs409ButDifferentUsersMayShareNames() throws Exception {
		Login a = login();
		Login b = login();
		createProject(a, "Shared name");
		mvc.perform(withAuth(post("/api/projects"), a).contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"Shared name\"}"))
			.andExpect(status().isConflict());
		createProject(b, "Shared name");
	}

	@Test
	void projectsRequireLoginAndCsrf() throws Exception {
		mvc.perform(get("/api/projects")).andExpect(status().isUnauthorized());
		Login me = login();
		mvc.perform(post("/api/projects").cookie(me.access()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"name\":\"No csrf\"}"))
			.andExpect(status().isForbidden());
	}

	@Test
	void anotherUsersProjectIs404EverywhereAndListsAreSeparate() throws Exception {
		Login owner = login();
		Login other = login();
		String id = createProject(owner, "Private");

		mvc.perform(withAuth(get("/api/projects/" + id), other)).andExpect(status().isNotFound());
		mvc.perform(withAuth(delete("/api/projects/" + id), other)).andExpect(status().isNotFound());
		mvc.perform(withAuth(get("/api/projects/" + id + "/usage"), other)).andExpect(status().isNotFound());
		mvc.perform(withAuth(post("/api/projects/" + id + "/usage"), other).contentType(MediaType.APPLICATION_JSON)
				.content(declareBody(anyVendor(), "v1")))
			.andExpect(status().isNotFound());
		mvc.perform(withAuth(get("/api/projects"), other))
			.andExpect(jsonPath("$.length()").value(0));
		assertThat(projects.findById(UUID.fromString(id))).isPresent();
	}

	@Test
	void unknownProjectIdIs404() throws Exception {
		Login me = login();
		mvc.perform(withAuth(get("/api/projects/" + UUID.randomUUID()), me)).andExpect(status().isNotFound());
	}

	// ---- declared usage ----

	@Test
	void declareListAndRemoveUsage() throws Exception {
		Login me = login();
		String id = createProject(me, "Checkout");
		Vendor stripe = vendors.findAllByOrderByNameAsc().stream()
			.filter(v -> v.getSlug().equals("stripe")).findFirst().orElseThrow();

		String created = mvc.perform(withAuth(post("/api/projects/" + id + "/usage"), me)
				.contentType(MediaType.APPLICATION_JSON)
				.content(declareBody(stripe.getId(), " 2024-06-20 ")))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.vendorSlug").value("stripe"))
			.andExpect(jsonPath("$.apiVersion").value("2024-06-20"))
			.andReturn().getResponse().getContentAsString();
		String usageId = com.jayway.jsonpath.JsonPath.read(created, "$.id");

		mvc.perform(withAuth(get("/api/projects/" + id + "/usage"), me))
			.andExpect(jsonPath("$.length()").value(1))
			.andExpect(jsonPath("$[0].vendorName").value("Stripe"));
		mvc.perform(withAuth(get("/api/projects/" + id), me))
			.andExpect(jsonPath("$.declaredCount").value(1));

		mvc.perform(withAuth(delete("/api/projects/" + id + "/usage/" + usageId), me))
			.andExpect(status().isNoContent());
		mvc.perform(withAuth(get("/api/projects/" + id + "/usage"), me))
			.andExpect(jsonPath("$.length()").value(0));
		mvc.perform(withAuth(delete("/api/projects/" + id + "/usage/" + usageId), me))
			.andExpect(status().isNotFound());
	}

	@Test
	void duplicateDeclarationIs409ButAnotherVersionIsAllowed() throws Exception {
		Login me = login();
		String id = createProject(me, "Dupes");
		UUID vendor = anyVendor();
		String url = "/api/projects/" + id + "/usage";
		mvc.perform(withAuth(post(url), me).contentType(MediaType.APPLICATION_JSON).content(declareBody(vendor, "v1")))
			.andExpect(status().isCreated());
		mvc.perform(withAuth(post(url), me).contentType(MediaType.APPLICATION_JSON).content(declareBody(vendor, "v1")))
			.andExpect(status().isConflict());
		mvc.perform(withAuth(post(url), me).contentType(MediaType.APPLICATION_JSON).content(declareBody(vendor, "v2")))
			.andExpect(status().isCreated());
	}

	@Test
	void declareRejectsUnknownVendorAndBadInput() throws Exception {
		Login me = login();
		String id = createProject(me, "Bad input");
		String url = "/api/projects/" + id + "/usage";
		mvc.perform(withAuth(post(url), me).contentType(MediaType.APPLICATION_JSON)
				.content(declareBody(UUID.randomUUID(), "v1")))
			.andExpect(status().isBadRequest());
		mvc.perform(withAuth(post(url), me).contentType(MediaType.APPLICATION_JSON)
				.content(declareBody(anyVendor(), "  ")))
			.andExpect(status().isBadRequest());
		mvc.perform(withAuth(post(url), me).contentType(MediaType.APPLICATION_JSON)
				.content("{\"apiVersion\":\"v1\"}"))
			.andExpect(status().isBadRequest());
	}

	@Test
	void deletingAProjectRemovesItsDeclarations() throws Exception {
		Login me = login();
		String id = createProject(me, "Cascade");
		mvc.perform(withAuth(post("/api/projects/" + id + "/usage"), me).contentType(MediaType.APPLICATION_JSON)
				.content(declareBody(anyVendor(), "v1")))
			.andExpect(status().isCreated());
		long before = usages.count();
		mvc.perform(withAuth(delete("/api/projects/" + id), me)).andExpect(status().isNoContent());
		assertThat(usages.count()).isEqualTo(before - 1);
	}

	@Test
	void deletingAUserRemovesTheirProjects() throws Exception {
		Login me = login();
		String id = createProject(me, "Gone with user");
		users.deleteById(me.user().getId());
		users.flush();
		assertThat(projects.findById(UUID.fromString(id))).isEmpty();
	}
}

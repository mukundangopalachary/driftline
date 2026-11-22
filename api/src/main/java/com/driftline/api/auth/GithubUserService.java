package com.driftline.api.auth;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.client.userinfo.DefaultOAuth2UserService;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Loads the GitHub profile as usual, then adds the primary verified email (decisions/0025), which needs the
 * {@code user:email} scope and a separate call: the profile's own email field is empty when the user keeps it
 * private. If the call fails, login still works and the user simply has no email for alerts.
 */
public class GithubUserService implements OAuth2UserService<OAuth2UserRequest, OAuth2User> {

	public static final String PRIMARY_EMAIL = "driftline_primary_email";

	private static final Logger log = LoggerFactory.getLogger(GithubUserService.class);

	record GithubEmail(String email, boolean primary, boolean verified) {
	}

	private final OAuth2UserService<OAuth2UserRequest, OAuth2User> delegate;
	private final RestClient github;

	public GithubUserService(RestClient.Builder builder, String apiBaseUrl) {
		this(new DefaultOAuth2UserService(), builder.baseUrl(apiBaseUrl).build());
	}

	GithubUserService(OAuth2UserService<OAuth2UserRequest, OAuth2User> delegate, RestClient github) {
		this.delegate = delegate;
		this.github = github;
	}

	@Override
	public OAuth2User loadUser(OAuth2UserRequest request) throws OAuth2AuthenticationException {
		OAuth2User user = delegate.loadUser(request);
		String email = primaryVerifiedEmail(request.getAccessToken().getTokenValue());
		if (email == null) {
			return user;
		}
		Map<String, Object> attributes = new HashMap<>(user.getAttributes());
		attributes.put(PRIMARY_EMAIL, email);
		return new DefaultOAuth2User(user.getAuthorities(), attributes, "id");
	}

	public String primaryVerifiedEmail(String accessToken) {
		try {
			List<GithubEmail> emails = github.get()
				.uri("/user/emails")
				.header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
				.header(HttpHeaders.ACCEPT, "application/vnd.github+json")
				.retrieve()
				.body(new ParameterizedTypeReference<List<GithubEmail>>() {
				});
			if (emails == null) {
				return null;
			}
			return emails.stream()
				.filter(e -> e.primary() && e.verified() && e.email() != null)
				.map(GithubEmail::email)
				.findFirst()
				.orElse(null);
		}
		catch (RestClientException ex) {
			log.warn("could not read the GitHub user's emails, alerts will have no email address: {}", ex.getMessage());
			return null;
		}
	}
}

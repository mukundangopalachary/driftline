package com.driftline.api.github;

import com.nimbusds.jose.JWSVerifier;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A stand-in for api.github.com with the four endpoints Driftline uses. It checks the app JWT the way GitHub does
 * (RS256 signature with the app's public key, issuer the App ID, at most 10 minutes) and the installation token.
 */
final class FakeGithub {

	static final String APP_ID = "424242";
	static final KeyPair KEYS = generate();
	static final FakeGithub INSTANCE = new FakeGithub();

	record Account(long id, String login, String type) {
	}

	record Repo(String owner, String name, String defaultBranch, String headSha) {
	}

	final Map<Long, Account> installations = new ConcurrentHashMap<>();
	final Map<Long, List<Repo>> repos = new ConcurrentHashMap<>();
	final List<String> rejected = new ArrayList<>();
	private final HttpServer server;

	private FakeGithub() {
		try {
			server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		}
		catch (IOException ex) {
			throw new IllegalStateException(ex);
		}
		server.createContext("/", this::handle);
		server.start();
	}

	String url() {
		return "http://127.0.0.1:" + server.getAddress().getPort();
	}

	private static KeyPair generate() {
		try {
			KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
			generator.initialize(2048);
			return generator.generateKeyPair();
		}
		catch (Exception ex) {
			throw new IllegalStateException(ex);
		}
	}

	/** The private key as GitHub hands it out: PKCS#1 PEM, then base64 as stored in .env. */
	static String privateKeyB64() {
		byte[] pkcs8 = KEYS.getPrivate().getEncoded();
		// For a 2048-bit key the PKCS#1 key starts after the 26-byte PKCS#8 header.
		byte[] pkcs1 = java.util.Arrays.copyOfRange(pkcs8, 26, pkcs8.length);
		String pem = "-----BEGIN RSA PRIVATE KEY-----\n" + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(pkcs1)
				+ "\n-----END RSA PRIVATE KEY-----\n";
		return Base64.getEncoder().encodeToString(pem.getBytes(StandardCharsets.US_ASCII));
	}

	private static final Pattern INSTALLATION = Pattern.compile("^/app/installations/(\\d+)$");
	private static final Pattern TOKEN = Pattern.compile("^/app/installations/(\\d+)/access_tokens$");
	private static final Pattern COMMIT = Pattern.compile("^/repos/([^/]+)/([^/]+)/commits/([^/]+)$");

	private void handle(HttpExchange exchange) throws IOException {
		String path = exchange.getRequestURI().getPath();
		String auth = exchange.getRequestHeaders().getFirst("Authorization");
		Matcher m;
		if ((m = INSTALLATION.matcher(path)).matches() && validAppJwt(auth)) {
			Account account = installations.get(Long.parseLong(m.group(1)));
			if (account == null) {
				send(exchange, 404, "{\"message\":\"Not Found\"}");
				return;
			}
			send(exchange, 200, "{\"id\":" + m.group(1) + ",\"account\":{\"id\":" + account.id() + ",\"login\":\""
					+ account.login() + "\",\"type\":\"" + account.type() + "\"}}");
		}
		else if ((m = TOKEN.matcher(path)).matches() && validAppJwt(auth)) {
			send(exchange, 201, "{\"token\":\"ghs_" + m.group(1) + "\",\"expires_at\":\""
					+ Instant.now().plusSeconds(3600) + "\"}");
		}
		else if (path.equals("/installation/repositories") && installationOf(auth) != null) {
			StringBuilder body = new StringBuilder("{\"repositories\":[");
			List<Repo> list = repos.getOrDefault(installationOf(auth), List.of());
			for (int i = 0; i < list.size(); i++) {
				Repo r = list.get(i);
				body.append(i == 0 ? "" : ",").append("{\"name\":\"").append(r.name()).append("\",\"private\":true,")
					.append("\"default_branch\":\"").append(r.defaultBranch()).append("\",\"owner\":{\"login\":\"")
					.append(r.owner()).append("\"}}");
			}
			send(exchange, 200, body.append("]}").toString());
		}
		else if ((m = COMMIT.matcher(path)).matches() && installationOf(auth) != null) {
			for (Repo r : repos.getOrDefault(installationOf(auth), List.of())) {
				if (r.owner().equals(m.group(1)) && r.name().equals(m.group(2)) && r.defaultBranch().equals(m.group(3))) {
					send(exchange, 200, r.headSha());
					return;
				}
			}
			send(exchange, 404, "{}");
		}
		else {
			rejected.add(exchange.getRequestMethod() + " " + path);
			send(exchange, 401, "{\"message\":\"Bad credentials\"}");
		}
	}

	private static boolean validAppJwt(String header) {
		try {
			SignedJWT jwt = SignedJWT.parse(header.substring("Bearer ".length()));
			JWSVerifier verifier = new RSASSAVerifier((RSAPublicKey) KEYS.getPublic());
			var claims = jwt.getJWTClaimsSet();
			long lifetime = claims.getExpirationTime().getTime() - claims.getIssueTime().getTime();
			return jwt.verify(verifier) && APP_ID.equals(claims.getIssuer()) && lifetime <= 10 * 60 * 1000
					&& claims.getExpirationTime().after(new java.util.Date());
		}
		catch (Exception ex) {
			return false;
		}
	}

	private static Long installationOf(String header) {
		if (header == null || !header.startsWith("Bearer ghs_")) {
			return null;
		}
		return Long.parseLong(header.substring("Bearer ghs_".length()));
	}

	private static void send(HttpExchange exchange, int status, String body) throws IOException {
		byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().add("Content-Type", "application/json");
		exchange.sendResponseHeaders(status, bytes.length);
		exchange.getResponseBody().write(bytes);
		exchange.close();
	}
}

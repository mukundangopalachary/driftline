package com.driftline.scan.worker;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Downloads a commit's source from GitHub as the Driftline GitHub App (decisions/0026, 0028):
 * an app JWT (RS256, issuer the App ID, 9 minutes), exchanged for an installation token, then
 * {@code GET /repos/{owner}/{repo}/tarball/{sha}}, which redirects to a short-lived download link. The download
 * is streamed to disk and stopped at the size limit. A fresh token per scan: scans are minutes apart.
 */
public class GithubArchiveSource implements ArchiveSource {

	private static final Pattern TOKEN = Pattern.compile("\"token\"\\s*:\\s*\"([^\"]+)\"");

	private final String apiUrl;
	private final String appId;
	private final PrivateKey key;
	private final HttpClient http = HttpClient.newBuilder()
		.followRedirects(HttpClient.Redirect.NORMAL)
		.connectTimeout(Duration.ofSeconds(20))
		.build();

	public GithubArchiveSource(String apiUrl, String appId, String privateKeyB64) {
		this.apiUrl = apiUrl.replaceAll("/+$", "");
		this.appId = appId;
		this.key = parseKey(privateKeyB64);
	}

	@Override
	public void fetch(Repository repository, String commitSha, Path target, long maxBytes) throws IOException {
		if (repository.installationId() == null) {
			throw new IOException("repository has no GitHub App installation");
		}
		String token = installationToken(repository.installationId());
		HttpRequest request = HttpRequest.newBuilder(URI.create(apiUrl + "/repos/" + repository.owner() + "/"
				+ repository.name() + "/tarball/" + commitSha))
			.header("Authorization", "Bearer " + token)
			.header("Accept", "application/vnd.github+json")
			.header("X-GitHub-Api-Version", "2022-11-28")
			.timeout(Duration.ofMinutes(5))
			.GET()
			.build();
		HttpResponse<InputStream> response = send(request, HttpResponse.BodyHandlers.ofInputStream());
		try (InputStream in = response.body(); OutputStream out = Files.newOutputStream(target)) {
			if (response.statusCode() != 200) {
				throw new IOException("GitHub answered " + response.statusCode() + " for the tarball");
			}
			byte[] buffer = new byte[64 * 1024];
			long total = 0;
			int n;
			while ((n = in.read(buffer)) > 0) {
				total += n;
				if (total > maxBytes) {
					throw new IOException("archive is larger than " + maxBytes + " bytes");
				}
				out.write(buffer, 0, n);
			}
		}
	}

	private String installationToken(long installationId) throws IOException {
		HttpRequest request = HttpRequest.newBuilder(URI.create(apiUrl + "/app/installations/" + installationId
				+ "/access_tokens"))
			.header("Authorization", "Bearer " + appJwt())
			.header("Accept", "application/vnd.github+json")
			.timeout(Duration.ofSeconds(30))
			.POST(HttpRequest.BodyPublishers.noBody())
			.build();
		HttpResponse<String> response = send(request, HttpResponse.BodyHandlers.ofString());
		Matcher m = TOKEN.matcher(response.body());
		if (response.statusCode() != 201 || !m.find()) {
			throw new IOException("GitHub refused an installation token (" + response.statusCode() + ")");
		}
		return m.group(1);
	}

	String appJwt() {
		long now = Instant.now().getEpochSecond();
		String header = b64("{\"alg\":\"RS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
		String claims = b64(("{\"iat\":" + (now - 60) + ",\"exp\":" + (now + 540) + ",\"iss\":\"" + appId + "\"}")
			.getBytes(StandardCharsets.UTF_8));
		try {
			Signature signature = Signature.getInstance("SHA256withRSA");
			signature.initSign(key);
			signature.update((header + "." + claims).getBytes(StandardCharsets.US_ASCII));
			return header + "." + claims + "." + b64(signature.sign());
		}
		catch (GeneralSecurityException ex) {
			throw new IllegalStateException("cannot sign the GitHub App JWT", ex);
		}
	}

	private <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler) throws IOException {
		try {
			return http.send(request, handler);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IOException("interrupted", ex);
		}
	}

	private static String b64(byte[] bytes) {
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	/** GitHub keys are PKCS#1; wrapped into PKCS#8 for Java (same as the API's GithubAppKeys). */
	static PrivateKey parseKey(String pemBase64) {
		String pem = new String(Base64.getDecoder().decode(pemBase64.trim()), StandardCharsets.US_ASCII);
		boolean pkcs1 = pem.contains("BEGIN RSA PRIVATE KEY");
		byte[] der = Base64.getDecoder().decode(pem.replaceAll("-----(BEGIN|END) [A-Z ]+-----", "").replaceAll("\\s", ""));
		try {
			return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(pkcs1 ? wrap(der) : der));
		}
		catch (GeneralSecurityException ex) {
			throw new IllegalArgumentException("GITHUB_APP_PRIVATE_KEY_B64 is not an RSA private key", ex);
		}
	}

	private static byte[] wrap(byte[] pkcs1) {
		byte[] algorithm = { 0x30, 0x0d, 0x06, 0x09, 0x2a, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xf7, 0x0d, 0x01, 0x01,
				0x01, 0x05, 0x00 };
		ByteArrayOutputStream inner = new ByteArrayOutputStream();
		inner.writeBytes(new byte[] { 0x02, 0x01, 0x00 });
		inner.writeBytes(algorithm);
		inner.write(0x04);
		inner.writeBytes(length(pkcs1.length));
		inner.writeBytes(pkcs1);
		ByteArrayOutputStream outer = new ByteArrayOutputStream();
		outer.write(0x30);
		outer.writeBytes(length(inner.size()));
		outer.writeBytes(inner.toByteArray());
		return outer.toByteArray();
	}

	private static byte[] length(int n) {
		if (n < 0x80) {
			return new byte[] { (byte) n };
		}
		if (n < 0x100) {
			return new byte[] { (byte) 0x81, (byte) n };
		}
		if (n < 0x10000) {
			return new byte[] { (byte) 0x82, (byte) (n >> 8), (byte) n };
		}
		return new byte[] { (byte) 0x83, (byte) (n >> 16), (byte) (n >> 8), (byte) n };
	}
}

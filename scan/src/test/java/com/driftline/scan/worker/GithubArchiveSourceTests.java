package com.driftline.scan.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Arrays;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GithubArchiveSourceTests {

	@TempDir Path dir;
	HttpServer server;
	KeyPair keys;
	final AtomicReference<String> tarballAuth = new AtomicReference<>();
	byte[] archive = "fake tar.gz bytes".getBytes(StandardCharsets.UTF_8);

	@BeforeEach
	void start() throws Exception {
		KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
		generator.initialize(2048);
		keys = generator.generateKeyPair();
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/app/installations/77/access_tokens", ex -> {
			String jwt = ex.getRequestHeaders().getFirst("Authorization").substring("Bearer ".length());
			if (!verifies(jwt)) {
				send(ex, 401, "{}".getBytes());
				return;
			}
			send(ex, 201, "{\"token\": \"ghs_77\", \"expires_at\": \"2099-01-01T00:00:00Z\"}".getBytes());
		});
		server.createContext("/repos/octo/shop/tarball/", ex -> {
			tarballAuth.set(ex.getRequestHeaders().getFirst("Authorization"));
			ex.getResponseHeaders().add("Location", "http://127.0.0.1:" + server.getAddress().getPort() + "/codeload/x.tar.gz");
			ex.sendResponseHeaders(302, -1);
			ex.close();
		});
		server.createContext("/codeload/", ex -> send(ex, 200, archive));
		server.start();
	}

	@AfterEach
	void stop() {
		server.stop(0);
	}

	private boolean verifies(String jwt) {
		try {
			String[] parts = jwt.split("\\.");
			Signature signature = Signature.getInstance("SHA256withRSA");
			signature.initVerify(keys.getPublic());
			signature.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
			String claims = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
			return signature.verify(Base64.getUrlDecoder().decode(parts[2])) && claims.contains("\"iss\":\"5876\"");
		}
		catch (Exception ex) {
			return false;
		}
	}

	private static void send(HttpExchange ex, int status, byte[] body) throws IOException {
		ex.sendResponseHeaders(status, body.length);
		ex.getResponseBody().write(body);
		ex.close();
	}

	private String pkcs1KeyB64() {
		byte[] pkcs8 = keys.getPrivate().getEncoded();
		byte[] pkcs1 = Arrays.copyOfRange(pkcs8, 26, pkcs8.length);
		String pem = "-----BEGIN RSA PRIVATE KEY-----\n" + Base64.getMimeEncoder().encodeToString(pkcs1)
				+ "\n-----END RSA PRIVATE KEY-----\n";
		return Base64.getEncoder().encodeToString(pem.getBytes(StandardCharsets.US_ASCII));
	}

	private GithubArchiveSource source() {
		return new GithubArchiveSource("http://127.0.0.1:" + server.getAddress().getPort(), "5876", pkcs1KeyB64());
	}

	@Test
	void downloadsTheCommitTarballWithAnInstallationToken() throws Exception {
		Path target = dir.resolve("a.tar.gz");
		source().fetch(new ArchiveSource.Repository("github", "octo", "shop", 77L), "a".repeat(40), target, 1_000);
		assertThat(Files.readAllBytes(target)).isEqualTo(archive);
		assertThat(tarballAuth.get()).isEqualTo("Bearer ghs_77");
	}

	@Test
	void stopsAtTheArchiveSizeLimit() {
		archive = new byte[5_000];
		assertThatThrownBy(() -> source().fetch(new ArchiveSource.Repository("github", "octo", "shop", 77L),
				"a".repeat(40), dir.resolve("b.tar.gz"), 1_000))
			.isInstanceOf(IOException.class).hasMessageContaining("larger than 1000");
	}

	@Test
	void aRepositoryWithoutAnInstallationIsRefused() {
		assertThatThrownBy(() -> source().fetch(new ArchiveSource.Repository("github", "octo", "shop", null),
				"a".repeat(40), dir.resolve("c.tar.gz"), 1_000))
			.isInstanceOf(IOException.class);
	}
}

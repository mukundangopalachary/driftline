package com.driftline.api.github;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;

/**
 * Reads the GitHub App private key: base64 of the downloaded .pem, as stored in .env. GitHub issues keys as
 * PKCS#1 ({@code BEGIN RSA PRIVATE KEY}), which Java cannot read directly, so they are wrapped into PKCS#8 here.
 * PKCS#8 ({@code BEGIN PRIVATE KEY}) is accepted as is.
 */
public final class GithubAppKeys {

	// AlgorithmIdentifier for rsaEncryption (1.2.840.113549.1.1.1) with NULL parameters.
	private static final byte[] RSA_ALGORITHM = { 0x30, 0x0d, 0x06, 0x09, 0x2a, (byte) 0x86, 0x48, (byte) 0x86,
			(byte) 0xf7, 0x0d, 0x01, 0x01, 0x01, 0x05, 0x00 };

	private GithubAppKeys() {
	}

	public static RSAPrivateCrtKey parse(String pemBase64) {
		String pem = new String(Base64.getDecoder().decode(pemBase64.trim()), StandardCharsets.US_ASCII);
		boolean pkcs1 = pem.contains("BEGIN RSA PRIVATE KEY");
		String body = pem.replaceAll("-----(BEGIN|END) [A-Z ]+-----", "").replaceAll("\\s", "");
		byte[] der = Base64.getDecoder().decode(body);
		byte[] pkcs8 = pkcs1 ? wrap(der) : der;
		try {
			return (RSAPrivateCrtKey) KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
		}
		catch (GeneralSecurityException | ClassCastException ex) {
			throw new IllegalArgumentException("GITHUB_APP_PRIVATE_KEY_B64 is not an RSA private key", ex);
		}
	}

	/** PrivateKeyInfo ::= SEQUENCE { version INTEGER 0, algorithm, privateKey OCTET STRING }. */
	private static byte[] wrap(byte[] pkcs1) {
		ByteArrayOutputStream inner = new ByteArrayOutputStream();
		inner.writeBytes(new byte[] { 0x02, 0x01, 0x00 });
		inner.writeBytes(RSA_ALGORITHM);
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

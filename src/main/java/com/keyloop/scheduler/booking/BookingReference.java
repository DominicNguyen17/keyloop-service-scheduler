package com.keyloop.scheduler.booking;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * The guest's key to a booking: 128 random bits as 22 Base64url characters. The token is returned once; only its
 * SHA-256 hash is stored. A fast hash is enough because 128 random bits cannot be guessed (design §4).
 */
public record BookingReference(String token, byte[] hash) {

	private static final SecureRandom RANDOM = new SecureRandom();

	private static final Base64.Encoder BASE64URL = Base64.getUrlEncoder().withoutPadding();

	public static BookingReference generate() {
		byte[] bytes = new byte[16];
		RANDOM.nextBytes(bytes);
		String token = BASE64URL.encodeToString(bytes);
		return new BookingReference(token, hashOf(token));
	}

	/** SHA-256 of the token's UTF-8 bytes; used for lookup too, whatever text the client sends. */
	public static byte[] hashOf(String token) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
		}
		catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("SHA-256 is required on every Java platform", ex);
		}
	}

}

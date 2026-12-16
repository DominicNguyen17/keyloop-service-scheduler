package com.keyloop.scheduler.booking;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The booking reference is the guest's only key to their booking: 128 random bits as 22 Base64url characters,
 * returned once. Only SHA-256 of its UTF-8 bytes is stored.
 */
class BookingReferenceTest {

	@Test
	void shouldGenerateTwentyTwoBase64UrlCharactersWithoutPadding() {
		// When
		BookingReference reference = BookingReference.generate();

		// Then — 22 unpadded Base64url characters encode exactly 16 bytes (128 bits)
		assertThat(reference.token()).matches("^[A-Za-z0-9_-]{22}$");
		assertThat(Base64.getUrlDecoder().decode(reference.token())).hasSize(16);
	}

	@Test
	void shouldGenerateADifferentTokenEveryTime() {
		// Given
		Set<String> tokens = new HashSet<>();

		// When
		for (int i = 0; i < 1000; i++) {
			tokens.add(BookingReference.generate().token());
		}

		// Then
		assertThat(tokens).hasSize(1000);
	}

	@Test
	void shouldHashTheTokenWithSha256OfItsUtf8Bytes() throws Exception {
		// Given
		BookingReference reference = BookingReference.generate();
		byte[] expected = sha256(reference.token());

		// When
		byte[] hash = reference.hash();

		// Then
		assertThat(hash).hasSize(32).isEqualTo(expected);
		assertThat(BookingReference.hashOf(reference.token())).isEqualTo(expected);
	}

	@Test
	void shouldHashAnyTokenTheSameWayForLookup() throws Exception {
		// Given — a lookup hashes whatever the client sends, valid or not
		String token = "q8Zt3VbN1xKc7LmP2rYw4A";

		// When
		byte[] hash = BookingReference.hashOf(token);

		// Then
		assertThat(hash).isEqualTo(sha256(token));
		assertThat(BookingReference.hashOf("1")).isEqualTo(sha256("1")).isNotEqualTo(hash);
	}

	private static byte[] sha256(String token) throws Exception {
		return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
	}

}

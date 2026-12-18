package com.keyloop.scheduler.customer;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * Phone numbers are the customer's matching key, so every format of one number must give the same E.164 value.
 * A number without a country code is read in the dealership's country; one with a code keeps it.
 */
class PhoneNumberNormalizerTest {

	@ParameterizedTest(name = "{0} read in {1} -> {2}")
	@CsvSource(delimiter = '|', textBlock = """
			07400 123456     | GB | +447400123456
			+44 7400 123456  | GB | +447400123456
			07400123456      | GB | +447400123456
			+447400123456    | DE | +447400123456
			0151 23456789    | DE | +4915123456789
			+49 151 23456789 | DE | +4915123456789
			+4915123456789   | GB | +4915123456789
			07400 111222     | GB | +447400111222
			07400 333444     | GB | +447400333444
			""")
	void shouldNormaliseToE164UsingTheCountryOnlyForNationalNumbers(String raw, String country, String expected) {
		// When
		String e164 = PhoneNumberNormalizer.toE164(raw, country);

		// Then
		assertThat(e164).isEqualTo(expected);
	}

	/** libphonenumber is lenient: design doc §2 records this as an assumption, and this test pins it. */
	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = { "07400 111222 ext 5", "call me 07400 111222", "(07400) 111-222" })
	void shouldIgnoreAnExtensionAndTextAroundTheNumber(String raw) {
		// When
		String e164 = PhoneNumberNormalizer.toE164(raw, "GB");

		// Then
		assertThat(e164).isEqualTo("+447400111222");
	}

	/** The demo data must pass the same validation as a booking, or a returning demo customer could never match. */
	@ParameterizedTest(name = "seeded {0} ({1})")
	@CsvSource(delimiter = '|', textBlock = """
			+447400123456  | GB
			+447400654321  | GB
			+4915123456789 | DE
			""")
	void shouldAcceptEverySeededPhoneUnchanged(String seeded, String country) {
		// When
		String e164 = PhoneNumberNormalizer.toE164(seeded, country);

		// Then
		assertThat(e164).isEqualTo(seeded);
	}

	/** A national number was read in the given country, so the message names it. */
	@ParameterizedTest(name = "{0} read in {1}")
	@CsvSource(delimiter = '|', textBlock = """
			12345             | GB
			abc               | GB
			07400 1234567     | GB
			12345             | DE
			030 1234567890123 | DE
			""")
	void shouldRejectInvalidNationalNumbersNamingTheInputAndCountry(String raw, String country) {
		// When / Then — the last row is valid for libphonenumber, but its E.164 form has more than 15 digits
		assertThatIllegalArgumentException()
			.isThrownBy(() -> PhoneNumberNormalizer.toE164(raw, country))
			.withMessage("'%s' is not a valid phone number for %s", raw, country);
	}

	/** The number carries its own country code, so the given country was not used and is not named. */
	@ParameterizedTest(name = "{0} read in {1}")
	@CsvSource(delimiter = '|', textBlock = """
			+49 123               | GB
			+44 7400 123456789012 | GB
			+49 30 1234567890123  | GB
			""")
	void shouldRejectInvalidInternationalNumbersWithoutNamingTheCountry(String raw, String country) {
		// When / Then
		assertThatIllegalArgumentException()
			.isThrownBy(() -> PhoneNumberNormalizer.toE164(raw, country))
			.withMessage("'%s' is not a valid phone number", raw);
	}

}

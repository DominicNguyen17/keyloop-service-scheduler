package com.keyloop.scheduler.customer;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/** The normalised plate is the vehicle's unique key: upper case, no spaces, no hyphens, 1 to 15 letters and digits. */
class RegistrationPlateTest {

	@ParameterizedTest(name = "''{0}'' -> {1}")
	@CsvSource(delimiter = '|', quoteCharacter = '"', textBlock = """
			ab12 cde              | AB12CDE
			AB12CDE               | AB12CDE
			B-LF 1234             | BLF1234
			"  ld19   kxp "       | LD19KXP
			a                     | A
			ABCDE FGHIJ-KLMNO     | ABCDEFGHIJKLMNO
			""")
	void shouldUpperCaseAndRemoveSpacesAndHyphens(String raw, String expected) {
		// When
		String plate = RegistrationPlate.normalise(raw);

		// Then
		assertThat(plate).isEqualTo(expected);
	}

	@ParameterizedTest(name = "''{0}''")
	@ValueSource(strings = { "AB12CDÉ", "AB-12-CDÉ", "AB_12", "AB.12", "AB12/CDE", "ab12 cde!" })
	void shouldRejectCharactersOtherThanLettersDigitsSpacesAndHyphens(String raw) {
		// When / Then
		assertThatIllegalArgumentException()
			.isThrownBy(() -> RegistrationPlate.normalise(raw))
			.withMessage("'%s' must contain only letters, digits, spaces and hyphens", raw);
	}

	@ParameterizedTest(name = "''{0}''")
	@ValueSource(strings = { "ABCDEFGHIJKLMNOP", "ABCDE FGHIJ KLMNO P" })
	void shouldRejectMoreThanFifteenLettersAndDigits(String raw) {
		// When / Then
		assertThatIllegalArgumentException()
			.isThrownBy(() -> RegistrationPlate.normalise(raw))
			.withMessage("'%s' must have at most 15 letters and digits", raw);
	}

	/** Bean Validation catches blank input first in the API, but a plate of separators only reaches this class. */
	@ParameterizedTest(name = "''{0}''")
	@ValueSource(strings = { "", "   ", "-", " - - " })
	void shouldRejectInputWithNoLettersOrDigits(String raw) {
		// When / Then
		assertThatIllegalArgumentException()
			.isThrownBy(() -> RegistrationPlate.normalise(raw))
			.withMessage("'%s' must contain at least one letter or digit", raw);
	}

}

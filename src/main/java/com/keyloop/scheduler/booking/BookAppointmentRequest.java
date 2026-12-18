package com.keyloop.scheduler.booking;

import java.time.Instant;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Body of {@code POST /api/v1/appointments}: a guest booking. The client sends contact details and a plate, never
 * a customer or vehicle id; duration comes from the service type. The phone and plate are normalised by the service,
 * because the phone needs the dealership's country.
 */
public record BookAppointmentRequest(
		@NotNull Long dealershipId,
		@NotNull Long serviceTypeId,
		@NotNull @WholeMinute @SupportedYears(message = SupportedYears.INSTANT_MESSAGE) Instant startTime,
		@NotNull @Valid CustomerDetails customer,
		@NotNull @Valid VehicleDetails vehicle) {

	private static final String AT_MOST = "must be at most {max} characters";

	/**
	 * Stored text: a NUL would fail in PostgreSQL, a line break would corrupt staff views, and an unpaired surrogate
	 * ({@code Cs}) would be stored as a question mark.
	 */
	private static final String CLEAN_TEXT = "[^\\p{Cc}\\p{Zl}\\p{Zp}\\p{Cs}]*";

	private static final String CLEAN_TEXT_MESSAGE = "must not contain control characters, line breaks or invalid Unicode";

	private static final java.util.regex.Pattern ONLY_SPACES = java.util.regex.Pattern.compile("\\p{Z}+");

	/**
	 * Used only when the phone is new; a returning customer's stored details are never overwritten. The phone's
	 * size cap keeps the normaliser from echoing long input. A blank email counts as absent.
	 */
	public record CustomerDetails(
			@NotBlank @Size(max = 100, message = AT_MOST)
			@Pattern(regexp = CLEAN_TEXT, message = CLEAN_TEXT_MESSAGE) String name,
			@NotBlank @Size(max = 32, message = AT_MOST) String phone,
			@Email @Size(max = 254, message = AT_MOST)
			@Pattern(regexp = CLEAN_TEXT, message = CLEAN_TEXT_MESSAGE) String email) {

		public CustomerDetails {
			if (email != null && email.isBlank()) {
				email = null;
			}
			name = emptyIfOnlySpaces(name);
		}

	}

	/**
	 * Make, model and VIN are used only when the plate is new. They are required in every request because the
	 * client cannot know whether it is. The plate's size cap keeps the normaliser from echoing long input.
	 */
	public record VehicleDetails(
			@NotBlank @Size(max = 20, message = AT_MOST) String registration,
			@NotBlank @Size(max = 50, message = AT_MOST)
			@Pattern(regexp = CLEAN_TEXT, message = CLEAN_TEXT_MESSAGE) String make,
			@NotBlank @Size(max = 50, message = AT_MOST)
			@Pattern(regexp = CLEAN_TEXT, message = CLEAN_TEXT_MESSAGE) String model,
			@Pattern(regexp = "[A-HJ-NPR-Za-hj-npr-z0-9]{17}",
					message = "must be 17 letters and digits (no I, O or Q)") String vin) {

		public VehicleDetails {
			make = emptyIfOnlySpaces(make);
			model = emptyIfOnlySpaces(model);
		}

	}

	/** {@code @NotBlank} trims only ASCII spaces, so a no-break space alone would count as text. */
	private static String emptyIfOnlySpaces(String text) {
		return text != null && ONLY_SPACES.matcher(text).matches() ? "" : text;
	}

}

package com.keyloop.scheduler.customer;

import java.util.Locale;
import java.util.regex.Pattern;

/** Normalises registration plates, the vehicle's unique key: upper case, no spaces or hyphens, 1 to 15 characters. */
public final class RegistrationPlate {

	private static final int MAX_LENGTH = 15;

	private static final Pattern ALLOWED = Pattern.compile("[A-Za-z0-9 -]*");

	private static final Pattern SEPARATORS = Pattern.compile("[ -]");

	private RegistrationPlate() {
	}

	/** @throws IllegalArgumentException if the plate has other characters, or no or too many letters and digits */
	public static String normalise(String raw) {
		if (!ALLOWED.matcher(raw).matches()) {
			throw new IllegalArgumentException("'" + raw + "' must contain only letters, digits, spaces and hyphens");
		}
		String plate = SEPARATORS.matcher(raw).replaceAll("").toUpperCase(Locale.ROOT);
		if (plate.isEmpty()) {
			throw new IllegalArgumentException("'" + raw + "' must contain at least one letter or digit");
		}
		if (plate.length() > MAX_LENGTH) {
			throw new IllegalArgumentException("'" + raw + "' must have at most " + MAX_LENGTH + " letters and digits");
		}
		return plate;
	}

}

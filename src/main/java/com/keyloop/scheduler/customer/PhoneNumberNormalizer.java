package com.keyloop.scheduler.customer;

import com.google.i18n.phonenumbers.NumberParseException;
import com.google.i18n.phonenumbers.PhoneNumberUtil;
import com.google.i18n.phonenumbers.PhoneNumberUtil.PhoneNumberFormat;
import com.google.i18n.phonenumbers.Phonenumber.PhoneNumber;

/**
 * Normalises phone numbers to E.164, the customer's matching key. A number without a country code is read in
 * {@code countryCode}; one with a code ({@code +49...}) keeps it.
 */
public final class PhoneNumberNormalizer {

	/** E.164 allows at most 15 digits after the '+'; libphonenumber accepts some longer numbers as valid. */
	private static final int MAX_E164_LENGTH = 16;

	private static final PhoneNumberUtil PHONE_NUMBERS = PhoneNumberUtil.getInstance();

	private PhoneNumberNormalizer() {
	}

	/** True if the number starts with '+', so it is read with its own country code and not the dealership's. */
	public static boolean carriesCountryCode(String raw) {
		return raw.strip().startsWith("+");
	}

	/**
	 * @param countryCode ISO 3166-1 alpha-2, e.g. {@code GB}
	 * @throws IllegalArgumentException if libphonenumber cannot parse the number or does not accept it as valid, or
	 * its E.164 form is too long. The message names {@code countryCode} only if the number was read in it.
	 */
	public static String toE164(String raw, String countryCode) {
		PhoneNumber number;
		try {
			number = PHONE_NUMBERS.parse(raw, countryCode);
		}
		catch (NumberParseException ex) {
			throw invalid(raw, countryCode, ex);
		}
		String e164 = PHONE_NUMBERS.format(number, PhoneNumberFormat.E164);
		if (!PHONE_NUMBERS.isValidNumber(number) || e164.length() > MAX_E164_LENGTH) {
			throw invalid(raw, countryCode, null);
		}
		return e164;
	}

	private static IllegalArgumentException invalid(String raw, String countryCode, Throwable cause) {
		String country = carriesCountryCode(raw) ? "" : " for " + countryCode;
		return new IllegalArgumentException("'" + raw + "' is not a valid phone number" + country, cause);
	}

}

package com.keyloop.scheduler.booking;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * What a guest types into the booking form: contact details and the vehicle. Builds the
 * {@code POST /api/v1/appointments} body for the API tests.
 * <p>
 * The constants are the demo data (V2_1) exactly as stored: E.164 phones and normalised plates. They are sent
 * with the stored name and email and no VIN, so a booking with them changes nothing but the appointment table.
 */
public record Guest(String name, String phone, String email, String registration, String make, String model, String vin) {

	static final Guest JOHN_FOCUS = new Guest("John Carter", "+447400123456", "john.carter@example.com",
			"LD19KXP", "Ford", "Focus", null);

	static final Guest JOHN_JAGUAR = new Guest("John Carter", "+447400123456", "john.carter@example.com",
			"LD21JGX", "Jaguar", "XE", null);

	static final Guest MARIA_FIAT = new Guest("Maria Rossi", "+447400654321", "maria.rossi@example.com",
			"MR68FIA", "Fiat", "500", null);

	static final Guest LENA_GOLF = new Guest("Lena Fischer", "+4915123456789", "lena.fischer@example.com",
			"BLF1234", "Volkswagen", "Golf", null);

	static final Guest LENA_BMW = new Guest("Lena Fischer", "+4915123456789", "lena.fischer@example.com",
			"BLF5678", "BMW", "3 Series", null);

	static final List<Guest> SEEDED = List.of(JOHN_FOCUS, JOHN_JAGUAR, MARIA_FIAT, LENA_GOLF, LENA_BMW);

	private static final JsonMapper JSON = JsonMapper.builder().build();

	/** The seeded guest who owns {@code registration}. */
	static Guest seeded(String registration) {
		return SEEDED.stream()
			.filter(guest -> guest.registration().equals(registration))
			.findFirst()
			.orElseThrow(() -> new IllegalArgumentException("No seeded vehicle " + registration));
	}

	/** A first-time guest: a name and phone no customer has, no email, and a vehicle no one has. */
	static Guest newGuest(String name, String phone, String registration) {
		return new Guest(name, phone, null, registration, "IT API Make", "IT API Model", null);
	}

	Guest withName(String name) {
		return new Guest(name, phone, email, registration, make, model, vin);
	}

	Guest withPhone(String phone) {
		return new Guest(name, phone, email, registration, make, model, vin);
	}

	Guest withEmail(String email) {
		return new Guest(name, phone, email, registration, make, model, vin);
	}

	Guest withVehicle(String registration, String make, String model) {
		return new Guest(name, phone, email, registration, make, model, vin);
	}

	Guest withVin(String vin) {
		return new Guest(name, phone, email, registration, make, model, vin);
	}

	/**
	 * The request body as nested, mutable maps, so a test can remove or null one field. {@code null} values are
	 * sent as JSON {@code null}.
	 */
	Map<String, Object> request(long dealershipId, long serviceTypeId, String startTime) {
		Map<String, Object> customer = new LinkedHashMap<>();
		customer.put("name", name);
		customer.put("phone", phone);
		customer.put("email", email);
		Map<String, Object> vehicle = new LinkedHashMap<>();
		vehicle.put("registration", registration);
		vehicle.put("make", make);
		vehicle.put("model", model);
		vehicle.put("vin", vin);
		Map<String, Object> request = new LinkedHashMap<>();
		request.put("dealershipId", dealershipId);
		request.put("serviceTypeId", serviceTypeId);
		request.put("startTime", startTime);
		request.put("customer", customer);
		request.put("vehicle", vehicle);
		return request;
	}

	String json(long dealershipId, long serviceTypeId, String startTime) {
		return toJson(request(dealershipId, serviceTypeId, startTime));
	}

	static String toJson(Map<String, Object> request) {
		return JSON.writeValueAsString(request);
	}

	/**
	 * Deletes every appointment and every customer and vehicle that is not demo data, so guests created by one
	 * test never match in the next. Tests are not {@code @Transactional}: the server's own threads write the rows.
	 */
	public static void deleteBookingsAndGuests(JdbcTemplate jdbc) {
		jdbc.update("DELETE FROM appointment");
		jdbc.update("DELETE FROM vehicle WHERE registration NOT IN ('LD19KXP', 'LD21JGX', 'MR68FIA', 'BLF1234', 'BLF5678')");
		jdbc.update("DELETE FROM customer WHERE phone NOT IN ('+447400123456', '+447400654321', '+4915123456789')");
	}

	/**
	 * Where clause matching the appointment booked with a reference, by the stored SHA-256 hash of the reference's
	 * UTF-8 bytes; the database computes the hash, so it also checks how the application hashed it.
	 */
	static final String BY_REFERENCE = "booking_reference_hash = sha256(convert_to(?, 'UTF8'))";

}

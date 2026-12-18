package com.keyloop.scheduler.booking;

import java.util.Arrays;
import java.util.Map;

import com.jayway.jsonpath.JsonPath;
import com.keyloop.scheduler.TestcontainersConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.ResultMatcher;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Phase 5 acceptance tests: guest booking. The request carries contact details and a registration plate instead
 * of ids; the customer is found by E.164 phone or created, the vehicle by normalised plate or created, and the
 * 201 is a booking confirmation with an unguessable reference. Includes the four README scenarios.
 * <p>
 * Not {@code @Transactional}, for the same reason as {@link AppointmentApiIT}. Appointments, non-demo customers and
 * vehicles, and {@code IT_API_} service types are deleted around every test. Every 4xx also checks that no
 * appointment, customer or vehicle row was written.
 * <p>
 * 2099-01-05 is a Monday in GMT, so 09:00Z is 09:00 in London and 10:00 in Berlin.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class GuestBookingApiIT {

	private static final String APPOINTMENTS = "/api/v1/appointments";
	private static final String DAY = "2099-01-05";
	private static final String START = DAY + "T09:00:00Z";
	private static final String PAST = "2020-01-06T09:00:00Z";
	private static final long UNKNOWN_ID = 999_999;
	private static final String REFERENCE_FORMAT = "^[A-Za-z0-9_-]{22}$";
	private static final String OWNED_BY_ANOTHER = "Vehicle %s is registered to another customer. "
			+ "Ownership changes are made by the dealership, not through online booking.";
	private static final String NO_MATCH = "No appointment matches this booking reference";
	private static final String INVALID_TEXT = "must not contain control characters, line breaks or invalid Unicode";

	/** README scenario (a): a first-time guest, phone in national format, plate in lower case with a space. */
	private static final Guest ANA = new Guest("Ana Silva", "07400 111222", "ana@example.com", "ab12 cde", "Tesla",
			"Model 3", null);

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	// seed ids, looked up by natural key
	long london;
	long berlin;
	long oilChange;
	long brakeService;
	long john;
	long lena;
	long focus; // John's LD19KXP
	long jaguar; // John's LD21JGX
	long golf; // Lena's BLF1234
	long bmw; // Lena's BLF5678
	long alice; // lowest-id London OIL_CHANGE technician
	long londonBay1;

	long appointmentsBefore;
	long customersBefore;
	long vehiclesBefore;

	@BeforeEach
	void setUp() {
		deleteAll();
		london = id("SELECT id FROM dealership WHERE name = ?", "Keyloop London");
		berlin = id("SELECT id FROM dealership WHERE name = ?", "Keyloop Berlin");
		oilChange = id("SELECT id FROM service_type WHERE code = ?", "OIL_CHANGE");
		brakeService = id("SELECT id FROM service_type WHERE code = ?", "BRAKE_SERVICE");
		john = customer("+447400123456");
		lena = customer("+4915123456789");
		focus = vehicle("LD19KXP");
		jaguar = vehicle("LD21JGX");
		golf = vehicle("BLF1234");
		bmw = vehicle("BLF5678");
		alice = id("SELECT id FROM technician WHERE name = ?", "Alice Smith");
		londonBay1 = id("SELECT id FROM service_bay WHERE dealership_id = ? AND name = 'Bay 1'", london);
	}

	@AfterEach
	void tearDown() {
		deleteAll();
	}

	// ── new customer, new vehicle ──────────────────────────────────────────

	@Test
	void shouldCreateCustomerAndVehicleAndConfirmBookingWhenPhoneAndPlateAreNew() throws Exception {
		// When — README scenario (a)
		ResultActions result = post(ANA.json(london, oilChange, START));

		// Then — the confirmation: reference, dealership, vehicle, service type and times; nothing internal
		result.andExpect(status().isCreated());
		String reference = referenceOf(result);
		assertThat(reference).matches(REFERENCE_FORMAT);
		result.andExpect(header().string("Location", endsWith(APPOINTMENTS + "/" + reference)))
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
			.andExpect(content().json("""
					{"bookingReference": "%s",
					 "status": "CONFIRMED",
					 "dealership":  {"id": %d, "name": "Keyloop London", "timeZone": "Europe/London"},
					 "vehicle":     {"registration": "AB12CDE", "make": "Tesla", "model": "Model 3"},
					 "serviceType": {"id": %d, "code": "OIL_CHANGE", "name": "Oil change", "durationMinutes": 30},
					 "startTime": "2099-01-05T09:00:00Z",
					 "endTime":   "2099-01-05T09:30:00Z"}
					""".formatted(reference, london, oilChange), JsonCompareMode.STRICT));

		// Then — one new customer stored with the E.164 phone, one new vehicle with the normalised plate
		assertThat(count("SELECT count(*) FROM customer")).isEqualTo(customersBefore + 1);
		assertThat(count("SELECT count(*) FROM vehicle")).isEqualTo(vehiclesBefore + 1);
		Map<String, Object> customer = jdbc.queryForMap(
				"SELECT id, name, email FROM customer WHERE phone = '+447400111222'");
		assertThat(customer).containsEntry("name", "Ana Silva").containsEntry("email", "ana@example.com");
		Map<String, Object> vehicle = jdbc.queryForMap(
				"SELECT id, customer_id, make, model, vin FROM vehicle WHERE registration = 'AB12CDE'");
		assertThat(vehicle).containsEntry("customer_id", customer.get("id"))
			.containsEntry("make", "Tesla")
			.containsEntry("model", "Model 3")
			.containsEntry("vin", null);

		// Then — the appointment links the customer, the vehicle and the assigned technician and bay
		assertThat(appointmentRow(reference)).containsExactlyInAnyOrderEntriesOf(Map.of(
				"dealership_id", london,
				"customer_id", customer.get("id"),
				"vehicle_id", vehicle.get("id"),
				"service_type_id", oilChange,
				"technician_id", alice,
				"service_bay_id", londonBay1,
				"status", "CONFIRMED"));
	}

	@Test
	void shouldCreateCustomerWithoutEmailAndVehicleWithoutVinWhenBothAreOmitted() throws Exception {
		// Given — the optional fields are left out of the JSON altogether
		Map<String, Object> request = ANA.request(london, oilChange, START);
		section(request, "customer").remove("email");
		section(request, "vehicle").remove("vin");

		// When
		ResultActions result = post(Guest.toJson(request));

		// Then
		result.andExpect(status().isCreated());
		assertThat(jdbc.queryForObject("SELECT email FROM customer WHERE phone = '+447400111222'", String.class))
			.isNull();
		assertThat(jdbc.queryForObject("SELECT vin FROM vehicle WHERE registration = 'AB12CDE'", String.class))
			.isNull();
	}

	@Test
	void shouldStoreVinWhenGivenForNewVehicle() throws Exception {
		// When
		ResultActions result = post(ANA.withVin("5YJ3E1EA7KF317000").json(london, oilChange, START));

		// Then
		result.andExpect(status().isCreated());
		assertThat(jdbc.queryForObject("SELECT vin FROM vehicle WHERE registration = 'AB12CDE'", String.class))
			.isEqualTo("5YJ3E1EA7KF317000");
	}

	// ── booking reference ──────────────────────────────────────────────────

	@Test
	void shouldStoreOnlyTheSha256HashOfTheBookingReference() throws Exception {
		// Given — two bookings by the same guest
		String first = referenceOf(post(ANA.json(london, oilChange, START)).andExpect(status().isCreated()));
		String second = referenceOf(post(ANA.json(london, oilChange, DAY + "T10:00:00Z"))
			.andExpect(status().isCreated()));

		// Then — each reference is unique and found by SHA-256 of its UTF-8 bytes, computed by the database
		assertThat(first).isNotEqualTo(second);
		for (String reference : new String[] { first, second }) {
			assertThat(count("SELECT count(*) FROM appointment WHERE " + Guest.BY_REFERENCE, reference)).isEqualTo(1);
			assertThat(count("SELECT octet_length(booking_reference_hash) FROM appointment WHERE "
					+ Guest.BY_REFERENCE, reference)).isEqualTo(32);
			// the token itself is in no column of any row
			for (String table : new String[] { "appointment", "customer", "vehicle" }) {
				assertThat(count("SELECT count(*) FROM " + table + " r WHERE strpos(r::text, ?) > 0", reference))
					.as("rows of %s containing the reference", table)
					.isZero();
			}
		}
	}

	// ── returning customer ─────────────────────────────────────────────────

	@Test
	void shouldReuseReturningCustomerWithoutOverwritingNameOrEmail() throws Exception {
		// Given — README scenario (b): John's number in international format, another name, no email
		Guest returning = new Guest("Johnny Carter", "+44 7400 123456", null, "LD21 JGX", "Jaguar", "XE", null);

		// When
		ResultActions result = post(returning.json(london, oilChange, START));

		// Then — booked on John's record and John's Jaguar; nothing new, nothing changed
		result.andExpect(status().isCreated())
			.andExpect(jsonPath("$.vehicle.registration").value("LD21JGX"))
			.andExpect(jsonPath("$.vehicle.make").value("Jaguar"))
			.andExpect(jsonPath("$.vehicle.model").value("XE"));
		assertThat(appointmentRow(referenceOf(result))).containsEntry("customer_id", john)
			.containsEntry("vehicle_id", jaguar);
		assertNoNewCustomerOrVehicle();
		assertJohnUnchanged();
	}

	@Test
	void shouldMatchSeededPhoneInNationalFormatAndKeepStoredNameAndEmail() throws Exception {
		// Given — John's number as dialled in the UK, with a different name and email
		Guest returning = Guest.JOHN_FOCUS.withPhone("07400 123456")
			.withName("J. Carter")
			.withEmail("j.carter@new.example.com");

		// When
		ResultActions result = post(returning.json(london, oilChange, START));

		// Then
		result.andExpect(status().isCreated());
		assertThat(appointmentRow(referenceOf(result))).containsEntry("customer_id", john)
			.containsEntry("vehicle_id", focus);
		assertNoNewCustomerOrVehicle();
		assertJohnUnchanged();
		assertThat(count("SELECT count(*) FROM customer WHERE email = 'j.carter@new.example.com'")).isZero();
	}

	@Test
	void shouldCreateVehicleForReturningCustomerWhenPlateIsNew() throws Exception {
		// Given
		Guest returning = Guest.JOHN_FOCUS.withVehicle("ld70 new", "Kia", "Ceed");

		// When
		ResultActions result = post(returning.json(london, oilChange, START));

		// Then — a new vehicle owned by John, no new customer
		result.andExpect(status().isCreated())
			.andExpect(jsonPath("$.vehicle.registration").value("LD70NEW"))
			.andExpect(jsonPath("$.vehicle.make").value("Kia"))
			.andExpect(jsonPath("$.vehicle.model").value("Ceed"));
		assertThat(count("SELECT count(*) FROM customer")).isEqualTo(customersBefore);
		assertThat(count("SELECT count(*) FROM vehicle")).isEqualTo(vehiclesBefore + 1);
		long kia = vehicle("LD70NEW");
		assertThat(count("SELECT customer_id FROM vehicle WHERE id = ?", kia)).isEqualTo(john);
		assertThat(appointmentRow(referenceOf(result))).containsEntry("customer_id", john)
			.containsEntry("vehicle_id", kia);
	}

	@Test
	void shouldKeepStoredMakeAndModelWhenCustomerBooksOwnPlateWithOtherDetails() throws Exception {
		// Given — John's Focus, typed with a hyphen and a different make and model
		Guest returning = Guest.JOHN_FOCUS.withVehicle("ld19-kxp", "Tesla", "Roadster");

		// When
		ResultActions result = post(returning.json(london, oilChange, START));

		// Then — the confirmation shows the vehicle as stored, and the stored row is unchanged
		result.andExpect(status().isCreated())
			.andExpect(jsonPath("$.vehicle.registration").value("LD19KXP"))
			.andExpect(jsonPath("$.vehicle.make").value("Ford"))
			.andExpect(jsonPath("$.vehicle.model").value("Focus"));
		assertThat(jdbc.queryForMap("SELECT customer_id, make, model FROM vehicle WHERE id = ?", focus))
			.containsExactlyInAnyOrderEntriesOf(Map.of("customer_id", john, "make", "Ford", "model", "Focus"));
		assertThat(appointmentRow(referenceOf(result))).containsEntry("vehicle_id", focus);
		assertNoNewCustomerOrVehicle();
	}

	@Test
	void shouldReadNationalNumberInTheDealershipsCountry() throws Exception {
		// Given — Lena's German mobile as dialled in Germany, at the Berlin dealership (DE)
		Guest returning = Guest.LENA_GOLF.withPhone("0151 23456789").withVehicle("B-LF 1234", "Volkswagen", "Golf");

		// When
		ResultActions result = post(returning.json(berlin, oilChange, START));

		// Then
		result.andExpect(status().isCreated())
			.andExpect(jsonPath("$.dealership.timeZone").value("Europe/Berlin"))
			.andExpect(jsonPath("$.vehicle.registration").value("BLF1234"));
		assertThat(appointmentRow(referenceOf(result))).containsEntry("customer_id", lena)
			.containsEntry("vehicle_id", golf);
		assertNoNewCustomerOrVehicle();
	}

	@Test
	void shouldKeepTheCountryCodeOfAnInternationalNumberAtAnotherCountrysDealership() throws Exception {
		// Given — Lena's German number at the London dealership (GB)
		Guest returning = Guest.LENA_BMW.withPhone("+49 151 23456789");

		// When
		ResultActions result = post(returning.json(london, oilChange, START));

		// Then
		result.andExpect(status().isCreated());
		assertThat(appointmentRow(referenceOf(result))).containsEntry("customer_id", lena)
			.containsEntry("vehicle_id", bmw);
		assertNoNewCustomerOrVehicle();
	}

	// ── 422: plate of another customer ─────────────────────────────────────

	@Test
	void shouldReturn422AndWriteNothingWhenNewCustomersPlateBelongsToAnotherCustomer() throws Exception {
		// Given — README scenario (c): a new phone number with John's plate
		Guest stranger = Guest.newGuest("Sam Taylor", "07400 333444", "LD19 KXP");

		// When
		ResultActions result = post(stranger.json(london, oilChange, START));

		// Then — no customer, vehicle or appointment written; the owner is not named
		result.andExpectAll(problem(HttpStatus.UNPROCESSABLE_CONTENT, "VEHICLE_NOT_OWNED_BY_CUSTOMER",
				OWNED_BY_ANOTHER.formatted("LD19KXP")));
		assertThat(count("SELECT count(*) FROM customer WHERE phone = '+447400333444'")).isZero();
		assertThat(count("SELECT customer_id FROM vehicle WHERE id = ?", focus)).isEqualTo(john);
	}

	@Test
	void shouldReturn422WhenReturningCustomerBooksAnotherCustomersPlate() throws Exception {
		// Given — Lena with Maria's Fiat
		Guest lenaWithFiat = Guest.LENA_GOLF.withVehicle("mr68 fia", "Fiat", "500");

		// When
		ResultActions result = post(lenaWithFiat.json(london, oilChange, START));

		// Then
		result.andExpectAll(problem(HttpStatus.UNPROCESSABLE_CONTENT, "VEHICLE_NOT_OWNED_BY_CUSTOMER",
				OWNED_BY_ANOTHER.formatted("MR68FIA")));
	}

	// ── 400: phone and plate ───────────────────────────────────────────────

	@ParameterizedTest(name = "''{1}'' at {0}")
	@CsvSource(delimiter = '|', textBlock = """
			Keyloop London | 12345             | GB
			Keyloop London | abc               | GB
			Keyloop London | 07400 1234567     | GB
			Keyloop Berlin | 12345             | DE
			Keyloop Berlin | 030 1234567890123 | DE
			""")
	void shouldReturn400WhenPhoneIsNotAValidNumberForTheDealershipsCountry(String dealership, String phone,
			String country) throws Exception {
		// Given — README scenario (d) is the first row
		Guest guest = Guest.newGuest("Sam Taylor", phone, "IT 400");

		// When
		ResultActions result = post(guest.json(id("SELECT id FROM dealership WHERE name = ?", dealership), oilChange,
				START));

		// Then
		result.andExpectAll(invalidField("customer.phone",
				"'%s' is not a valid phone number for %s (the dealership's country)".formatted(phone, country)));
	}

	@ParameterizedTest(name = "''{0}''")
	@CsvSource(delimiter = '|', textBlock = """
			AB12CDÉ          | must contain only letters, digits, spaces and hyphens
			AB-12-CDÉ        | must contain only letters, digits, spaces and hyphens
			AB_12            | must contain only letters, digits, spaces and hyphens
			ABCDEFGHIJKLMNOP | must have at most 15 letters and digits
			""")
	void shouldReturn400WhenPlateIsInvalid(String registration, String message) throws Exception {
		// Given
		Guest guest = Guest.JOHN_FOCUS.withVehicle(registration, "Ford", "Focus");

		// When
		ResultActions result = post(guest.json(london, oilChange, START));

		// Then
		result.andExpectAll(invalidField("vehicle.registration", "'" + registration + "' " + message));
	}

	@Test
	void shouldReportInvalidPhoneAndInvalidPlateTogether() throws Exception {
		// Given
		Guest guest = Guest.newGuest("Sam Taylor", "12345", "AB12CDÉ");

		// When
		ResultActions result = post(guest.json(london, oilChange, START));

		// Then — one entry per field, in field order
		result.andExpectAll(problem(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED",
				"Request has invalid fields: customer.phone '12345' is not a valid phone number for GB "
						+ "(the dealership's country); vehicle.registration 'AB12CDÉ' must contain only letters, "
						+ "digits, spaces and hyphens"))
			.andExpect(jsonPath("$.errors.length()").value(2))
			.andExpect(jsonPath("$.errors[0].field").value("customer.phone"))
			.andExpect(jsonPath("$.errors[1].field").value("vehicle.registration"));
	}

	// ── 400: required and well-formed fields ───────────────────────────────

	@ParameterizedTest(name = "{0} {1}")
	@CsvSource({
			"customer.name, omitted", "customer.name, null", "customer.name, blank",
			"customer.phone, omitted", "customer.phone, null", "customer.phone, blank",
			"vehicle.registration, omitted", "vehicle.registration, null", "vehicle.registration, blank",
			"vehicle.make, omitted", "vehicle.make, null", "vehicle.make, blank",
			"vehicle.model, omitted", "vehicle.model, null", "vehicle.model, blank",
	})
	void shouldReturn400WhenRequiredFieldIsMissing(String path, String how) throws Exception {
		// Given — a new guest, so a field that slipped through would create a row
		Map<String, Object> request = ANA.request(london, oilChange, START);
		String[] parts = path.split("\\.");
		Map<String, Object> section = section(request, parts[0]);
		switch (how) {
			case "omitted" -> section.remove(parts[1]);
			case "null" -> section.put(parts[1], null);
			default -> section.put(parts[1], "   ");
		}

		// When
		ResultActions result = post(Guest.toJson(request));

		// Then
		result.andExpectAll(invalidField(path, "must not be blank"));
	}

	@ParameterizedTest(name = "{0} {1}")
	@CsvSource({ "customer, omitted", "customer, null", "vehicle, omitted", "vehicle, null" })
	void shouldReturn400WhenCustomerOrVehicleIsMissing(String field, String how) throws Exception {
		// Given
		Map<String, Object> request = ANA.request(london, oilChange, START);
		if (how.equals("omitted")) {
			request.remove(field);
		}
		else {
			request.put(field, null);
		}

		// When
		ResultActions result = post(Guest.toJson(request));

		// Then
		result.andExpectAll(invalidField(field, "must not be null"));
	}

	@Test
	void shouldListEveryMissingFieldWhenCustomerAndVehicleAreEmpty() throws Exception {
		// Given
		String body = """
				{"dealershipId": %d, "serviceTypeId": %d, "startTime": "%s", "customer": {}, "vehicle": {}}
				""".formatted(london, oilChange, START);

		// When
		ResultActions result = post(body);

		// Then — email and VIN are optional, so they are not listed
		result.andExpectAll(problem(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED",
				"Request has invalid fields: customer.name must not be blank; customer.phone must not be blank; "
						+ "vehicle.make must not be blank; vehicle.model must not be blank; "
						+ "vehicle.registration must not be blank"))
			.andExpect(jsonPath("$.errors.length()").value(5));
	}

	@Test
	void shouldReturn400WhenEmailIsNotWellFormed() throws Exception {
		// When
		ResultActions result = post(ANA.withEmail("not-an-email").json(london, oilChange, START));

		// Then
		result.andExpectAll(invalidField("customer.email", "must be a well-formed email address"));
	}

	@ParameterizedTest(name = "vin {0}")
	@ValueSource(strings = { "ABC", "5YJ3E1EA7KF31700", "5YJ3E1EA7KF3170000", "5YJ3E1EA7KF31700I", "5YJ3E1EA7KF31700O",
			"5YJ3E1EA7KF31700Q", "5YJ3E1EA7KF31700-" })
	void shouldReturn400WhenVinIsNotSeventeenLettersAndDigitsWithoutIOrQ(String vin) throws Exception {
		// When
		ResultActions result = post(ANA.withVin(vin).json(london, oilChange, START));

		// Then
		result.andExpectAll(invalidField("vehicle.vin", "must be 17 letters and digits (no I, O or Q)"));
	}

	// ── 400: length limits ─────────────────────────────────────────────────

	@ParameterizedTest(name = "{0} longer than {1}")
	@CsvSource({ "customer.name, 100", "customer.email, 254", "vehicle.make, 50", "vehicle.model, 50" })
	void shouldReturn400WhenFieldIsLongerThanItsLimit(String path, int max) throws Exception {
		// Given — one character over the limit; the over-long email is still well-formed
		Map<String, Object> request = ANA.request(london, oilChange, START);
		String[] parts = path.split("\\.");
		section(request, parts[0]).put(parts[1], ofLength(parts[1], max + 1));

		// When
		ResultActions result = post(Guest.toJson(request));

		// Then
		result.andExpectAll(invalidField(path, "must be at most " + max + " characters"));
	}

	@Test
	void shouldListEveryFieldThatIsTooLong() throws Exception {
		// Given
		Map<String, Object> request = ANA.request(london, oilChange, START);
		section(request, "customer").put("name", ofLength("name", 101));
		section(request, "customer").put("email", ofLength("email", 255));
		section(request, "vehicle").put("make", ofLength("make", 51));
		section(request, "vehicle").put("model", ofLength("model", 51));

		// When
		ResultActions result = post(Guest.toJson(request));

		// Then — one entry per field, in field order
		result.andExpectAll(problem(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED",
				"Request has invalid fields: customer.email must be at most 254 characters; "
						+ "customer.name must be at most 100 characters; vehicle.make must be at most 50 characters; "
						+ "vehicle.model must be at most 50 characters"))
			.andExpect(jsonPath("$.errors.length()").value(4));
	}

	@Test
	void shouldAcceptFieldsExactlyAtTheirLimits() throws Exception {
		// Given
		String name = ofLength("name", 100);
		String email = ofLength("email", 254);
		String make = ofLength("make", 50);
		String model = ofLength("model", 50);
		Map<String, Object> request = ANA.request(london, oilChange, START);
		section(request, "customer").put("name", name);
		section(request, "customer").put("email", email);
		section(request, "vehicle").put("make", make);
		section(request, "vehicle").put("model", model);

		// When
		ResultActions result = post(Guest.toJson(request));

		// Then — stored in full
		result.andExpect(status().isCreated());
		assertThat(jdbc.queryForMap("SELECT name, email FROM customer WHERE phone = '+447400111222'"))
			.containsExactlyInAnyOrderEntriesOf(Map.of("name", name, "email", email));
		assertThat(jdbc.queryForMap("SELECT make, model FROM vehicle WHERE registration = 'AB12CDE'"))
			.containsExactlyInAnyOrderEntriesOf(Map.of("make", make, "model", model));
	}

	// ── VIN ────────────────────────────────────────────────────────────────

	@Test
	void shouldStoreVinInUpperCaseWhenGivenInLowerCase() throws Exception {
		// When
		ResultActions result = post(ANA.withVin("wvwzzz1kz8w999999").json(london, oilChange, START));

		// Then
		result.andExpect(status().isCreated());
		assertThat(jdbc.queryForObject("SELECT vin FROM vehicle WHERE registration = 'AB12CDE'", String.class))
			.isEqualTo("WVWZZZ1KZ8W999999");
	}

	@ParameterizedTest(name = "vin {0}")
	@ValueSource(strings = { "wvwzzz1kz8w99999i", "wvwzzz1kz8w99999o", "wvwzzz1kz8w99999q", "wvwzzz1kz8w9999" })
	void shouldReturn400WhenLowerCaseVinIsInvalidAfterUpperCasing(String vin) throws Exception {
		// When
		ResultActions result = post(ANA.withVin(vin).json(london, oilChange, START));

		// Then
		result.andExpectAll(invalidField("vehicle.vin", "must be 17 letters and digits (no I, O or Q)"));
	}

	@ParameterizedTest(name = "vin {0}")
	@ValueSource(strings = { "WVWZZZ1KZ8W123456", "wvwzzz1kz8w123456" })
	void shouldReturn422AndWriteNothingWhenNewPlateComesWithAnotherVehiclesVin(String vin) throws Exception {
		// Given — a first-time guest with a new plate and the VIN of Lena's Golf
		Guest guest = ANA.withVin(vin);

		// When
		ResultActions result = post(guest.json(london, oilChange, START));

		// Then — no customer, vehicle or appointment written
		result.andExpectAll(problem(HttpStatus.UNPROCESSABLE_CONTENT, "VIN_ALREADY_REGISTERED",
				"VIN WVWZZZ1KZ8W123456 is already registered to another vehicle"));
		assertThat(count("SELECT count(*) FROM customer WHERE phone = '+447400111222'")).isZero();
		assertThat(count("SELECT count(*) FROM vehicle WHERE registration = 'AB12CDE'")).isZero();
	}

	@Test
	void shouldReturn422WhenReturningCustomersNewPlateComesWithAnotherVehiclesVin() throws Exception {
		// Given — John, a new plate, and the VIN of Lena's Golf
		Guest guest = Guest.JOHN_FOCUS.withVehicle("LD70 NEW", "Kia", "Ceed").withVin("WVWZZZ1KZ8W123456");

		// When
		ResultActions result = post(guest.json(london, oilChange, START));

		// Then
		result.andExpectAll(problem(HttpStatus.UNPROCESSABLE_CONTENT, "VIN_ALREADY_REGISTERED",
				"VIN WVWZZZ1KZ8W123456 is already registered to another vehicle"));
		assertThat(count("SELECT count(*) FROM vehicle WHERE registration = 'LD70NEW'")).isZero();
	}

	@Test
	void shouldIgnoreSubmittedVinWhenCustomerBooksOwnExistingPlate() throws Exception {
		// Given — John's Focus with a VIN that differs from the stored one
		Guest guest = Guest.JOHN_FOCUS.withVin("1HGCM82633A004352");

		// When
		ResultActions result = post(guest.json(london, oilChange, START));

		// Then — booked, and the stored VIN is unchanged
		result.andExpect(status().isCreated());
		assertThat(jdbc.queryForObject("SELECT vin FROM vehicle WHERE id = ?", String.class, focus))
			.isEqualTo("WF0XXXGCDX1234567");
		assertThat(appointmentRow(referenceOf(result))).containsEntry("vehicle_id", focus);
		assertNoNewCustomerOrVehicle();
	}

	// ── review round 2: phone, size caps, control characters, empty email ──

	@ParameterizedTest(name = "''{0}'' at London")
	@ValueSource(strings = { "+49 123", "+44 7400 123456789012" })
	void shouldNotNameTheDealershipsCountryWhenAnInvalidPhoneCarriesItsOwnCode(String phone) throws Exception {
		// When — the number has a country code, so the dealership's country (GB) was never used to read it
		ResultActions result = post(Guest.newGuest("Sam Taylor", phone, "IT 400").json(london, oilChange, START));

		// Then
		result.andExpectAll(invalidField("customer.phone", "'" + phone + "' is not a valid phone number"));
	}

	@ParameterizedTest(name = "{0} of {1} characters")
	@CsvSource({ "customer.phone, 33, 32", "vehicle.registration, 21, 20", "customer.phone, 10000, 32",
			"vehicle.registration, 10000, 20" })
	void shouldCapInputSizeBeforeNormalisingAndKeepTheResponseShort(String path, int length, int max)
			throws Exception {
		// Given — digits or letters only, so only the size can be wrong at this stage
		Map<String, Object> request = ANA.request(london, oilChange, START);
		String[] parts = path.split("\\.");
		section(request, parts[0]).put(parts[1], (parts[1].equals("phone") ? "7" : "A").repeat(length));

		// When
		ResultActions result = post(Guest.toJson(request));

		// Then — one entry, and the value is not echoed back
		result.andExpectAll(invalidField(path, "must be at most " + max + " characters"));
		assertThat(result.andReturn().getResponse().getContentAsString()).hasSizeLessThan(1000);
	}

	@ParameterizedTest(name = "{0} with {1}")
	@CsvSource({ "customer.name, NUL", "customer.name, LF", "vehicle.make, NUL", "vehicle.make, LF",
			"vehicle.model, NUL", "vehicle.model, LF" })
	void shouldReturn400WhenTextContainsControlCharacters(String path, String character) throws Exception {
		// Given
		Map<String, Object> request = ANA.request(london, oilChange, START);
		String[] parts = path.split("\\.");
		section(request, parts[0]).put(parts[1], "Ana" + controlCharacter(character) + "Silva");

		// When
		ResultActions result = post(Guest.toJson(request));

		// Then
		result.andExpectAll(invalidField(path, INVALID_TEXT));
	}

	/** Sent as JSON escapes, because an unpaired surrogate cannot be written as UTF-8. */
	@ParameterizedTest(name = "{0} with {1}")
	@CsvSource({ "customer.name, u2028", "customer.name, u0085", "customer.name, ud800", "vehicle.make, u2029",
			"vehicle.model, ud800" })
	void shouldReturn400WhenTextContainsUnicodeLineBreaksOrUnpairedSurrogates(String path, String escape)
			throws Exception {
		// Given
		Map<String, Object> request = ANA.request(london, oilChange, START);
		String[] parts = path.split("\\.");
		section(request, parts[0]).put(parts[1], "Ana#Silva");

		// When
		ResultActions result = post(Guest.toJson(request).replace("#", "\\" + escape));

		// Then
		result.andExpectAll(invalidField(path, INVALID_TEXT));
	}

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = { "customer.name", "vehicle.make", "vehicle.model" })
	void shouldTreatUnicodeSpacesAloneAsBlank(String path) throws Exception {
		// Given — a no-break space, an ordinary space and an ideographic space
		Map<String, Object> request = ANA.request(london, oilChange, START);
		String[] parts = path.split("\\.");
		section(request, parts[0]).put(parts[1], "\u00a0 \u3000");

		// When
		ResultActions result = post(Guest.toJson(request));

		// Then
		result.andExpectAll(invalidField(path, "must not be blank"));
	}

	@Test
	void shouldStoreNamesWithAccentsAndEmojiUnchanged() throws Exception {
		// Given — the emoji is a valid surrogate pair
		String name = "Zoë O’Brien-Łuk 李 😀";

		// When
		ResultActions result = post(ANA.withName(name).json(london, oilChange, START));

		// Then
		result.andExpect(status().isCreated());
		assertThat(jdbc.queryForObject("SELECT name FROM customer WHERE phone = '+447400111222'", String.class))
			.isEqualTo(name);
	}

	@Test
	void shouldNotCopyTheQueryStringIntoTheLocationHeader() throws Exception {
		// When
		ResultActions result = perform(MockMvcRequestBuilders.post(APPOINTMENTS + "?utm_source=x")
			.contentType(MediaType.APPLICATION_JSON)
			.content(ANA.json(london, oilChange, START)));

		// Then
		result.andExpect(status().isCreated())
			.andExpect(header().string("Location", endsWith(APPOINTMENTS + "/" + referenceOf(result))));
	}

	@ParameterizedTest(name = "customer.email with {0}")
	@ValueSource(strings = { "NUL", "LF" })
	void shouldReturn400WhenEmailContainsControlCharacters(String character) throws Exception {
		// Given — the email may break other rules too, so only its control-character entry is asserted
		String email = "ana" + controlCharacter(character) + "@example.com";

		// When
		ResultActions result = post(ANA.withEmail(email).json(london, oilChange, START));

		// Then
		result.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
			.andExpect(jsonPath("$.errors[?(@.field == 'customer.email')].message",
					hasItem(INVALID_TEXT)));
		assertThat(count("SELECT count(*) FROM appointment")).isEqualTo(appointmentsBefore);
		assertNoNewCustomerOrVehicle();
	}

	@ParameterizedTest(name = "email ''{0}''")
	@ValueSource(strings = { "", "   " })
	void shouldTreatAnEmptyEmailAsAbsent(String email) throws Exception {
		// When
		ResultActions result = post(ANA.withEmail(email).json(london, oilChange, START));

		// Then
		result.andExpect(status().isCreated());
		assertThat(jdbc.queryForObject("SELECT email FROM customer WHERE phone = '+447400111222'", String.class))
			.isNull();
	}

	// ── review round 2: the 404 for a reference never echoes it ───────────

	@Test
	void shouldNotEchoAnUnknownReferenceAnywhereInThe404Body() throws Exception {
		// Given
		String reference = "Zz9_-Zz9_-Zz9_-Zz9_-Zz";

		// When
		ResultActions result = perform(get(APPOINTMENTS + "/" + reference));

		// Then — not in the detail, and not in any other field such as instance
		result.andExpectAll(problem(HttpStatus.NOT_FOUND, "NOT_FOUND", NO_MATCH))
			.andExpect(content().string(not(containsString(reference))));
	}

	@Test
	void shouldNotEchoANearMissOfARealReferenceInThe404Body() throws Exception {
		// Given — a real reference with its last character changed
		String real = referenceOf(post(ANA.json(london, oilChange, START)).andExpect(status().isCreated()));
		String nearMiss = real.substring(0, 21) + (real.endsWith("A") ? "B" : "A");

		// When
		ResultActions result = perform(get(APPOINTMENTS + "/" + nearMiss));

		// Then
		result.andExpectAll(problem(HttpStatus.NOT_FOUND, "NOT_FOUND", NO_MATCH))
			.andExpect(content().string(not(containsString(nearMiss))));
	}

	// ── review round 2: plates and VINs ────────────────────────────────────

	@ParameterizedTest(name = "registration ''{0}''")
	@ValueSource(strings = { "-", " - " })
	void shouldReturn400WhenPlateIsOnlySeparators(String registration) throws Exception {
		// When
		ResultActions result = post(Guest.JOHN_FOCUS.withVehicle(registration, "Ford", "Focus")
			.json(london, oilChange, START));

		// Then
		result.andExpectAll(invalidField("vehicle.registration",
				"'" + registration + "' must contain at least one letter or digit"));
	}

	@Test
	void shouldIgnoreAnotherVehiclesVinWhenCustomerBooksOwnExistingPlate() throws Exception {
		// Given — John's Focus, sent with the VIN of Lena's Golf
		Guest guest = Guest.JOHN_FOCUS.withVin("WVWZZZ1KZ8W123456");

		// When
		ResultActions result = post(guest.json(london, oilChange, START));

		// Then — booked on the Focus; neither vehicle changed
		result.andExpect(status().isCreated());
		assertThat(appointmentRow(referenceOf(result))).containsEntry("vehicle_id", focus);
		assertThat(jdbc.queryForObject("SELECT vin FROM vehicle WHERE id = ?", String.class, focus))
			.isEqualTo("WF0XXXGCDX1234567");
		assertThat(jdbc.queryForMap("SELECT customer_id, vin FROM vehicle WHERE id = ?", golf))
			.containsExactlyInAnyOrderEntriesOf(Map.of("customer_id", lena, "vin", "WVWZZZ1KZ8W123456"));
		assertNoNewCustomerOrVehicle();
	}

	@Test
	void shouldReturn422WhenNewPlateComesWithTheVinOfTheSameCustomersOtherVehicle() throws Exception {
		// Given — John, a new plate, and the VIN of his own Jaguar
		Guest guest = Guest.JOHN_FOCUS.withVehicle("LD70 NEW", "Kia", "Ceed").withVin("SAJAA01T5HA123456");

		// When
		ResultActions result = post(guest.json(london, oilChange, START));

		// Then
		result.andExpectAll(problem(HttpStatus.UNPROCESSABLE_CONTENT, "VIN_ALREADY_REGISTERED",
				"VIN SAJAA01T5HA123456 is already registered to another vehicle"));
	}

	// ── review round 2: order of checks, pinned pair by pair ──────────────

	@Test
	void shouldReportOwnershipBeforeVehicleAlreadyBooked() throws Exception {
		// Given — Maria's Fiat booked 09:00-09:30
		post(Guest.MARIA_FIAT.json(london, oilChange, START)).andExpect(status().isCreated());

		// When — a new guest with Maria's plate at the same time (brakes, so capacity is free)
		ResultActions result = post(Guest.newGuest("Sam Taylor", "07400 333444", "MR68FIA")
			.json(london, brakeService, START));

		// Then
		result.andExpectAll(problem(HttpStatus.UNPROCESSABLE_CONTENT, "VEHICLE_NOT_OWNED_BY_CUSTOMER",
				OWNED_BY_ANOTHER.formatted("MR68FIA")));
	}

	@Test
	void shouldReportOwnershipBeforeNoCapacity() throws Exception {
		// Given — Bob, the only BRAKE_SERVICE technician, booked 09:00-10:30 with John's Focus
		post(Guest.JOHN_FOCUS.json(london, brakeService, START)).andExpect(status().isCreated());

		// When — a new guest with Maria's plate asks for brakes at 09:00
		ResultActions result = post(Guest.newGuest("Sam Taylor", "07400 333444", "MR68FIA")
			.json(london, brakeService, START));

		// Then
		result.andExpectAll(problem(HttpStatus.UNPROCESSABLE_CONTENT, "VEHICLE_NOT_OWNED_BY_CUSTOMER",
				OWNED_BY_ANOTHER.formatted("MR68FIA")));
	}

	@Test
	void shouldReportStartInThePastBeforeVinAlreadyRegistered() throws Exception {
		// When
		ResultActions result = post(ANA.withVin("WVWZZZ1KZ8W123456").json(london, oilChange, PAST));

		// Then
		result.andExpectAll(problem(HttpStatus.UNPROCESSABLE_CONTENT, "START_IN_PAST",
				"Requested start time 2020-01-06T09:00:00Z is in the past"));
	}

	@Test
	void shouldReportOutsideOpeningHoursBeforeVinAlreadyRegistered() throws Exception {
		// When
		ResultActions result = post(ANA.withVin("WVWZZZ1KZ8W123456").json(london, oilChange, DAY + "T07:45:00Z"));

		// Then
		result.andExpectAll(problem(HttpStatus.UNPROCESSABLE_CONTENT, "OUTSIDE_OPENING_HOURS",
				"Requested time 07:45-08:15 is outside opening hours 08:00-18:00 (Europe/London)"));
	}

	@Test
	void shouldReportVinAlreadyRegisteredBeforeServiceNotOffered() throws Exception {
		// Given
		long unoffered = id("INSERT INTO service_type (code, name, duration_minutes) "
				+ "VALUES ('IT_API_UNOFFERED', 'IT API service', 60) RETURNING id");

		// When
		ResultActions result = post(ANA.withVin("WVWZZZ1KZ8W123456").json(london, unoffered, START));

		// Then
		result.andExpectAll(problem(HttpStatus.UNPROCESSABLE_CONTENT, "VIN_ALREADY_REGISTERED",
				"VIN WVWZZZ1KZ8W123456 is already registered to another vehicle"));
	}

	@Test
	void shouldReportInvalidPlateBeforeStartInThePast() throws Exception {
		// When
		ResultActions result = post(ANA.withVehicle("AB12CDÉ", "Tesla", "Model 3").json(london, oilChange, PAST));

		// Then
		result.andExpectAll(invalidField("vehicle.registration",
				"'AB12CDÉ' must contain only letters, digits, spaces and hyphens"));
	}

	@Test
	void shouldReportBeanValidationErrorsAloneBeforeCheckingThePhone() throws Exception {
		// Given — make missing AND an invalid phone: two-stage 400, the phone needs the dealership's country
		Map<String, Object> request = Guest.newGuest("Sam Taylor", "12345", "IT 400").request(london, oilChange, START);
		section(request, "vehicle").remove("make");

		// When
		ResultActions result = post(Guest.toJson(request));

		// Then — only the Bean Validation entry
		result.andExpectAll(invalidField("vehicle.make", "must not be blank"));
	}

	// ── order of checks ────────────────────────────────────────────────────

	@Test
	void shouldValidateTheBodyBeforeLookingUpTheDealership() throws Exception {
		// Given — unknown dealership AND a missing name
		Map<String, Object> request = ANA.request(UNKNOWN_ID, oilChange, START);
		section(request, "customer").remove("name");

		// When
		ResultActions result = post(Guest.toJson(request));

		// Then
		result.andExpectAll(invalidField("customer.name", "must not be blank"));
	}

	@ParameterizedTest(name = "unknown {0}")
	@CsvSource({ "dealershipId, Dealership", "serviceTypeId, Service type" })
	void shouldReturn404ForUnknownDealershipOrServiceTypeBeforeCheckingThePhone(String field, String resource)
			throws Exception {
		// Given — the phone check needs the dealership's country, so it comes after the 404
		Map<String, Object> request = Guest.newGuest("Sam Taylor", "12345", "IT 404").request(london, oilChange, START);
		request.put(field, UNKNOWN_ID);

		// When
		ResultActions result = post(Guest.toJson(request));

		// Then
		result.andExpectAll(problem(HttpStatus.NOT_FOUND, "NOT_FOUND", resource + " with id 999999 does not exist"));
	}

	@Test
	void shouldReportInvalidPhoneBeforeStartInThePast() throws Exception {
		// When
		ResultActions result = post(Guest.newGuest("Sam Taylor", "12345", "IT 400").json(london, oilChange, PAST));

		// Then
		result.andExpectAll(invalidField("customer.phone",
				"'12345' is not a valid phone number for GB (the dealership's country)"));
	}

	@Test
	void shouldReportStartInThePastBeforeOwnership() throws Exception {
		// When — another customer's plate AND a past start
		ResultActions result = post(Guest.newGuest("Sam Taylor", "07400 333444", "LD19KXP")
			.json(london, oilChange, PAST));

		// Then
		result.andExpectAll(problem(HttpStatus.UNPROCESSABLE_CONTENT, "START_IN_PAST",
				"Requested start time 2020-01-06T09:00:00Z is in the past"));
	}

	@Test
	void shouldReportOutsideOpeningHoursBeforeOwnership() throws Exception {
		// When — another customer's plate AND 07:45 in London, before opening
		ResultActions result = post(Guest.newGuest("Sam Taylor", "07400 333444", "LD19KXP")
			.json(london, oilChange, DAY + "T07:45:00Z"));

		// Then
		result.andExpectAll(problem(HttpStatus.UNPROCESSABLE_CONTENT, "OUTSIDE_OPENING_HOURS",
				"Requested time 07:45-08:15 is outside opening hours 08:00-18:00 (Europe/London)"));
	}

	@Test
	void shouldReportOwnershipBeforeServiceNotOffered() throws Exception {
		// Given — a service nobody is qualified for
		long unoffered = id("INSERT INTO service_type (code, name, duration_minutes) "
				+ "VALUES ('IT_API_UNOFFERED', 'IT API service', 60) RETURNING id");

		// When — another customer's plate AND a service the dealership does not offer
		ResultActions result = post(Guest.newGuest("Sam Taylor", "07400 333444", "LD19KXP")
			.json(london, unoffered, START));

		// Then
		result.andExpectAll(problem(HttpStatus.UNPROCESSABLE_CONTENT, "VEHICLE_NOT_OWNED_BY_CUSTOMER",
				OWNED_BY_ANOTHER.formatted("LD19KXP")));
	}

	// ── rejected bookings leave no customer or vehicle behind ──────────────

	@Test
	void shouldLeaveNoNewCustomerOrVehicleWhenTheSlotIsFull() throws Exception {
		// Given — Bob, the only London BRAKE_SERVICE technician, is booked 09:00-10:30
		post(Guest.JOHN_FOCUS.json(london, brakeService, START)).andExpect(status().isCreated());

		// When — a first-time guest asks for the same slot
		ResultActions result = post(ANA.json(london, brakeService, START));

		// Then
		result.andExpectAll(problem(HttpStatus.CONFLICT, "NO_CAPACITY",
				"No qualified technician and service bay are both free from 09:00 to 10:30 (Europe/London) on "
						+ DAY + " at dealership " + london));
		assertThat(count("SELECT count(*) FROM customer WHERE phone = '+447400111222'")).isZero();
		assertThat(count("SELECT count(*) FROM vehicle WHERE registration = 'AB12CDE'")).isZero();
	}

	@Test
	void shouldLeaveNoNewVehicleWhenReturningCustomersBookingWithNewPlateIsFull() throws Exception {
		// Given
		post(Guest.MARIA_FIAT.json(london, brakeService, START)).andExpect(status().isCreated());

		// When
		ResultActions result = post(Guest.JOHN_FOCUS.withVehicle("LD70 NEW", "Kia", "Ceed")
			.json(london, brakeService, START));

		// Then
		result.andExpectAll(problem(HttpStatus.CONFLICT, "NO_CAPACITY",
				"No qualified technician and service bay are both free from 09:00 to 10:30 (Europe/London) on "
						+ DAY + " at dealership " + london));
		assertThat(count("SELECT count(*) FROM vehicle WHERE registration = 'LD70NEW'")).isZero();
	}

	@Test
	void shouldRejectStartInThePastBeforeWritingAnyCustomerOrVehicle() throws Exception {
		// When
		ResultActions result = post(ANA.json(london, oilChange, PAST));

		// Then
		result.andExpectAll(problem(HttpStatus.UNPROCESSABLE_CONTENT, "START_IN_PAST",
				"Requested start time 2020-01-06T09:00:00Z is in the past"));
	}

	@Test
	void shouldLeaveNoNewCustomerOrVehicleWhenTheServiceIsNotOffered() throws Exception {
		// Given
		long unoffered = id("INSERT INTO service_type (code, name, duration_minutes) "
				+ "VALUES ('IT_API_UNOFFERED', 'IT API service', 60) RETURNING id");

		// When
		ResultActions result = post(ANA.json(london, unoffered, START));

		// Then
		result.andExpectAll(problem(HttpStatus.UNPROCESSABLE_CONTENT, "SERVICE_NOT_OFFERED",
				"No technician at dealership " + london + " is qualified for service type IT_API_UNOFFERED"));
	}

	// ── GET /appointments/{reference} ──────────────────────────────────────

	@Test
	void shouldReturnTheSameConfirmationWhenGettingByReference() throws Exception {
		// Given
		ResultActions booked = post(ANA.json(london, oilChange, START)).andExpect(status().isCreated());
		String reference = referenceOf(booked);

		// When
		ResultActions result = perform(get(APPOINTMENTS + "/" + reference));

		// Then
		result.andExpect(status().isOk())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
			.andExpect(content().json(booked.andReturn().getResponse().getContentAsString(), JsonCompareMode.STRICT));
	}

	@ParameterizedTest(name = "reference {0}")
	@ValueSource(strings = { "AAAAAAAAAAAAAAAAAAAAAA", "1", "abc", "99999999999999999999" })
	void shouldReturn404WithoutEchoingWhenNoAppointmentMatchesTheReference(String reference) throws Exception {
		// Given — the table is not empty
		post(Guest.JOHN_FOCUS.json(london, oilChange, START)).andExpect(status().isCreated());

		// When
		ResultActions result = perform(get(APPOINTMENTS + "/" + reference));

		// Then
		result.andExpectAll(problem(HttpStatus.NOT_FOUND, "NOT_FOUND", NO_MATCH));
	}

	@Test
	void shouldReturn404WhenGettingAnExistingAppointmentByItsNumericId() throws Exception {
		// Given — sequential ids are guessable, so they are never a public identifier
		String reference = referenceOf(post(ANA.json(london, oilChange, START)).andExpect(status().isCreated()));
		long id = count("SELECT id FROM appointment WHERE " + Guest.BY_REFERENCE, reference);

		// When
		ResultActions result = perform(get(APPOINTMENTS + "/" + id));

		// Then
		result.andExpectAll(problem(HttpStatus.NOT_FOUND, "NOT_FOUND", NO_MATCH));
	}

	// ── round 2: start-time range, malformed sections ──────────────────────

	@Test
	void shouldReturn400AndWriteNothingWhenStartTimeIsBeyondYear9999() throws Exception {
		// When — a valid Instant that PostgreSQL's timestamptz cannot store
		ResultActions result = post(ANA.json(london, oilChange, "+300000-01-01T09:00:00Z"));

		// Then — a field error, and no customer or vehicle row for the new guest
		result.andExpectAll(invalidField("startTime",
				"must be between 0001-01-01T00:00:00Z and 9999-12-31T23:59:59Z"));
		assertNoNewCustomerOrVehicle();
	}

	@Test
	void shouldKeepTheStartInPastAnswerForAStartBeforeYearOne() throws Exception {
		// When — pin: the past check answers before any range check
		ResultActions result = post(ANA.json(london, oilChange, "-5000-01-01T09:00:00Z"));

		// Then
		result.andExpectAll(problem(HttpStatus.UNPROCESSABLE_CONTENT, "START_IN_PAST",
				"Requested start time -5000-01-01T09:00:00Z is in the past"));
	}

	@Test
	void shouldReturn400WhenCustomerIsNotAnObject() throws Exception {
		// Given
		Map<String, Object> request = ANA.request(london, oilChange, START);
		request.put("customer", "x");

		// When
		ResultActions result = post(Guest.toJson(request));

		// Then — the fallback message for a field whose type has no specific format
		result.andExpectAll(invalidField("customer", "has an invalid value"));
	}

	// ── no other customer's data, no internal ids ──────────────────────────

	@Test
	void shouldNoLongerListCustomers() throws Exception {
		// When
		ResultActions result = perform(get("/api/v1/customers"));

		// Then
		result.andExpectAll(problem(HttpStatus.NOT_FOUND, "NOT_FOUND", "No endpoint GET /api/v1/customers"));
	}

	@Test
	void shouldShowNoCustomerVehicleOrReferenceInTheDayView() throws Exception {
		// Given
		String reference = referenceOf(post(ANA.withVin("5YJ3E1EA7KF317000").json(london, oilChange, START))
			.andExpect(status().isCreated()));

		// When
		ResultActions result = perform(get(APPOINTMENTS).param("dealershipId", String.valueOf(london)).param("date", DAY));

		// Then
		result.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(1))
			.andExpect(jsonPath("$[0].id").doesNotExist())
			.andExpect(jsonPath("$[0].customerId").doesNotExist())
			.andExpect(jsonPath("$[0].customer").doesNotExist())
			.andExpect(jsonPath("$[0].vehicle").doesNotExist())
			.andExpect(jsonPath("$[0].bookingReference").doesNotExist());
		assertThat(result.andReturn().getResponse().getContentAsString())
			.doesNotContain(reference, "Ana Silva", "ana@example.com", "7400111222", "AB12CDE", "Tesla",
					"5YJ3E1EA7KF317000");
	}

	// ── helpers: HTTP ──────────────────────────────────────────────────────

	private ResultActions post(String body) throws Exception {
		return perform(MockMvcRequestBuilders.post(APPOINTMENTS)
			.contentType(MediaType.APPLICATION_JSON)
			.content(body));
	}

	/** Every request goes through here, so {@link #problem} can check that a 4xx wrote no row. */
	private ResultActions perform(RequestBuilder request) throws Exception {
		appointmentsBefore = count("SELECT count(*) FROM appointment");
		customersBefore = count("SELECT count(*) FROM customer");
		vehiclesBefore = count("SELECT count(*) FROM vehicle");
		return mvc.perform(request);
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> section(Map<String, Object> request, String name) {
		return (Map<String, Object>) request.get(name);
	}

	/**
	 * A value for {@code field} of exactly {@code length} characters. An email stays well-formed (64-character
	 * local part, labels of at most 63), so only its length can be wrong.
	 */
	private static String ofLength(String field, int length) {
		if (!field.equals("email")) {
			return "A".repeat(length);
		}
		int domainLength = length - 65;
		String domain = "com";
		while (domain.length() < domainLength) {
			domain = "b".repeat(Math.min(63, domainLength - domain.length() - 1)) + "." + domain;
		}
		String email = "a".repeat(64) + "@" + domain;
		assertThat(email).hasSize(length);
		return email;
	}

	private static String controlCharacter(String name) {
		return name.equals("NUL") ? "\u0000" : "\n";
	}

	private static String referenceOf(ResultActions result) throws Exception {
		return JsonPath.read(result.andReturn().getResponse().getContentAsString(), "$.bookingReference");
	}

	/** VALIDATION_FAILED with exactly one invalid field. */
	private ResultMatcher[] invalidField(String field, String message) {
		ResultMatcher[] problem = problem(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED",
				"Request has invalid fields: " + field + " " + message);
		ResultMatcher[] matchers = Arrays.copyOf(problem, problem.length + 3);
		matchers[problem.length] = jsonPath("$.errors.length()").value(1);
		matchers[problem.length + 1] = jsonPath("$.errors[0].field").value(field);
		matchers[problem.length + 2] = jsonPath("$.errors[0].message").value(message);
		return matchers;
	}

	/**
	 * RFC 9457 problem with the project's {@code code} extension and an exact, human-readable detail, and no
	 * appointment, customer or vehicle row written by the failed request.
	 */
	private ResultMatcher[] problem(HttpStatus status, String code, String detail) {
		return new ResultMatcher[] {
				status().is(status.value()),
				content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON),
				jsonPath("$.status").value(status.value()),
				jsonPath("$.title").isNotEmpty(),
				jsonPath("$.code").value(code),
				jsonPath("$.detail").value(detail),
				result -> {
					assertThat(count("SELECT count(*) FROM appointment")).as("appointment rows after a %d", status.value())
						.isEqualTo(appointmentsBefore);
					assertThat(count("SELECT count(*) FROM customer")).as("customer rows after a %d", status.value())
						.isEqualTo(customersBefore);
					assertThat(count("SELECT count(*) FROM vehicle")).as("vehicle rows after a %d", status.value())
						.isEqualTo(vehiclesBefore);
				} };
	}

	// ── helpers: database ──────────────────────────────────────────────────

	private void deleteAll() {
		Guest.deleteBookingsAndGuests(jdbc);
		jdbc.update("DELETE FROM service_type WHERE code LIKE 'IT\\_API\\_%'");
	}

	private void assertNoNewCustomerOrVehicle() {
		assertThat(count("SELECT count(*) FROM customer")).as("customer rows").isEqualTo(customersBefore);
		assertThat(count("SELECT count(*) FROM vehicle")).as("vehicle rows").isEqualTo(vehiclesBefore);
	}

	private void assertJohnUnchanged() {
		assertThat(jdbc.queryForMap("SELECT name, email, phone FROM customer WHERE id = ?", john))
			.containsExactlyInAnyOrderEntriesOf(Map.of("name", "John Carter", "email", "john.carter@example.com",
					"phone", "+447400123456"));
	}

	private Map<String, Object> appointmentRow(String reference) {
		return jdbc.queryForMap("""
				SELECT dealership_id, customer_id, vehicle_id, service_type_id, technician_id, service_bay_id, status
				FROM appointment WHERE %s
				""".formatted(Guest.BY_REFERENCE), reference);
	}

	private long customer(String phone) {
		return id("SELECT id FROM customer WHERE phone = ?", phone);
	}

	private long vehicle(String registration) {
		return id("SELECT id FROM vehicle WHERE registration = ?", registration);
	}

	private long count(String sql, Object... args) {
		return jdbc.queryForObject(sql, Long.class, args);
	}

	private long id(String sql, Object... args) {
		return jdbc.queryForObject(sql, Long.class, args);
	}

}

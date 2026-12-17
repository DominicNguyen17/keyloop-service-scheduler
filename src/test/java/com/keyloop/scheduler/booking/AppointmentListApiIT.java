package com.keyloop.scheduler.booking;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@code GET /api/v1/appointments?dealershipId=&date=}: the dealership's day view for the frontend test harness.
 * Every appointment of a dealership (CONFIRMED and CANCELLED) whose start falls on a LOCAL date in the
 * dealership's zone, sorted by start time then id. Since guest booking an item carries only status, service type,
 * technician, bay and times: no appointment id, no customer or vehicle data, no booking reference.
 * <p>
 * Not {@code @Transactional}, for the same reason as {@link AppointmentApiIT}; appointments and non-demo customers
 * and vehicles are deleted around every test. Rows outside opening hours or CANCELLED from the start are inserted
 * with plain JDBC. 2099-01-05 is a Monday in GMT/CET; 2099-07-05 is a Sunday in BST/CEST.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class AppointmentListApiIT {

	private static final String APPOINTMENTS = "/api/v1/appointments";
	private static final String DAY = "2099-01-05";
	private static final String NEXT_DAY = "2099-01-06";
	private static final long UNKNOWN_ID = 999_999;

	/** One day-view item, in field order: status, service type, technician, bay, start, end. */
	private static final String ITEM = """
			{"status": "%s",
			 "serviceType": {"id": %d, "code": "%s", "name": "%s", "durationMinutes": %d},
			 "technician":  {"id": %d, "name": "%s"},
			 "serviceBay":  {"id": %d, "name": "%s"},
			 "startTime": "%s",
			 "endTime":   "%s"}""";

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	// seed ids, looked up by natural key
	long london;
	long berlin;
	long oilChange;
	long brakeService;
	long fullService;
	long john;
	long lena;
	long focus; // John's LD19KXP
	long golf; // Lena's BLF1234
	long alice; // London
	long bob; // London
	long londonBay1;
	long londonBay2;

	long appointmentsBeforeRequest;

	@BeforeEach
	void setUp() {
		Guest.deleteBookingsAndGuests(jdbc);
		london = id("SELECT id FROM dealership WHERE name = ?", "Keyloop London");
		berlin = id("SELECT id FROM dealership WHERE name = ?", "Keyloop Berlin");
		oilChange = id("SELECT id FROM service_type WHERE code = ?", "OIL_CHANGE");
		brakeService = id("SELECT id FROM service_type WHERE code = ?", "BRAKE_SERVICE");
		fullService = id("SELECT id FROM service_type WHERE code = ?", "FULL_SERVICE");
		john = id("SELECT id FROM customer WHERE phone = ?", "+447400123456");
		lena = id("SELECT id FROM customer WHERE phone = ?", "+4915123456789");
		focus = id("SELECT id FROM vehicle WHERE registration = ?", "LD19KXP");
		golf = id("SELECT id FROM vehicle WHERE registration = ?", "BLF1234");
		alice = technician("Alice Smith");
		bob = technician("Bob Jones");
		londonBay1 = bay(london, "Bay 1");
		londonBay2 = bay(london, "Bay 2");
	}

	@AfterEach
	void tearDown() {
		Guest.deleteBookingsAndGuests(jdbc);
	}

	// ── happy path ─────────────────────────────────────────────────────────

	@Test
	void shouldListOnlyThatDealershipsAppointmentsOnTheDateSortedByStart() throws Exception {
		// Given — booked out of start order; a London booking the next day and a Berlin one the same day must not show
		bookCreated(london, Guest.MARIA_FIAT, oilChange, DAY + "T11:00:00Z"); // Alice, Bay 1
		bookCreated(london, Guest.JOHN_FOCUS, brakeService, DAY + "T09:00:00Z"); // Bob, Bay 1
		bookCreated(london, Guest.LENA_GOLF, oilChange, NEXT_DAY + "T09:00:00Z");
		bookCreated(berlin, Guest.LENA_GOLF, oilChange, DAY + "T09:00:00Z");

		// When
		ResultActions result = list(london, DAY);

		// Then — exactly these fields, earliest start first; STRICT, so any id, customer or vehicle field fails
		result.andExpect(status().isOk())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
			.andExpect(content().json("[" + item("CONFIRMED", brakeService, "BRAKE_SERVICE", "Brake service", 90,
					bob, "Bob Jones", londonBay1, "Bay 1", DAY + "T09:00:00Z", DAY + "T10:30:00Z") + ", "
					+ item("CONFIRMED", oilChange, "OIL_CHANGE", "Oil change", 30, alice, "Alice Smith", londonBay1,
							"Bay 1", DAY + "T11:00:00Z", DAY + "T11:30:00Z") + "]", JsonCompareMode.STRICT));
	}

	@Test
	void shouldIncludeCancelledAppointmentsWithTheirStatus() throws Exception {
		// Given — a CANCELLED FULL_SERVICE 09:00-11:00 and a CONFIRMED booking at 10:00 on the freed resources
		insertAppointment(london, john, focus, fullService, alice, londonBay1, DAY + "T09:00:00Z", DAY + "T11:00:00Z",
				"CANCELLED");
		bookCreated(london, Guest.MARIA_FIAT, oilChange, DAY + "T10:00:00Z");

		// When
		ResultActions result = list(london, DAY);

		// Then
		result.andExpect(status().isOk())
			.andExpect(content().json("[" + item("CANCELLED", fullService, "FULL_SERVICE", "Full service", 120,
					alice, "Alice Smith", londonBay1, "Bay 1", DAY + "T09:00:00Z", DAY + "T11:00:00Z") + ", "
					+ item("CONFIRMED", oilChange, "OIL_CHANGE", "Oil change", 30, alice, "Alice Smith", londonBay1,
							"Bay 1", DAY + "T10:00:00Z", DAY + "T10:30:00Z") + "]", JsonCompareMode.STRICT));
	}

	@Test
	void shouldSortAppointmentsWithTheSameStartById() throws Exception {
		// Given — same start; the first row has the higher technician and bay ids, so only id order puts it first
		insertAppointment(london, lena, golf, oilChange, bob, londonBay2, DAY + "T09:00:00Z", DAY + "T09:30:00Z",
				"CONFIRMED");
		insertAppointment(london, john, focus, oilChange, alice, londonBay1, DAY + "T09:00:00Z", DAY + "T09:30:00Z",
				"CONFIRMED");

		// When
		ResultActions result = list(london, DAY);

		// Then — the items have no id, so the order shows in the technicians
		result.andExpect(status().isOk());
		assertThat(technicianIds(result)).containsExactly(bob, alice);
	}

	@ParameterizedTest(name = "{0}")
	@CsvSource(delimiter = '|', textBlock = """
			Berlin 00:30 CET is the next local day      | Keyloop Berlin | Dieter Müller | 2099-01-05T23:30:00Z | 2099-01-06 | 2099-01-05
			Berlin local midnight starts the new day    | Keyloop Berlin | Dieter Müller | 2099-01-05T23:00:00Z | 2099-01-06 | 2099-01-05
			Berlin 23:59 CET is still the same day      | Keyloop Berlin | Dieter Müller | 2099-01-05T22:59:00Z | 2099-01-05 | 2099-01-06
			Berlin 00:30 CEST uses the summer offset    | Keyloop Berlin | Dieter Müller | 2099-07-05T22:30:00Z | 2099-07-06 | 2099-07-05
			London 00:30 BST is the next local day      | Keyloop London | Alice Smith   | 2099-07-05T23:30:00Z | 2099-07-06 | 2099-07-05
			""")
	void shouldGroupByLocalDateInTheDealershipsZone(String scenario, String dealershipName, String technicianName,
			String start, String listedOn, String notListedOn) throws Exception {
		// Given — outside opening hours, so inserted with plain JDBC; 30 minutes long
		long dealership = id("SELECT id FROM dealership WHERE name = ?", dealershipName);
		long technician = technician(technicianName);
		String end = Instant.parse(start).plus(Duration.ofMinutes(30)).toString();
		insertAppointment(dealership, lena, golf, oilChange, technician, bay(dealership, "Bay 1"), start, end,
				"CONFIRMED");

		// When
		ResultActions onLocalDate = list(dealership, listedOn);
		ResultActions onUtcNeighbour = list(dealership, notListedOn);

		// Then
		onLocalDate.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(1))
			.andExpect(jsonPath("$[0].startTime").value(start));
		assertThat(technicianIds(onLocalDate)).containsExactly(technician);
		onUtcNeighbour.andExpect(status().isOk())
			.andExpect(content().json("[]", JsonCompareMode.STRICT));
	}

	@Test
	void shouldReturnEmptyArrayWhenDayHasNoAppointments() throws Exception {
		// Given — only the next day is booked
		bookCreated(london, Guest.JOHN_FOCUS, oilChange, NEXT_DAY + "T09:00:00Z");

		// When
		ResultActions result = list(london, DAY);

		// Then
		result.andExpect(status().isOk())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
			.andExpect(content().json("[]", JsonCompareMode.STRICT));
	}

	// ── 400 / 404 ──────────────────────────────────────────────────────────

	@Test
	void shouldReturn400WhenDateIsMissing() throws Exception {
		// When
		ResultActions result = list(london, null);

		// Then
		result.andExpectAll(invalidField("date", "is required"));
	}

	@Test
	void shouldReturn400WhenDealershipIdIsMissing() throws Exception {
		// When
		ResultActions result = list(null, DAY);

		// Then
		result.andExpectAll(invalidField("dealershipId", "is required"));
	}

	@Test
	void shouldReturn400ListingBothParametersWhenBothAreMissing() throws Exception {
		// When
		ResultActions result = list(null, null);

		// Then — in field-name order
		result.andExpectAll(problem(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED",
				"Request has invalid fields: date is required; dealershipId is required"))
			.andExpect(jsonPath("$.errors.length()").value(2))
			.andExpect(jsonPath("$.errors[0].field").value("date"))
			.andExpect(jsonPath("$.errors[0].message").value("is required"))
			.andExpect(jsonPath("$.errors[1].field").value("dealershipId"))
			.andExpect(jsonPath("$.errors[1].message").value("is required"));
	}

	@ParameterizedTest(name = "date {0}")
	@ValueSource(strings = { "abc", "2099-02-30", "05/01/2099" })
	void shouldReturn400WhenDateIsNotAnIsoDate(String date) throws Exception {
		// When
		ResultActions result = list(london, date);

		// Then
		result.andExpectAll(invalidField("date", "must be a date in ISO format, e.g. 2099-01-05"));
	}

	/** The query parameter as received (MockMvc does not URL-decode params, so {@code +} is literal here). */
	@ParameterizedTest(name = "date {0}")
	@ValueSource(strings = { "+999999999-12-31", "+300000-01-01", "-5000-01-01", "0000-01-01" })
	void shouldReturn400WhenDateIsOutsideYearsOneTo9999(String date) throws Exception {
		// When
		ResultActions result = list(london, date);

		// Then — never a 500 from date arithmetic or a timestamptz overflow
		result.andExpectAll(invalidField("date", "must be between 0001-01-01 and 9999-12-31"));
	}

	@ParameterizedTest(name = "dealershipId {0}")
	@ValueSource(strings = { "abc", "1.9", "99999999999999999999" })
	void shouldReturn400WhenDealershipIdIsNotAWholeNumber(String dealershipId) throws Exception {
		// When
		ResultActions result = list(dealershipId, DAY);

		// Then
		result.andExpectAll(invalidField("dealershipId", "must be a whole number"));
	}

	@Test
	void shouldReturn404WhenDealershipDoesNotExist() throws Exception {
		// When
		ResultActions result = list(UNKNOWN_ID, DAY);

		// Then
		result.andExpectAll(problem(HttpStatus.NOT_FOUND, "NOT_FOUND", "Dealership with id 999999 does not exist"));
	}

	// ── helpers: HTTP ──────────────────────────────────────────────────────

	/** {@code null} omits the parameter. */
	private ResultActions list(Object dealershipId, String date) throws Exception {
		MockHttpServletRequestBuilder request = get(APPOINTMENTS);
		if (dealershipId != null) {
			request.param("dealershipId", String.valueOf(dealershipId));
		}
		if (date != null) {
			request.param("date", date);
		}
		return perform(request);
	}

	private void bookCreated(long dealership, Guest guest, long serviceType, String start) throws Exception {
		perform(MockMvcRequestBuilders.post(APPOINTMENTS)
			.contentType(MediaType.APPLICATION_JSON)
			.content(guest.json(dealership, serviceType, start))).andExpect(status().isCreated());
	}

	/** Every request goes through here, so {@link #problem} can check that a 4xx wrote no appointment row. */
	private ResultActions perform(RequestBuilder request) throws Exception {
		appointmentsBeforeRequest = appointmentCount();
		return mvc.perform(request);
	}

	private static String item(String status, long serviceTypeId, String code, String serviceName, int minutes,
			long technicianId, String technicianName, long bayId, String bayName, String start, String end) {
		return ITEM.formatted(status, serviceTypeId, code, serviceName, minutes, technicianId, technicianName, bayId,
				bayName, start, end);
	}

	private static List<Long> technicianIds(ResultActions result) throws Exception {
		List<Number> ids = JsonPath.read(result.andReturn().getResponse().getContentAsString(), "$[*].technician.id");
		return ids.stream().map(Number::longValue).toList();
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
	 * RFC 9457 problem with the project's {@code code} extension and an exact, human-readable detail,
	 * and no appointment row written by the failed request.
	 */
	private ResultMatcher[] problem(HttpStatus status, String code, String detail) {
		return new ResultMatcher[] {
				status().is(status.value()),
				content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON),
				jsonPath("$.status").value(status.value()),
				jsonPath("$.title").isNotEmpty(),
				jsonPath("$.code").value(code),
				jsonPath("$.detail").value(detail),
				result -> assertThat(appointmentCount()).as("appointment rows after a %d response", status.value())
					.isEqualTo(appointmentsBeforeRequest) };
	}

	// ── helpers: database ──────────────────────────────────────────────────

	/** Plain JDBC, so the row can be CANCELLED from the start or lie outside opening hours; random reference hash. */
	private void insertAppointment(long dealership, long customer, long vehicle, long serviceType, long technician,
			long bay, String start, String end, String status) {
		jdbc.update("""
				INSERT INTO appointment (dealership_id, customer_id, vehicle_id, service_type_id, technician_id,
				                         service_bay_id, start_time, end_time, status, booking_reference_hash)
				VALUES (?, ?, ?, ?, ?, ?, CAST(? AS timestamptz), CAST(? AS timestamptz), ?,
				        sha256(convert_to(gen_random_uuid()::text, 'UTF8')))
				""", dealership, customer, vehicle, serviceType, technician, bay, start, end, status);
	}

	private long appointmentCount() {
		return id("SELECT count(*) FROM appointment");
	}

	private long technician(String name) {
		return id("SELECT id FROM technician WHERE name = ?", name);
	}

	private long bay(long dealership, String name) {
		return id("SELECT id FROM service_bay WHERE dealership_id = ? AND name = ?", dealership, name);
	}

	private long id(String sql, Object... args) {
		return jdbc.queryForObject(sql, Long.class, args);
	}

}

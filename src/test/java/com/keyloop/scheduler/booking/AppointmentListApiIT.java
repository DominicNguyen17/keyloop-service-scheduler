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
 * {@code GET /api/v1/appointments?dealershipId=&date=}: every appointment of a dealership (CONFIRMED and
 * CANCELLED) whose start falls on a LOCAL date in the dealership's zone, as the same items
 * {@code GET /appointments/{id}} returns, sorted by start time then id.
 * <p>
 * Not {@code @Transactional}, for the same reason as {@link AppointmentApiIT}; appointments are deleted
 * around every test. Rows outside opening hours or CANCELLED from the start are inserted with plain JDBC.
 * 2099-01-05 is a Monday in GMT/CET; 2099-07-05 is a Sunday in BST/CEST.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class AppointmentListApiIT {

	private static final String APPOINTMENTS = "/api/v1/appointments";
	private static final String DAY = "2099-01-05";
	private static final String NEXT_DAY = "2099-01-06";
	private static final long UNKNOWN_ID = 999_999;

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
	long maria;
	long lena;
	long focus; // John's
	long fiat; // Maria's
	long golf; // Lena's
	long alice; // London
	long bob; // London

	long appointmentsBeforeRequest;

	@BeforeEach
	void setUp() {
		jdbc.update("DELETE FROM appointment");
		london = id("SELECT id FROM dealership WHERE name = ?", "Keyloop London");
		berlin = id("SELECT id FROM dealership WHERE name = ?", "Keyloop Berlin");
		oilChange = id("SELECT id FROM service_type WHERE code = ?", "OIL_CHANGE");
		brakeService = id("SELECT id FROM service_type WHERE code = ?", "BRAKE_SERVICE");
		fullService = id("SELECT id FROM service_type WHERE code = ?", "FULL_SERVICE");
		john = id("SELECT id FROM customer WHERE email = ?", "john.carter@example.com");
		maria = id("SELECT id FROM customer WHERE email = ?", "maria.rossi@example.com");
		lena = id("SELECT id FROM customer WHERE email = ?", "lena.fischer@example.com");
		focus = id("SELECT id FROM vehicle WHERE vin = ?", "WF0XXXGCDX1234567");
		fiat = id("SELECT id FROM vehicle WHERE vin = ?", "ZFA31200000123456");
		golf = id("SELECT id FROM vehicle WHERE vin = ?", "WVWZZZ1KZ8W123456");
		alice = technician("Alice Smith");
		bob = technician("Bob Jones");
	}

	@AfterEach
	void tearDown() {
		jdbc.update("DELETE FROM appointment");
	}

	// ── happy path ─────────────────────────────────────────────────────────

	@Test
	void shouldListOnlyThatDealershipsAppointmentsOnTheDateSortedByStart() throws Exception {
		// Given — booked out of start order; a London booking the next day and a Berlin one the same day must not show
		String late = bodyOf(bookCreated(london, maria, fiat, oilChange, DAY + "T11:00:00Z"));
		String early = bodyOf(bookCreated(london, john, focus, brakeService, DAY + "T09:00:00Z"));
		bookCreated(london, lena, golf, oilChange, NEXT_DAY + "T09:00:00Z");
		bookCreated(berlin, lena, golf, oilChange, DAY + "T09:00:00Z");

		// When
		ResultActions result = list(london, DAY);

		// Then — exactly the items GET /appointments/{id} returns, earliest start first
		result.andExpect(status().isOk())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
			.andExpect(content().json("[" + early + ", " + late + "]", JsonCompareMode.STRICT));
	}

	@Test
	void shouldIncludeCancelledAppointmentsWithTheirStatus() throws Exception {
		// Given — a CANCELLED FULL_SERVICE 09:00-11:00 and a CONFIRMED booking at 10:00 on the freed resources
		long cancelled = insertAppointment(london, john, focus, fullService, alice, bay(london, "Bay 1"),
				DAY + "T09:00:00Z", DAY + "T11:00:00Z", "CANCELLED");
		String confirmed = bodyOf(bookCreated(london, maria, fiat, oilChange, DAY + "T10:00:00Z"));
		String cancelledBody = bodyOf(perform(get(APPOINTMENTS + "/" + cancelled)).andExpect(status().isOk()));

		// When
		ResultActions result = list(london, DAY);

		// Then
		result.andExpect(status().isOk())
			.andExpect(jsonPath("$[0].id").value(cancelled))
			.andExpect(jsonPath("$[0].status").value("CANCELLED"))
			.andExpect(jsonPath("$[1].status").value("CONFIRMED"))
			.andExpect(content().json("[" + cancelledBody + ", " + confirmed + "]", JsonCompareMode.STRICT));
	}

	@Test
	void shouldSortAppointmentsWithTheSameStartById() throws Exception {
		// Given — same start; the first row has the higher technician and bay ids, so only id order puts it first
		long first = insertAppointment(london, maria, fiat, oilChange, bob, bay(london, "Bay 2"),
				DAY + "T09:00:00Z", DAY + "T09:30:00Z", "CONFIRMED");
		long second = insertAppointment(london, john, focus, oilChange, alice, bay(london, "Bay 1"),
				DAY + "T09:00:00Z", DAY + "T09:30:00Z", "CONFIRMED");

		// When
		ResultActions result = list(london, DAY);

		// Then
		result.andExpect(status().isOk());
		assertThat(ids(result)).containsExactly(first, second);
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
		String end = Instant.parse(start).plus(Duration.ofMinutes(30)).toString();
		long appointment = insertAppointment(dealership, lena, golf, oilChange, technician(technicianName),
				bay(dealership, "Bay 1"), start, end, "CONFIRMED");

		// When
		ResultActions onLocalDate = list(dealership, listedOn);
		ResultActions onUtcNeighbour = list(dealership, notListedOn);

		// Then
		onLocalDate.andExpect(status().isOk())
			.andExpect(jsonPath("$[0].startTime").value(start));
		assertThat(ids(onLocalDate)).containsExactly(appointment);
		onUtcNeighbour.andExpect(status().isOk())
			.andExpect(content().json("[]", JsonCompareMode.STRICT));
	}

	@Test
	void shouldReturnEmptyArrayWhenDayHasNoAppointments() throws Exception {
		// Given — only the next day is booked
		bookCreated(london, john, focus, oilChange, NEXT_DAY + "T09:00:00Z");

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

	private ResultActions bookCreated(long dealership, long customer, long vehicle, long serviceType, String start)
			throws Exception {
		String body = """
				{"dealershipId": %d, "customerId": %d, "vehicleId": %d, "serviceTypeId": %d, "startTime": "%s"}"""
			.formatted(dealership, customer, vehicle, serviceType, start);
		return perform(MockMvcRequestBuilders.post(APPOINTMENTS)
			.contentType(MediaType.APPLICATION_JSON)
			.content(body)).andExpect(status().isCreated());
	}

	/** Every request goes through here, so {@link #problem} can check that a 4xx wrote no appointment row. */
	private ResultActions perform(RequestBuilder request) throws Exception {
		appointmentsBeforeRequest = appointmentCount();
		return mvc.perform(request);
	}

	private static String bodyOf(ResultActions result) throws Exception {
		return result.andReturn().getResponse().getContentAsString();
	}

	private static List<Long> ids(ResultActions result) throws Exception {
		List<Number> ids = JsonPath.read(bodyOf(result), "$[*].id");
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

	/** Plain JDBC, so the row can be CANCELLED from the start or lie outside opening hours. */
	private long insertAppointment(long dealership, long customer, long vehicle, long serviceType, long technician,
			long bay, String start, String end, String status) {
		return id("""
				INSERT INTO appointment (dealership_id, customer_id, vehicle_id, service_type_id, technician_id,
				                         service_bay_id, start_time, end_time, status)
				VALUES (?, ?, ?, ?, ?, ?, CAST(? AS timestamptz), CAST(? AS timestamptz), ?) RETURNING id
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

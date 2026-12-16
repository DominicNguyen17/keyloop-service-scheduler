package com.keyloop.scheduler.booking;

import java.util.Arrays;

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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.ResultMatcher;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Request-shape and framework errors of the appointments API: missing fields, bodies that are not
 * JSON, fields of the wrong type or format, bad path variables, unknown routes, wrong methods and media
 * types. Each must still be a {@code application/problem+json} with a {@code code} and an exact detail
 * (CLAUDE.md rule 6), and must not write an appointment row.
 * <p>
 * Not {@code @Transactional}, for the same reason as {@link AppointmentApiIT}; appointments are deleted
 * around every test.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class AppointmentApiErrorsIT {

	private static final String APPOINTMENTS = "/api/v1/appointments";
	private static final String TIMESTAMP_FORMAT = "must be an ISO-8601 timestamp with offset, e.g. 2099-01-05T09:00:00Z";
	private static final String WHOLE_NUMBER = "must be a whole number";

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	// seed ids, looked up by natural key, so only the field under test is wrong
	long london;
	long john;
	long focus;
	long oilChange;

	long appointmentsBeforeRequest;

	@BeforeEach
	void setUp() {
		jdbc.update("DELETE FROM appointment");
		london = id("SELECT id FROM dealership WHERE name = 'Keyloop London'");
		john = id("SELECT id FROM customer WHERE email = 'john.carter@example.com'");
		focus = id("SELECT id FROM vehicle WHERE vin = 'WF0XXXGCDX1234567'");
		oilChange = id("SELECT id FROM service_type WHERE code = 'OIL_CHANGE'");
	}

	@AfterEach
	void tearDown() {
		jdbc.update("DELETE FROM appointment");
	}

	// ── 400: missing fields ────────────────────────────────────────────────

	@Test
	void shouldReturn400WhenStartTimeIsMissing() throws Exception {
		// Given
		String body = body(london, john, focus, oilChange, null);

		// When
		ResultActions result = post(body);

		// Then
		result.andExpectAll(invalidField("startTime", "must not be null"));
	}

	@Test
	void shouldReturn400ListingEveryInvalidFieldWhenSeveralAreMissing() throws Exception {
		// Given — dealershipId omitted, serviceTypeId explicitly null, startTime omitted
		String body = """
				{"customerId": %d, "vehicleId": %d, "serviceTypeId": null}""".formatted(john, focus);

		// When
		ResultActions result = post(body);

		// Then
		result.andExpectAll(problem(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED",
				"Request has invalid fields: dealershipId must not be null; serviceTypeId must not be null; "
						+ "startTime must not be null"))
			.andExpect(jsonPath("$.errors.length()").value(3))
			.andExpect(jsonPath("$.errors[*].field", containsInAnyOrder("dealershipId", "serviceTypeId", "startTime")))
			.andExpect(jsonPath("$.errors[*].message", everyItem(is("must not be null"))));
	}

	// ── 400: body is not JSON ──────────────────────────────────────────────

	@ParameterizedTest(name = "{0}")
	@CsvSource(delimiter = '|', quoteCharacter = '\'', textBlock = """
			broken JSON | '{"dealershipId": 1, "customerId": '
			empty body  | ''
			""")
	void shouldReturn400WhenBodyIsMalformed(String scenario, String body) throws Exception {
		// When
		ResultActions result = post(body == null ? "" : body);

		// Then
		result.andExpectAll(problem(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST",
				"Request body is missing or is not valid JSON"));
	}

	// ── 400: valid JSON, field of the wrong type or format ─────────────────

	@ParameterizedTest(name = "startTime {0}")
	@ValueSource(strings = {
			"\"not-a-time\"",
			"\"2099-01-05T09:00:00\"", // no offset
			"4102470000", // epoch seconds are not accepted
	})
	void shouldReturn400WhenStartTimeIsNotAnIsoTimestampWithOffset(String startTime) throws Exception {
		// Given
		String body = body(london, john, focus, oilChange, startTime);

		// When
		ResultActions result = post(body);

		// Then
		result.andExpectAll(invalidField("startTime", TIMESTAMP_FORMAT));
	}

	@ParameterizedTest(name = "dealershipId {0}")
	@ValueSource(strings = { "\"abc\"", "1.9" })
	void shouldReturn400WhenIdIsNotAWholeNumber(String dealershipId) throws Exception {
		// Given
		String body = """
				{"dealershipId": %s, "customerId": %d, "vehicleId": %d, "serviceTypeId": %d,
				 "startTime": "2099-01-05T09:00:00Z"}""".formatted(dealershipId, john, focus, oilChange);

		// When
		ResultActions result = post(body);

		// Then
		result.andExpectAll(invalidField("dealershipId", WHOLE_NUMBER));
	}

	@ParameterizedTest(name = "startTime {0}")
	@ValueSource(strings = { "2099-01-05T09:00:30Z", "2099-01-05T09:00:00.123Z" })
	void shouldReturn400WhenStartTimeIsNotOnAWholeMinute(String startTime) throws Exception {
		// Given — otherwise bookable: London is open and Alice is free
		String body = body(london, john, focus, oilChange, "\"" + startTime + "\"");

		// When
		ResultActions result = post(body);

		// Then
		result.andExpectAll(invalidField("startTime", "must be on a whole minute"));
	}

	// ── framework errors ───────────────────────────────────────────────────

	@ParameterizedTest(name = "id {0}")
	@ValueSource(strings = { "abc", "99999999999999999999" })
	void shouldReturn400WhenAppointmentIdIsNotAWholeNumber(String id) throws Exception {
		// When
		ResultActions result = perform(get(APPOINTMENTS + "/" + id));

		// Then
		result.andExpectAll(invalidField("id", WHOLE_NUMBER));
	}

	@Test
	void shouldReturn404WhenRouteDoesNotExist() throws Exception {
		// When
		ResultActions result = perform(get("/api/v1/nope"));

		// Then
		result.andExpectAll(problem(HttpStatus.NOT_FOUND, "NOT_FOUND", "No endpoint GET /api/v1/nope"));
	}

	@Test
	void shouldReturn405WhenMethodIsNotSupported() throws Exception {
		// When
		ResultActions result = perform(delete(APPOINTMENTS + "/1"));

		// Then
		result.andExpectAll(problem(HttpStatus.METHOD_NOT_ALLOWED, "METHOD_NOT_ALLOWED",
				"Method DELETE is not supported for /api/v1/appointments/1"));
	}

	@Test
	void shouldReturn415WhenContentTypeIsNotJson() throws Exception {
		// Given — a valid body, sent as text/plain
		String body = body(london, john, focus, oilChange, "\"2099-01-05T09:00:00Z\"");

		// When
		ResultActions result = perform(MockMvcRequestBuilders.post(APPOINTMENTS)
			.contentType(MediaType.TEXT_PLAIN)
			.content(body));

		// Then
		result.andExpectAll(problem(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE",
				"Content type text/plain is not supported; use application/json"));
	}

	// ── helpers ────────────────────────────────────────────────────────────

	/** {@code startTime} is raw JSON (quoted string, number, ...) or {@code null} to omit the field. */
	private static String body(long dealership, long customer, long vehicle, long serviceType, String startTime) {
		return """
				{"dealershipId": %d, "customerId": %d, "vehicleId": %d, "serviceTypeId": %d%s}"""
			.formatted(dealership, customer, vehicle, serviceType,
					startTime == null ? "" : ", \"startTime\": " + startTime);
	}

	private ResultActions post(String body) throws Exception {
		return perform(MockMvcRequestBuilders.post(APPOINTMENTS)
			.contentType(MediaType.APPLICATION_JSON)
			.content(body));
	}

	/** Every request goes through here, so {@link #problem} can check that a 4xx wrote no appointment row. */
	private ResultActions perform(RequestBuilder request) throws Exception {
		appointmentsBeforeRequest = appointmentCount();
		return mvc.perform(request);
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

	private long appointmentCount() {
		return id("SELECT count(*) FROM appointment");
	}

	private long id(String sql) {
		return jdbc.queryForObject(sql, Long.class);
	}

}

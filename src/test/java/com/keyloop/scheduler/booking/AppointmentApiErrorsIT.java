package com.keyloop.scheduler.booking;

import java.util.Arrays;
import java.util.Map;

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
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Request-shape and framework errors of the appointments API: missing fields, bodies that are not
 * JSON, fields of the wrong type or format, unknown routes, wrong methods and media types. Each must still be
 * a {@code application/problem+json} with a {@code code} and an exact detail (CLAUDE.md rule 6), and must not
 * write an appointment row. Errors in the guest's customer and vehicle details live in {@link GuestBookingApiIT}.
 * <p>
 * Not {@code @Transactional}, for the same reason as {@link AppointmentApiIT}; appointments and non-demo customers
 * and vehicles are deleted around every test.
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
	long oilChange;

	long appointmentsBeforeRequest;

	@BeforeEach
	void setUp() {
		Guest.deleteBookingsAndGuests(jdbc);
		london = id("SELECT id FROM dealership WHERE name = 'Keyloop London'");
		oilChange = id("SELECT id FROM service_type WHERE code = 'OIL_CHANGE'");
	}

	@AfterEach
	void tearDown() {
		Guest.deleteBookingsAndGuests(jdbc);
	}

	// ── 400: missing fields ────────────────────────────────────────────────

	@Test
	void shouldReturn400WhenStartTimeIsMissing() throws Exception {
		// Given
		String body = body(london, oilChange, null);

		// When
		ResultActions result = post(body);

		// Then
		result.andExpectAll(invalidField("startTime", "must not be null"));
	}

	@Test
	void shouldReturn400ListingEveryInvalidFieldWhenSeveralAreMissing() throws Exception {
		// Given — dealershipId omitted, serviceTypeId explicitly null, startTime omitted; customer and vehicle valid
		Map<String, Object> request = Guest.JOHN_FOCUS.request(london, oilChange, null);
		request.remove("dealershipId");
		request.put("serviceTypeId", null);
		request.remove("startTime");
		String body = Guest.toJson(request);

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
			broken JSON | '{"dealershipId": 1, "customer": {"name": '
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
		String body = body(london, oilChange, startTime);

		// When
		ResultActions result = post(body);

		// Then
		result.andExpectAll(invalidField("startTime", TIMESTAMP_FORMAT));
	}

	@ParameterizedTest(name = "dealershipId {0}")
	@ValueSource(strings = { "\"abc\"", "1.9" })
	void shouldReturn400WhenIdIsNotAWholeNumber(String dealershipId) throws Exception {
		// Given — the rest of the request is valid
		String body = Guest.JOHN_FOCUS.json(london, oilChange, "2099-01-05T09:00:00Z")
			.replace("\"dealershipId\":" + london, "\"dealershipId\":" + dealershipId);

		// When
		ResultActions result = post(body);

		// Then
		result.andExpectAll(invalidField("dealershipId", WHOLE_NUMBER));
	}

	@Test
	void shouldNameTheFieldWhenAnIdIsTooLarge() throws Exception {
		// Given — a whole number, but more than a 64-bit id can hold
		String body = Guest.JOHN_FOCUS.json(london, oilChange, "2099-01-05T09:00:00Z")
			.replace("\"dealershipId\":" + london, "\"dealershipId\":99999999999999999999");

		// When
		ResultActions result = post(body);

		// Then
		result.andExpectAll(invalidField("dealershipId", "is out of range"));
	}

	@ParameterizedTest(name = "startTime {0}")
	@ValueSource(strings = { "2099-01-05T09:00:30Z", "2099-01-05T09:00:00.123Z" })
	void shouldReturn400WhenStartTimeIsNotOnAWholeMinute(String startTime) throws Exception {
		// Given — otherwise bookable: London is open and Alice is free
		String body = body(london, oilChange, "\"" + startTime + "\"");

		// When
		ResultActions result = post(body);

		// Then
		result.andExpectAll(invalidField("startTime", "must be on a whole minute"));
	}

	// ── framework errors ───────────────────────────────────────────────────
	// GET /appointments/{reference} takes any text, so a non-numeric path gives 404, not 400: see GuestBookingApiIT.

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

		// Then — the segment after /appointments is a reference path, so it is masked and never echoed
		result.andExpectAll(problem(HttpStatus.METHOD_NOT_ALLOWED, "METHOD_NOT_ALLOWED",
				"Method DELETE is not supported for /api/v1/appointments/{reference}"))
			.andExpect(content().string(not(containsString("/appointments/1"))));
	}

	@Test
	void shouldKeepTheFullPathInTheDetailWhenNoSegmentFollowsAppointments() throws Exception {
		// When — nothing to mask
		ResultActions result = perform(put(APPOINTMENTS));

		// Then
		result.andExpectAll(problem(HttpStatus.METHOD_NOT_ALLOWED, "METHOD_NOT_ALLOWED",
				"Method PUT is not supported for /api/v1/appointments"));
	}

	@Test
	void shouldReturn415WhenContentTypeIsNotJson() throws Exception {
		// Given — a valid body, sent as text/plain
		String body = body(london, oilChange, "\"2099-01-05T09:00:00Z\"");

		// When
		ResultActions result = perform(MockMvcRequestBuilders.post(APPOINTMENTS)
			.contentType(MediaType.TEXT_PLAIN)
			.content(body));

		// Then
		result.andExpectAll(problem(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE",
				"Content type text/plain is not supported; use application/json"));
	}

	@Test
	void shouldReturn406AndBookNothingWhenTheClientDoesNotAcceptJson() throws Exception {
		// Given — a valid booking, but the client only accepts XML
		String body = body(london, oilChange, "\"2099-01-05T09:00:00Z\"");

		// When
		ResultActions result = perform(MockMvcRequestBuilders.post(APPOINTMENTS)
			.contentType(MediaType.APPLICATION_JSON)
			.accept(MediaType.APPLICATION_XML)
			.content(body));

		// Then — problem() also checks that no appointment row was written
		result.andExpectAll(problem(HttpStatus.NOT_ACCEPTABLE, "NOT_ACCEPTABLE",
				"The Accept header does not allow application/json, the only format this endpoint returns"));
	}

	// ── helpers ────────────────────────────────────────────────────────────

	/**
	 * John and his Focus, otherwise valid. {@code startTime} is raw JSON (quoted string, number, ...) or {@code null}
	 * to omit the field.
	 */
	private static String body(long dealership, long serviceType, String startTime) {
		Map<String, Object> request = Guest.JOHN_FOCUS.request(dealership, serviceType, null);
		request.remove("startTime");
		String json = Guest.toJson(request);
		return startTime == null ? json : json.substring(0, json.length() - 1) + ", \"startTime\": " + startTime + "}";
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

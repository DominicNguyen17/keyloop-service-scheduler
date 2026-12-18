package com.keyloop.scheduler.booking;

import java.util.List;
import java.util.Map;

import com.jayway.jsonpath.JsonPath;
import com.keyloop.scheduler.TestcontainersConfiguration;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Phase 7 acceptance tests for observability (design §8): the {@code scheduler.booking} timer and the
 * {@code scheduler.appointments.cancelled} counter at {@code /actuator/prometheus}, a {@code traceId} in every
 * ProblemDetail, and one structured (ECS JSON) INFO line per booking with ids only, never personal data.
 * <p>
 * {@link AutoConfigureMetrics} turns metrics export back on (Spring Boot tests disable it), so the Prometheus
 * endpoint exists. The registry is shared by every test in this context, so metric tests assert deltas. Logs are
 * read from the captured console, from a mark taken just before the requests, and parsed as JSON; Boot's ECS format
 * puts key-values and the MDC {@code traceId} at the top level and the level under {@code log.level}.
 * <p>
 * Own class: the extra auto-configuration gives it its own Spring context.
 */
@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureMetrics
@Import(TestcontainersConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class ObservabilityApiIT {

	private static final String APPOINTMENTS = "/api/v1/appointments";
	private static final String DAY = "2099-01-05";
	private static final String NINE = DAY + "T09:00:00Z";
	private static final String TRACE_HEX = "^[0-9a-f]{32}$";
	private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
	private static final String TRACEPARENT = "00-" + TRACE_ID + "-00f067aa0ba902b7-01";
	private static final JsonMapper JSON = JsonMapper.builder().build();

	/** A first-time guest with values that cannot appear in a log by accident. */
	private static final Guest ZEBULON = new Guest("Zebulon Quixtarr", "07400 987123", "zq.unusual@example.org",
			"zq 98 xyz", "Quixmobile", "Zephyr", "1M8GDM9AXKP042788");

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	ApplicationContext context;

	long london;
	long oilChange;
	long brakeService;

	@BeforeEach
	void setUp() {
		Guest.deleteBookingsAndGuests(jdbc);
		london = id("SELECT id FROM dealership WHERE name = ?", "Keyloop London");
		oilChange = id("SELECT id FROM service_type WHERE code = ?", "OIL_CHANGE");
		brakeService = id("SELECT id FROM service_type WHERE code = ?", "BRAKE_SERVICE");
	}

	@AfterEach
	void tearDown() {
		Guest.deleteBookingsAndGuests(jdbc);
	}

	// ── metrics: scheduler.booking ─────────────────────────────────────────

	@Test
	void shouldCountAConfirmedBookingAsConfirmed() throws Exception {
		// Given
		String before = scrape();

		// When
		book(Guest.JOHN_FOCUS, oilChange, NINE).andExpect(status().isCreated());

		// Then
		assertThat(bookings(scrape(), "confirmed") - bookings(before, "confirmed")).isEqualTo(1);
	}

	@Test
	void shouldCountNoCapacityAndVehicleConflictsSeparately() throws Exception {
		// Given — Bob is London's only brake technician; John's Focus has an oil change 09:00-09:30
		book(Guest.JOHN_FOCUS, brakeService, NINE).andExpect(status().isCreated());
		String before = scrape();

		// When — 409 NO_CAPACITY, then 409 VEHICLE_ALREADY_BOOKED
		book(Guest.MARIA_FIAT, brakeService, NINE).andExpect(status().isConflict());
		book(Guest.JOHN_FOCUS, oilChange, DAY + "T09:15:00Z").andExpect(status().isConflict());

		// Then
		String after = scrape();
		assertThat(bookings(after, "no_capacity") - bookings(before, "no_capacity")).isEqualTo(1);
		assertThat(bookings(after, "conflict") - bookings(before, "conflict")).isEqualTo(1);
		assertThat(bookings(after, "confirmed") - bookings(before, "confirmed")).isZero();
	}

	@Test
	void shouldCountEveryServiceRejectionAsRejected() throws Exception {
		// Given
		String before = scrape();

		// When — 422 START_IN_PAST, 404 unknown dealership, 400 invalid phone (raised by the service)
		book(Guest.JOHN_FOCUS, oilChange, "2020-01-06T09:00:00Z").andExpect(status().is(422));
		perform(post(APPOINTMENTS).contentType(MediaType.APPLICATION_JSON)
			.content(Guest.JOHN_FOCUS.json(999_999, oilChange, NINE))).andExpect(status().isNotFound());
		book(Guest.JOHN_FOCUS.withPhone("12345"), oilChange, NINE).andExpect(status().isBadRequest());

		// Then
		assertThat(bookings(scrape(), "rejected") - bookings(before, "rejected")).isEqualTo(3);
	}

	@Test
	void shouldNotCountARequestThatFailsBeanValidation() throws Exception {
		// Given — startTime missing: the controller rejects it before the service
		String before = scrape();

		// When
		perform(post(APPOINTMENTS).contentType(MediaType.APPLICATION_JSON)
			.content(Guest.JOHN_FOCUS.json(london, oilChange, null))).andExpect(status().isBadRequest());

		// Then — no outcome moved (and the timer exists, so this is not vacuous)
		String after = scrape();
		assertThat(after).contains("scheduler_booking_seconds_count{");
		assertThat(allBookings(after)).isEqualTo(allBookings(before));
	}

	// ── metrics: scheduler.appointments.cancelled ──────────────────────────

	@Test
	void shouldCountOnlySuccessfulCancels() throws Exception {
		// Given
		String reference = referenceOf(book(Guest.JOHN_FOCUS, oilChange, NINE).andExpect(status().isCreated()));
		String before = scrape();

		// When — a 200, then a 409 INVALID_STATE
		perform(post(APPOINTMENTS + "/" + reference + "/cancel")).andExpect(status().isOk());
		String afterFirst = scrape();
		perform(post(APPOINTMENTS + "/" + reference + "/cancel")).andExpect(status().isConflict());

		// Then
		assertThat(sum(afterFirst, "scheduler_appointments_cancelled_total") - sum(before,
				"scheduler_appointments_cancelled_total")).isEqualTo(1);
		assertThat(sum(scrape(), "scheduler_appointments_cancelled_total"))
			.isEqualTo(sum(afterFirst, "scheduler_appointments_cancelled_total"));
	}

	// ── metrics: auto-configured, templated, no references ─────────────────

	@Test
	void shouldExposeHttpAndPoolMetricsWithTemplatedUrisAndNoReference() throws Exception {
		// Given — a booking, its lookup and its cancel
		String reference = referenceOf(book(Guest.JOHN_FOCUS, oilChange, NINE).andExpect(status().isCreated()));
		perform(get(APPOINTMENTS + "/" + reference)).andExpect(status().isOk());
		perform(post(APPOINTMENTS + "/" + reference + "/cancel")).andExpect(status().isOk());

		// When
		String scrape = scrape();

		// Then
		assertThat(scrape).contains("http_server_requests_seconds_count{", "hikaricp_connections");
		assertThat(scrape.lines().filter(line -> line.startsWith("http_server_requests_seconds_count{")))
			.anySatisfy(line -> assertThat(line).contains("uri=\"/api/v1/appointments/{reference}\""));
		assertThat(scrape).doesNotContain(reference);
	}

	// ── traceId in every ProblemDetail ─────────────────────────────────────

	@Test
	void shouldPutATraceIdInEveryProblemDetail() throws Exception {
		// Given — John's Focus is booked with Bob (the only brake technician) at 09:00, so Maria's brake gets a 409
		book(Guest.JOHN_FOCUS, brakeService, NINE).andExpect(status().isCreated());
		Map<String, RequestBuilder> failures = Map.of(
				"400 validation", post(APPOINTMENTS).contentType(MediaType.APPLICATION_JSON)
					.content(Guest.MARIA_FIAT.json(london, oilChange, null)),
				"400 malformed JSON", post(APPOINTMENTS).contentType(MediaType.APPLICATION_JSON).content("{not json"),
				"404 unknown dealership", get("/api/v1/dealerships/999999/availability")
					.param("serviceTypeId", String.valueOf(oilChange)).param("date", DAY),
				"404 unknown reference", get(APPOINTMENTS + "/Zz9_-Zz9_-Zz9_-Zz9_-Zz"),
				"404 no endpoint", get("/api/v1/nope"),
				"405", put(APPOINTMENTS),
				"409", post(APPOINTMENTS).contentType(MediaType.APPLICATION_JSON)
					.content(Guest.MARIA_FIAT.json(london, brakeService, NINE)),
				"422 start in past", post(APPOINTMENTS).contentType(MediaType.APPLICATION_JSON)
					.content(Guest.MARIA_FIAT.json(london, oilChange, "2020-01-06T09:00:00Z")));

		for (Map.Entry<String, RequestBuilder> failure : failures.entrySet()) {
			// When
			MvcResult result = perform(failure.getValue()).andReturn();

			// Then
			String body = result.getResponse().getContentAsString();
			assertThat(result.getResponse().getStatus()).as(failure.getKey() + ": " + body).isBetween(400, 499);
			assertThat(JsonPath.<Object>read(body, "$")).as(failure.getKey()).isInstanceOf(Map.class);
			assertThat(((Map<?, ?>) JsonPath.read(body, "$")).get("traceId")).as(failure.getKey() + ": " + body)
				.isInstanceOf(String.class)
				.asString()
				.matches(TRACE_HEX);
		}
	}

	@Test
	void shouldReturnTheIncomingTraceIdWhenATraceparentHeaderIsSent() throws Exception {
		// When
		MvcResult result = perform(get(APPOINTMENTS + "/Zz9_-Zz9_-Zz9_-Zz9_-Zz").header("traceparent", TRACEPARENT))
			.andExpect(status().isNotFound())
			.andReturn();

		// Then
		Map<String, Object> problem = JsonPath.read(result.getResponse().getContentAsString(), "$");
		assertThat(problem).containsEntry("traceId", TRACE_ID);
	}

	// ── structured logs ────────────────────────────────────────────────────

	@Test
	void shouldLogOnlyJsonAndOneConfirmedLineWithIdsWhenBookingSucceeds(CapturedOutput output) throws Exception {
		// Given
		int mark = output.getOut().length();

		// When
		String reference = referenceOf(book(Guest.JOHN_FOCUS, oilChange, NINE).andExpect(status().isCreated()));

		// Then — every line is JSON, and exactly one INFO line carries the outcome
		List<JsonNode> lines = jsonLines(output, mark);
		List<JsonNode> outcomes = lines.stream().filter(line -> line.has("outcome")).toList();
		assertThat(outcomes).as("booking log lines in %s", lines).hasSize(1);
		JsonNode line = outcomes.get(0);
		Map<String, Object> row = jdbc.queryForMap("SELECT id, technician_id, service_bay_id FROM appointment WHERE "
				+ Guest.BY_REFERENCE, reference);
		assertThat(line.path("log").path("level").asString()).isEqualTo("INFO");
		assertThat(line.path("outcome").asString()).isEqualTo("confirmed");
		assertThat(line.path("dealershipId").asLong()).isEqualTo(london);
		assertThat(line.path("serviceTypeId").asLong()).isEqualTo(oilChange);
		assertThat(line.path("appointmentId").asLong()).isEqualTo(((Number) row.get("id")).longValue());
		assertThat(line.path("technicianId").asLong()).isEqualTo(((Number) row.get("technician_id")).longValue());
		assertThat(line.path("bayId").asLong()).isEqualTo(((Number) row.get("service_bay_id")).longValue());
		assertThat(line.path("durationMs").isNumber()).as("durationMs is a number in %s", line).isTrue();
		assertThat(line.path("durationMs").asLong()).isNotNegative();
	}

	@Test
	void shouldLogOneRefusedLineWithTheErrorCodeWhenBookingIsRefused(CapturedOutput output) throws Exception {
		// Given — Bob is busy with John's brake service at 09:00
		book(Guest.JOHN_FOCUS, brakeService, NINE).andExpect(status().isCreated());
		int mark = output.getOut().length();

		// When
		book(Guest.MARIA_FIAT, brakeService, NINE).andExpect(status().isConflict());

		// Then
		List<JsonNode> outcomes = jsonLines(output, mark).stream().filter(line -> line.has("outcome")).toList();
		assertThat(outcomes).hasSize(1);
		JsonNode line = outcomes.get(0);
		assertThat(line.path("log").path("level").asString()).isEqualTo("INFO");
		assertThat(line.path("outcome").asString()).isEqualTo("no_capacity");
		assertThat(line.path("code").asString()).isEqualTo("NO_CAPACITY");
		assertThat(line.path("dealershipId").asLong()).isEqualTo(london);
		assertThat(line.path("serviceTypeId").asLong()).isEqualTo(brakeService);
		assertThat(line.path("durationMs").isNumber()).isTrue();
		assertThat(line.has("appointmentId")).isFalse();
	}

	@Test
	void shouldCarryTheIncomingTraceIdOnTheBookingLogLine(CapturedOutput output) throws Exception {
		// Given
		int mark = output.getOut().length();

		// When
		perform(post(APPOINTMENTS).contentType(MediaType.APPLICATION_JSON)
			.header("traceparent", TRACEPARENT)
			.content(Guest.JOHN_FOCUS.json(london, oilChange, NINE))).andExpect(status().isCreated());

		// Then
		List<JsonNode> outcomes = jsonLines(output, mark).stream().filter(line -> line.has("outcome")).toList();
		assertThat(outcomes).hasSize(1);
		assertThat(outcomes.get(0).path("traceId").asString()).isEqualTo(TRACE_ID);
	}

	@Test
	void shouldLogNoPersonalDataForABookingALookupAndACancel(CapturedOutput output) throws Exception {
		// Given
		int mark = output.getOut().length();

		// When
		String reference = referenceOf(book(ZEBULON, oilChange, NINE).andExpect(status().isCreated()));
		perform(get(APPOINTMENTS + "/" + reference)).andExpect(status().isOk());
		perform(post(APPOINTMENTS + "/" + reference + "/cancel")).andExpect(status().isOk());

		// Then — something was logged (so the check means something), and none of it is personal
		String logged = output.getOut().substring(mark);
		assertThat(jsonLines(output, mark)).as("lines logged").isNotEmpty();
		assertThat(logged).doesNotContain("Zebulon", "Quixtarr", "zq.unusual", "07400 987123", "7400987123",
				"+447400987123", "zq 98 xyz", "ZQ98XYZ", "1M8GDM9AXKP042788", reference);
	}

	// ── round 2 ────────────────────────────────────────────────────────────

	@Test
	void shouldPublishSloBucketsForTheBookingTimer() throws Exception {
		// When
		String scrape = scrape();

		// Then — SLO buckets at 100 ms, 250 ms, 500 ms, 1 s and 2 s
		assertThat(scrape.lines().filter(line -> line.startsWith("scheduler_booking_seconds_bucket{")))
			.anySatisfy(line -> assertThat(line).contains("le=\"0.5\""));
	}

	@Test
	void shouldPreRegisterEveryOutcomeAndTheCancelCounter() throws Exception {
		// When
		String scrape = scrape();

		// Then — every series exists before its first event, so rates and ratios never start from "no data"
		for (String outcome : List.of("confirmed", "no_capacity", "conflict", "rejected", "error")) {
			assertThat(scrape.lines().filter(line -> line.startsWith("scheduler_booking_seconds_count{")))
				.as("outcome %s", outcome)
				.anySatisfy(line -> assertThat(line).contains("outcome=\"" + outcome + "\""));
		}
		assertThat(scrape).containsPattern("(?m)^scheduler_appointments_cancelled_total[{ ]");
	}

	@Test
	void shouldCountAnUnknownServiceTypeAsRejected() throws Exception {
		// Given
		String before = scrape();

		// When
		book(Guest.JOHN_FOCUS, 999_999, NINE).andExpect(status().isNotFound());

		// Then
		assertThat(bookings(scrape(), "rejected") - bookings(before, "rejected")).isEqualTo(1);
	}

	@Test
	void shouldNeverPutAReferenceInTheScrapeForUnmatchedPaths() throws Exception {
		// Given
		String reference = referenceOf(book(Guest.JOHN_FOCUS, oilChange, NINE).andExpect(status().isCreated()));

		// When — a 404 below the reference, a 404 with a trailing slash, and a 405
		perform(get(APPOINTMENTS + "/" + reference + "/nope")).andExpect(status().isNotFound());
		perform(post(APPOINTMENTS + "/" + reference + "/cancel/")).andExpect(status().isNotFound());
		perform(put(APPOINTMENTS + "/" + reference)).andExpect(status().isMethodNotAllowed());

		// Then
		assertThat(scrape()).doesNotContain(reference);
	}

	@Test
	void shouldPutATraceIdOnFrameworkErrors() throws Exception {
		Map<String, RequestBuilder> failures = Map.of(
				"415", post(APPOINTMENTS).contentType(MediaType.TEXT_PLAIN)
					.content(Guest.JOHN_FOCUS.json(london, oilChange, NINE)),
				"400 type mismatch", get("/api/v1/dealerships/abc/availability")
					.param("serviceTypeId", String.valueOf(oilChange)).param("date", DAY),
				"400 missing query parameters", get(APPOINTMENTS));

		for (Map.Entry<String, RequestBuilder> failure : failures.entrySet()) {
			// When
			MvcResult result = perform(failure.getValue()).andReturn();

			// Then
			String body = result.getResponse().getContentAsString();
			assertThat(result.getResponse().getStatus()).as(failure.getKey() + ": " + body).isBetween(400, 499);
			Map<String, Object> problem = JsonPath.read(body, "$");
			assertThat(problem.get("traceId")).as(failure.getKey() + ": " + body).asString().matches(TRACE_HEX);
		}
	}

	@Test
	void shouldPutASpanIdOnTheBookingLogLine(CapturedOutput output) throws Exception {
		// Given
		int mark = output.getOut().length();

		// When
		book(Guest.JOHN_FOCUS, oilChange, NINE).andExpect(status().isCreated());

		// Then
		List<JsonNode> outcomes = jsonLines(output, mark).stream().filter(line -> line.has("outcome")).toList();
		assertThat(outcomes).hasSize(1);
		assertThat(outcomes.get(0).path("spanId").asString()).matches("^[0-9a-f]{16}$");
	}

	@Test
	void shouldLogNoPersonalDataOnRefusalPaths(CapturedOutput output) throws Exception {
		// Given — a booking to cancel twice, and a reference nobody holds
		String reference = referenceOf(book(ZEBULON, oilChange, NINE).andExpect(status().isCreated()));
		perform(post(APPOINTMENTS + "/" + reference + "/cancel")).andExpect(status().isOk());
		String unknown = "QuixRefNobodyHolds0000";
		int mark = output.getOut().length();

		// When — 400 invalid phone, 422 another customer's plate, 422 VIN already registered,
		// 404 unknown reference on lookup and cancel, 409 second cancel
		book(ZEBULON.withPhone("0740 98712"), oilChange, DAY + "T10:00:00Z").andExpect(status().isBadRequest());
		book(ZEBULON.withVehicle("ld19 kxp", "Ford", "Focus").withVin(null), oilChange, DAY + "T10:00:00Z")
			.andExpect(status().is(422));
		book(ZEBULON.withVehicle("zq 77 abc", "Quixmobile", "Zephyr").withVin("WF0XXXGCDX1234567"), oilChange,
				DAY + "T11:00:00Z").andExpect(status().is(422));
		perform(get(APPOINTMENTS + "/" + unknown)).andExpect(status().isNotFound());
		perform(post(APPOINTMENTS + "/" + unknown + "/cancel")).andExpect(status().isNotFound());
		perform(post(APPOINTMENTS + "/" + reference + "/cancel")).andExpect(status().isConflict());

		// Then — the refusals were logged, with none of the guest's data
		String logged = output.getOut().substring(mark);
		assertThat(jsonLines(output, mark)).as("lines logged").isNotEmpty();
		assertThat(logged).doesNotContain("Zebulon", "Quixtarr", "zq.unusual", "987123", "98712", "zq 98 xyz",
				"ZQ98XYZ", "zq 77 abc", "ZQ77ABC", "ld19 kxp", "LD19KXP", "1M8GDM9AXKP042788", "WF0XXXGCDX1234567",
				unknown, reference);
	}

	@Test
	void shouldHaveNoSpanExporterBecauseExportIsOff() {
		// Then — nothing leaves the process unless an exporter is added deliberately
		assertThat(context.getBeanNamesForType(SpanExporter.class)).isEmpty();
	}

	// ── helpers ────────────────────────────────────────────────────────────

	private ResultActions book(Guest guest, long serviceType, String start) throws Exception {
		return perform(post(APPOINTMENTS).contentType(MediaType.APPLICATION_JSON)
			.content(guest.json(london, serviceType, start)));
	}

	private ResultActions perform(RequestBuilder request) throws Exception {
		return mvc.perform(request);
	}

	private static String referenceOf(ResultActions result) throws Exception {
		return JsonPath.read(result.andReturn().getResponse().getContentAsString(), "$.bookingReference");
	}

	private String scrape() throws Exception {
		return Prometheus.scrape(mvc);
	}

	private static double bookings(String scrape, String outcome) {
		return Prometheus.bookings(scrape, outcome);
	}

	private static double allBookings(String scrape) {
		return sum(scrape, "scheduler_booking_seconds_count");
	}

	private static double sum(String scrape, String metric) {
		return Prometheus.sum(scrape, metric);
	}

	/** Every non-blank console line since {@code mark}, each of which must parse as a JSON object. */
	private static List<JsonNode> jsonLines(CapturedOutput output, int mark) {
		List<String> lines = output.getOut().substring(mark).lines().filter(line -> !line.isBlank()).toList();
		assertThat(lines).allSatisfy(line -> assertThat(line).as("structured log line").startsWith("{"));
		return lines.stream().map(JSON::readTree).toList();
	}

	private long id(String sql, Object... args) {
		return jdbc.queryForObject(sql, Long.class, args);
	}

}

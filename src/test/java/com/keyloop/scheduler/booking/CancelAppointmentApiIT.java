package com.keyloop.scheduler.booking;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import com.jayway.jsonpath.JsonPath;
import com.keyloop.scheduler.TestcontainersConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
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
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Phase 6 acceptance tests: {@code POST /api/v1/appointments/{reference}/cancel}, no body. A confirmed future
 * appointment becomes CANCELLED, which frees its technician, bay and vehicle; the answer is the same booking
 * confirmation as {@code GET /appointments/{reference}}.
 * <p>
 * Order of checks: 404 (no appointment for the reference), then 409 {@code INVALID_STATE} (not CONFIRMED), then
 * 422 {@code APPOINTMENT_ALREADY_STARTED} (start at or before now). Every failure leaves every appointment,
 * customer and vehicle row exactly as it was, compared as whole rows (status and version included).
 * <p>
 * Not {@code @Transactional}, for the same reason as {@link AppointmentApiIT}. 2099-01-05 is a Monday in GMT.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class CancelAppointmentApiIT {

	private static final String APPOINTMENTS = "/api/v1/appointments";
	private static final String DAY = "2099-01-05";
	private static final String START = DAY + "T09:00:00Z";
	private static final String NO_MATCH = "No appointment matches this booking reference";
	private static final String ALREADY_CANCELLED = "This appointment is already CANCELLED";
	private static final String UNKNOWN_REFERENCE = "Zz9_-Zz9_-Zz9_-Zz9_-Zz";
	private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");
	private static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

	/** Real Tomcat for the odd-reference tests; everything else uses MockMvc. */
	@LocalServerPort
	int port;

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	// seed ids, looked up by natural key
	long london;
	long berlin;
	long oilChange;
	long brakeService;

	/** Every appointment, customer and vehicle row, as text, before the last request. */
	List<String> rowsBefore;

	@BeforeEach
	void setUp() {
		Guest.deleteBookingsAndGuests(jdbc);
		london = id("SELECT id FROM dealership WHERE name = ?", "Keyloop London");
		berlin = id("SELECT id FROM dealership WHERE name = ?", "Keyloop Berlin");
		oilChange = id("SELECT id FROM service_type WHERE code = ?", "OIL_CHANGE");
		brakeService = id("SELECT id FROM service_type WHERE code = ?", "BRAKE_SERVICE");
	}

	@AfterEach
	void tearDown() {
		Guest.deleteBookingsAndGuests(jdbc);
	}

	// ── happy path ─────────────────────────────────────────────────────────

	@Test
	void shouldReturnConfirmationWithStatusCancelledWhenAppointmentIsConfirmedAndInTheFuture() throws Exception {
		// Given — John's Focus, oil change at 09:00
		String reference = bookCreated(london, Guest.JOHN_FOCUS, oilChange, START);
		Map<String, Object> rowBefore = appointmentRow(reference);
		List<String> customersAndVehiclesBefore = customersAndVehicles();

		// When
		ResultActions result = cancel(reference);

		// Then — the GET shape, the client's own reference, status CANCELLED
		result.andExpect(status().isOk())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
			.andExpect(content().json("""
					{"bookingReference": "%s",
					 "status": "CANCELLED",
					 "dealership":  {"id": %d, "name": "Keyloop London", "timeZone": "Europe/London"},
					 "vehicle":     {"registration": "LD19KXP", "make": "Ford", "model": "Focus"},
					 "serviceType": {"id": %d, "code": "OIL_CHANGE", "name": "Oil change", "durationMinutes": 30},
					 "startTime": "2099-01-05T09:00:00Z",
					 "endTime":   "2099-01-05T09:30:00Z"}
					""".formatted(reference, london, oilChange), JsonCompareMode.STRICT));

		// Then — only the status changed: same appointment, assignment and times; no row added or removed
		Map<String, Object> rowAfter = appointmentRow(reference);
		assertThat(rowAfter).containsEntry("status", "CANCELLED");
		rowBefore.remove("status");
		assertThat(rowAfter).containsAllEntriesOf(rowBefore);
		assertThat(count("SELECT count(*) FROM appointment")).isEqualTo(1);
		assertThat(customersAndVehicles()).as("customer and vehicle rows").isEqualTo(customersAndVehiclesBefore);
	}

	@Test
	void shouldShowCancelledStatusInLookupAndDayViewAfterCancel() throws Exception {
		// Given
		String reference = bookCreated(london, Guest.JOHN_FOCUS, oilChange, START);

		// When
		cancel(reference).andExpect(status().isOk());

		// Then — the confirmation lookup still finds it, as CANCELLED
		perform(get(APPOINTMENTS + "/" + reference)).andExpect(status().isOk())
			.andExpect(jsonPath("$.bookingReference").value(reference))
			.andExpect(jsonPath("$.status").value("CANCELLED"));

		// Then — the day view lists it as CANCELLED
		perform(get(APPOINTMENTS).param("dealershipId", String.valueOf(london)).param("date", DAY))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(1))
			.andExpect(jsonPath("$[0].status").value("CANCELLED"))
			.andExpect(jsonPath("$[0].startTime").value(START));
	}

	// ── the freed slot can be booked again ─────────────────────────────────

	@Test
	void shouldBookFreedCapacityAgainWhenTheOnlyQualifiedTechnicianWasCancelled() throws Exception {
		// Given — Bob is London's only brake technician, so John's 09:00 brake service fills the slot
		String johns = bookCreated(london, Guest.JOHN_FOCUS, brakeService, START);
		post(Guest.MARIA_FIAT.json(london, brakeService, START)).andExpectAll(problem(HttpStatus.CONFLICT,
				"NO_CAPACITY", "No qualified technician and service bay are both free from 09:00 to 10:30 "
						+ "(Europe/London) on 2099-01-05 at dealership " + london));

		// When
		cancel(johns).andExpect(status().isOk());

		// Then — the same request is now confirmed
		ResultActions retry = post(Guest.MARIA_FIAT.json(london, brakeService, START));
		retry.andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("CONFIRMED"));
		assertThat(appointmentRow(referenceOf(retry))).containsEntry("status", "CONFIRMED");
		assertThat(appointmentRow(johns)).containsEntry("status", "CANCELLED");
	}

	@Test
	void shouldBookSameVehicleAgainWhenItsOverlappingAppointmentWasCancelled() throws Exception {
		// Given — the Focus is booked 09:00-09:30, so a brake service from 09:15 overlaps it
		String oil = bookCreated(london, Guest.JOHN_FOCUS, oilChange, START);
		String overlapping = DAY + "T09:15:00Z";
		post(Guest.JOHN_FOCUS.json(london, brakeService, overlapping)).andExpectAll(problem(HttpStatus.CONFLICT,
				"VEHICLE_ALREADY_BOOKED",
				"Vehicle LD19KXP already has a confirmed appointment overlapping the requested time"));

		// When
		cancel(oil).andExpect(status().isOk());

		// Then
		ResultActions retry = post(Guest.JOHN_FOCUS.json(london, brakeService, overlapping));
		retry.andExpect(status().isCreated());
		assertThat(appointmentRow(referenceOf(retry))).containsEntry("status", "CONFIRMED");
		assertThat(appointmentRow(oil)).containsEntry("status", "CANCELLED");
	}

	// ── 409 INVALID_STATE ──────────────────────────────────────────────────

	@Test
	void shouldReturn409InvalidStateAndChangeNothingWhenCancellingTwice() throws Exception {
		// Given
		String reference = bookCreated(london, Guest.JOHN_FOCUS, oilChange, START);
		cancel(reference).andExpect(status().isOk());

		// When
		ResultActions second = cancel(reference);

		// Then
		second.andExpectAll(problem(HttpStatus.CONFLICT, "INVALID_STATE", ALREADY_CANCELLED));
		assertThat(appointmentRow(reference)).containsEntry("status", "CANCELLED");
	}

	@Test
	void shouldReturn409InvalidStateRatherThan422WhenCancelledAppointmentIsInThePast() throws Exception {
		// Given — 409 is checked before 422
		BookingReference reference = BookingReference.generate();
		insertSeedAppointment(london, "John Carter", "LD19KXP", "Alice Smith", Instant.parse("2020-01-06T09:00:00Z"),
				"CANCELLED", reference);

		// When
		ResultActions result = cancel(reference.token());

		// Then
		result.andExpectAll(problem(HttpStatus.CONFLICT, "INVALID_STATE", ALREADY_CANCELLED));
	}

	// ── 422 APPOINTMENT_ALREADY_STARTED ────────────────────────────────────

	@ParameterizedTest(name = "{0}: starts {2}")
	@CsvSource(delimiter = '|', textBlock = """
			London, in summer time | Keyloop London | 2020-07-06T08:00:00Z | John Carter  | LD19KXP | Alice Smith
			Berlin, in summer time | Keyloop Berlin | 2020-07-06T08:00:00Z | Lena Fischer | BLF1234 | Dieter Müller
			London, in winter time | Keyloop London | 2020-01-06T23:30:00Z | John Carter  | LD19KXP | Alice Smith
			Berlin, next local day | Keyloop Berlin | 2020-01-06T23:30:00Z | Lena Fischer | BLF1234 | Dieter Müller
			""")
	void shouldReturn422AndKeepItConfirmedWhenAppointmentStartedInThePast(String scenario, String dealershipName,
			String start, String customer, String plate, String technician) throws Exception {
		// Given — inserted with plain JDBC, since booking refuses a past start
		long dealership = id("SELECT id FROM dealership WHERE name = ?", dealershipName);
		BookingReference reference = BookingReference.generate();
		insertSeedAppointment(dealership, customer, plate, technician, Instant.parse(start), "CONFIRMED", reference);

		// When
		ResultActions result = cancel(reference.token());

		// Then — the start in the dealership's own zone and local date
		result.andExpectAll(problem(HttpStatus.UNPROCESSABLE_CONTENT, "APPOINTMENT_ALREADY_STARTED",
				startedDetail(Instant.parse(start), dealershipName)));
		assertThat(appointmentRow(reference.token())).containsEntry("status", "CONFIRMED");
	}

	@Test
	void shouldReturn422WhenAppointmentIsInProgress() throws Exception {
		// Given — started ten minutes ago, ends in twenty
		Instant start = Instant.now().truncatedTo(ChronoUnit.MINUTES).minus(10, ChronoUnit.MINUTES);
		BookingReference reference = BookingReference.generate();
		insertSeedAppointment(london, "John Carter", "LD19KXP", "Alice Smith", start, "CONFIRMED", reference);

		// When
		ResultActions result = cancel(reference.token());

		// Then
		result.andExpectAll(problem(HttpStatus.UNPROCESSABLE_CONTENT, "APPOINTMENT_ALREADY_STARTED",
				startedDetail(start, "Keyloop London")));
		assertThat(appointmentRow(reference.token())).containsEntry("status", "CONFIRMED");
	}

	// ── 404 NOT_FOUND ──────────────────────────────────────────────────────

	@Test
	void shouldReturn404WithoutEchoingTheReferenceWhenReferenceIsUnknown() throws Exception {
		// Given — a real appointment that must stay untouched
		bookCreated(london, Guest.JOHN_FOCUS, oilChange, START);

		// When
		ResultActions result = cancel(UNKNOWN_REFERENCE);

		// Then
		result.andExpectAll(problem(HttpStatus.NOT_FOUND, "NOT_FOUND", NO_MATCH))
			.andExpect(content().string(not(containsString(UNKNOWN_REFERENCE))));
	}

	@Test
	void shouldReturn404WhenANumericIdIsSentInPlaceOfTheReference() throws Exception {
		// Given — appointment ids are never a public identifier
		String reference = bookCreated(london, Guest.JOHN_FOCUS, oilChange, START);
		long appointmentId = id("SELECT id FROM appointment WHERE " + Guest.BY_REFERENCE, reference);

		// When
		ResultActions result = cancel(String.valueOf(appointmentId));

		// Then
		result.andExpectAll(problem(HttpStatus.NOT_FOUND, "NOT_FOUND", NO_MATCH));
		assertThat(appointmentRow(reference)).containsEntry("status", "CONFIRMED");
	}

	@Test
	void shouldReturn404WhenIdOneIsSentInPlaceOfTheReference() throws Exception {
		// Given
		bookCreated(london, Guest.JOHN_FOCUS, oilChange, START);

		// When
		ResultActions result = cancel("1");

		// Then
		result.andExpectAll(problem(HttpStatus.NOT_FOUND, "NOT_FOUND", NO_MATCH));
	}

	@Test
	void shouldReturn404WithoutEchoingWhenReferenceIsANearMissOfARealOne() throws Exception {
		// Given — one character changed
		String real = bookCreated(london, Guest.JOHN_FOCUS, oilChange, START);
		String nearMiss = real.substring(0, 21) + (real.endsWith("A") ? "B" : "A");

		// When
		ResultActions result = cancel(nearMiss);

		// Then — the real appointment stays CONFIRMED
		result.andExpectAll(problem(HttpStatus.NOT_FOUND, "NOT_FOUND", NO_MATCH))
			.andExpect(content().string(not(containsString(nearMiss))))
			.andExpect(content().string(not(containsString(real))));
		assertThat(appointmentRow(real)).containsEntry("status", "CONFIRMED");
	}

	// ── 405 ────────────────────────────────────────────────────────────────

	@Test
	void shouldReturn405WhenCancelIsCalledWithGet() throws Exception {
		// Given
		String reference = bookCreated(london, Guest.JOHN_FOCUS, oilChange, START);

		// When
		ResultActions result = perform(get(APPOINTMENTS + "/" + reference + "/cancel"));

		// Then — the detail masks the reference segment, and the body never echoes it
		result.andExpect(status().isMethodNotAllowed())
			.andExpect(jsonPath("$.code").isNotEmpty())
			.andExpect(jsonPath("$.detail")
				.value("Method GET is not supported for /api/v1/appointments/{reference}/cancel"))
			.andExpect(content().string(not(containsString(reference))));
		assertThat(rows()).as("rows after a 405").isEqualTo(rowsBefore);
	}

	// ── 406: refused before anything is written ────────────────────────────

	@Test
	void shouldNotCancelWhenTheClientDoesNotAcceptJson() throws Exception {
		// Given
		String reference = bookCreated(london, Guest.JOHN_FOCUS, oilChange, START);

		// When
		ResultActions result = perform(
				MockMvcRequestBuilders.post(APPOINTMENTS + "/" + reference + "/cancel").accept(MediaType.APPLICATION_XML));

		// Then — the caller saw an error, so the appointment must still be CONFIRMED
		result.andExpectAll(problem(HttpStatus.NOT_ACCEPTABLE, "NOT_ACCEPTABLE",
				"The Accept header does not allow application/json, the only format this endpoint returns"));
		assertThat(appointmentRow(reference)).containsEntry("status", "CONFIRMED");
	}

	// ── no echo in "no endpoint" details ───────────────────────────────────

	@Test
	void shouldReturn404WithoutEchoingTheReferenceWhenCancelPathHasATrailingSlash() throws Exception {
		// Given
		String reference = bookCreated(london, Guest.JOHN_FOCUS, oilChange, START);

		// When — no handler matches the trailing slash
		ResultActions result = perform(MockMvcRequestBuilders.post(APPOINTMENTS + "/" + reference + "/cancel/"));

		// Then
		result.andExpectAll(problem(HttpStatus.NOT_FOUND, "NOT_FOUND",
				"No endpoint POST /api/v1/appointments/{reference}/cancel/"))
			.andExpect(content().string(not(containsString(reference))));
		assertThat(appointmentRow(reference)).containsEntry("status", "CONFIRMED");
	}

	// ── odd references over real HTTP, so Tomcat decodes the path (pins) ───

	static Stream<Arguments> oddReferences() {
		String longReference = "a".repeat(2000);
		return Stream.of(
				Arguments.of("2000 characters", longReference, longReference),
				Arguments.of("non-ASCII", "%C3%A9", "é"),
				Arguments.of("space", "a%20b", "a b"),
				Arguments.of("encoded percent sign", "%25", "%"),
				Arguments.of("the text %25", "%2525", "%25"),
				Arguments.of("dot segment", ".", null));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("oddReferences")
	void shouldAnswer404WithoutEchoWhenReferenceIsOdd(String scenario, String rawSegment, String reference)
			throws Exception {
		// Given — a real appointment that must stay untouched
		String real = bookCreated(london, Guest.JOHN_FOCUS, oilChange, START);
		List<String> before = rows();

		// When
		HttpResponse<String> response = HTTP.send(HttpRequest
			.newBuilder(URI.create("http://localhost:" + port + APPOINTMENTS + "/" + rawSegment + "/cancel"))
			.POST(HttpRequest.BodyPublishers.noBody())
			.build(), HttpResponse.BodyHandlers.ofString());

		// Then — never a 500, never the reference in the body, no row changed
		assertThat(response.statusCode()).as(response.body()).isEqualTo(404);
		assertThat(JsonPath.<String>read(response.body(), "$.detail")).isEqualTo(NO_MATCH);
		assertThat(response.body()).doesNotContain(rawSegment.length() > 1 ? rawSegment : "/./", real);
		if (reference != null) {
			assertThat(response.body()).doesNotContain(reference);
		}
		assertThat(rows()).as("rows after a %d", response.statusCode()).isEqualTo(before);
	}

	/** Tomcat refuses these itself, before Spring and tracing run, so there is no {@code traceId}. */
	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = { "ab%2Fcd", "ab%00cd" })
	void shouldAnswerAProblemDetailWithoutEchoWhenTomcatRejectsTheUrl(String rawSegment) throws Exception {
		// When
		HttpResponse<String> response = HTTP.send(
				HttpRequest.newBuilder(URI.create("http://localhost:" + port + APPOINTMENTS + "/" + rawSegment)).build(),
				HttpResponse.BodyHandlers.ofString());

		// Then
		assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
		assertThat(response.headers().firstValue("Content-Type").orElse("")).startsWith("application/problem+json");
		assertThat(JsonPath.<Map<String, Object>>read(response.body(), "$")).isEqualTo(Map.of(
				"title", "Bad Request", "status", 400, "code", "MALFORMED_REQUEST",
				"detail", "The server cannot process this request's URL or headers"));
	}

	// ── helpers: HTTP ──────────────────────────────────────────────────────

	private ResultActions cancel(String reference) throws Exception {
		return perform(MockMvcRequestBuilders.post(APPOINTMENTS + "/" + reference + "/cancel"));
	}

	private ResultActions post(String body) throws Exception {
		return perform(MockMvcRequestBuilders.post(APPOINTMENTS).contentType(MediaType.APPLICATION_JSON).content(body));
	}

	private String bookCreated(long dealership, Guest guest, long serviceType, String start) throws Exception {
		ResultActions result = post(guest.json(dealership, serviceType, start));
		result.andExpect(status().isCreated());
		return referenceOf(result);
	}

	/** Every request goes through here, so {@link #problem} can check that a failure changed no row. */
	private ResultActions perform(RequestBuilder request) throws Exception {
		rowsBefore = rows();
		return mvc.perform(request);
	}

	private static String referenceOf(ResultActions result) throws Exception {
		return JsonPath.read(result.andReturn().getResponse().getContentAsString(), "$.bookingReference");
	}

	/**
	 * RFC 9457 problem with the project's {@code code} and an exact detail, and every appointment, customer and
	 * vehicle row exactly as before the request.
	 */
	private ResultMatcher[] problem(HttpStatus status, String code, String detail) {
		return new ResultMatcher[] {
				status().is(status.value()),
				content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON),
				jsonPath("$.status").value(status.value()),
				jsonPath("$.title").isNotEmpty(),
				jsonPath("$.code").value(code),
				jsonPath("$.detail").value(detail),
				result -> assertThat(rows()).as("rows after a %d", status.value()).isEqualTo(rowsBefore) };
	}

	/** {@code This appointment started at HH:mm (zone) on yyyy-MM-dd ...}, local to the dealership. */
	private String startedDetail(Instant start, String dealershipName) {
		ZoneId zone = ZoneId.of(jdbc.queryForObject("SELECT time_zone FROM dealership WHERE name = ?", String.class,
				dealershipName));
		var local = start.atZone(zone);
		return "This appointment started at %s (%s) on %s and can no longer be cancelled"
			.formatted(local.format(HH_MM), zone, local.toLocalDate());
	}

	// ── helpers: database ──────────────────────────────────────────────────

	/** A 30-minute OIL_CHANGE in the dealership's Bay 1 for a seed customer and vehicle, with a known reference. */
	private void insertSeedAppointment(long dealership, String customerName, String plate, String technician,
			Instant start, String status, BookingReference reference) {
		jdbc.update("""
				INSERT INTO appointment (dealership_id, customer_id, vehicle_id, service_type_id, technician_id,
				                         service_bay_id, start_time, end_time, status, booking_reference_hash)
				VALUES (?, (SELECT id FROM customer WHERE name = ?), (SELECT id FROM vehicle WHERE registration = ?), ?,
				        (SELECT id FROM technician WHERE name = ?),
				        (SELECT id FROM service_bay WHERE dealership_id = ? AND name = 'Bay 1'), ?, ?, ?, ?)
				""", dealership, customerName, plate, oilChange, technician, dealership,
				java.sql.Timestamp.from(start), java.sql.Timestamp.from(start.plus(30, ChronoUnit.MINUTES)), status,
				reference.hash());
	}

	private Map<String, Object> appointmentRow(String reference) {
		return jdbc.queryForMap("""
				SELECT id, dealership_id, customer_id, vehicle_id, service_type_id, technician_id, service_bay_id,
				       start_time, end_time, status
				FROM appointment WHERE %s
				""".formatted(Guest.BY_REFERENCE), reference);
	}

	/** Every appointment, customer and vehicle row as text, whole rows including status, version and hash. */
	private List<String> rows() {
		return List.of(table("appointment"), table("customer"), table("vehicle"));
	}

	private List<String> customersAndVehicles() {
		return List.of(table("customer"), table("vehicle"));
	}

	private String table(String name) {
		return jdbc.queryForObject("SELECT coalesce(string_agg(t::text, E'\\n' ORDER BY t.id), '') FROM " + name + " t",
				String.class);
	}

	private long count(String sql, Object... args) {
		return jdbc.queryForObject(sql, Long.class, args);
	}

	private long id(String sql, Object... args) {
		return jdbc.queryForObject(sql, Long.class, args);
	}

}

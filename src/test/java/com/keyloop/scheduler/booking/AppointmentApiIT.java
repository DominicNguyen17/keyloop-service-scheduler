package com.keyloop.scheduler.booking;

import java.util.Map;

import com.jayway.jsonpath.JsonPath;
import com.keyloop.scheduler.TestcontainersConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.ResultMatcher;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.endsWith;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Scheduling acceptance tests for {@code POST /api/v1/appointments} (Phase 3, moved to the Phase 5 guest-booking
 * request): opening hours, the business rules, capacity, assignment and vehicle overlap. Customer and vehicle
 * matching, the confirmation and {@code GET /appointments/{reference}} live in {@link GuestBookingApiIT}.
 * <p>
 * Deliberately NOT {@code @Transactional}: open-in-view is off and responses are mapped INSIDE the
 * service transaction. A test transaction would keep the Hibernate session open around the request
 * and hide lazy-loading bugs. Appointments, non-demo customers and vehicles, and {@code IT API} fixture rows are
 * deleted around every test instead. Every 4xx assertion also checks that no appointment row was written.
 * <p>
 * The confirmation does not show the technician or bay, so the assignment is read from the appointment row,
 * found by the hash of its booking reference.
 * <p>
 * Dates are far in the future so the tests never expire: 2099-01-05 is a Monday in GMT, so
 * {@code 09:00Z} is 09:00 in London and 10:00 in Berlin (CET); 2099-07-06 is a Monday in BST;
 * 2099-03-29 is the Sunday London springs forward (01:00 GMT becomes 02:00 BST).
 * <p>
 * Request-format and framework errors live in {@link AppointmentApiErrorsIT}.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class AppointmentApiIT {

	private static final String APPOINTMENTS = "/api/v1/appointments";
	private static final String DAY = "2099-01-05";
	private static final long UNKNOWN_ID = 999_999;
	private static final String OWNED_BY_ANOTHER = "Vehicle %s is registered to another customer. "
			+ "Ownership changes are made by the dealership, not through online booking.";
	private static final String ALREADY_BOOKED =
			"Vehicle %s already has a confirmed appointment overlapping the requested time";

	private static final Guest JOHN = Guest.JOHN_FOCUS;
	private static final Guest MARIA = Guest.MARIA_FIAT;
	private static final Guest LENA = Guest.LENA_GOLF;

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
	long tyreRotation;
	long john;
	long focus; // John's LD19KXP
	long alice; // London: OIL_CHANGE, FULL_SERVICE, TYRE_ROTATION
	long bob; // London: OIL_CHANGE, BRAKE_SERVICE
	long carol; // London: TYRE_ROTATION

	long appointmentsBeforeRequest;

	@BeforeEach
	void setUp() {
		deleteAppointmentsAndFixtures();
		london = dealership("Keyloop London");
		berlin = dealership("Keyloop Berlin");
		oilChange = serviceType("OIL_CHANGE");
		brakeService = serviceType("BRAKE_SERVICE");
		fullService = serviceType("FULL_SERVICE");
		tyreRotation = serviceType("TYRE_ROTATION");
		john = id("SELECT id FROM customer WHERE phone = ?", "+447400123456");
		focus = id("SELECT id FROM vehicle WHERE registration = ?", "LD19KXP");
		alice = technician("Alice Smith");
		bob = technician("Bob Jones");
		carol = technician("Carol White");
	}

	@AfterEach
	void tearDown() {
		deleteAppointmentsAndFixtures();
	}

	// ── happy path ─────────────────────────────────────────────────────────

	@Test
	void shouldBookAppointmentWithLowestIdQualifiedTechnicianAndBay() throws Exception {
		// Given — Alice is the lowest-id OIL_CHANGE technician in London, Bay 1 the lowest-id bay
		long bay1 = bay(london, "Bay 1");

		// When
		ResultActions result = book(london, JOHN, oilChange, DAY + "T09:00:00Z");

		// Then — response
		result.andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("CONFIRMED"))
			.andExpect(jsonPath("$.dealership.id").value(london))
			.andExpect(jsonPath("$.dealership.name").value("Keyloop London"))
			.andExpect(jsonPath("$.vehicle.registration").value("LD19KXP"))
			.andExpect(jsonPath("$.serviceType.id").value(oilChange))
			.andExpect(jsonPath("$.serviceType.code").value("OIL_CHANGE"))
			.andExpect(jsonPath("$.serviceType.name").value("Oil change"))
			.andExpect(jsonPath("$.serviceType.durationMinutes").value(30))
			.andExpect(jsonPath("$.startTime").value(DAY + "T09:00:00Z"))
			.andExpect(jsonPath("$.endTime").value(DAY + "T09:30:00Z"));

		// Then — Location points at the reference, and the row is persisted with all six associations
		String reference = referenceOf(result);
		result.andExpect(header().string("Location", endsWith(APPOINTMENTS + "/" + reference)));
		Map<String, Object> row = jdbc.queryForMap("""
				SELECT dealership_id, customer_id, vehicle_id, service_type_id, technician_id, service_bay_id, status,
				       to_char(start_time AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS"Z"') AS start_time,
				       to_char(end_time   AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS"Z"') AS end_time
				FROM appointment WHERE %s
				""".formatted(Guest.BY_REFERENCE), reference);
		assertThat(row).containsExactlyInAnyOrderEntriesOf(Map.of(
				"dealership_id", london,
				"customer_id", john,
				"vehicle_id", focus,
				"service_type_id", oilChange,
				"technician_id", alice,
				"service_bay_id", bay1,
				"status", "CONFIRMED",
				"start_time", DAY + "T09:00:00Z",
				"end_time", DAY + "T09:30:00Z"));
	}

	@Test
	void shouldReturnTimesInUtcWhenRequestUsesAnotherOffset() throws Exception {
		// When — 10:00+01:00 is 09:00Z; FULL_SERVICE lasts 120 minutes
		ResultActions result = book(london, JOHN, fullService, DAY + "T10:00:00+01:00");

		// Then
		result.andExpect(status().isCreated())
			.andExpect(jsonPath("$.startTime").value(DAY + "T09:00:00Z"))
			.andExpect(jsonPath("$.endTime").value(DAY + "T11:00:00Z"));
	}

	@ParameterizedTest(name = "{0}")
	@CsvSource(delimiter = '|', textBlock = """
			London opens 08:00 GMT          | Keyloop London | LD19KXP | 2099-01-05T08:00:00Z
			London ends exactly at 18:00    | Keyloop London | LD19KXP | 2099-01-05T17:30:00Z
			Berlin opens 07:30 CET (06:30Z) | Keyloop Berlin | BLF1234 | 2099-01-05T06:30:00Z
			London opens 08:00 BST (07:00Z) | Keyloop London | LD19KXP | 2099-07-06T07:00:00Z
			""")
	void shouldBookWhenAppointmentTouchesOpeningHoursBoundary(String scenario, String dealership, String plate,
			String start) throws Exception {
		// When — OIL_CHANGE (30 min) is offered at both seed dealerships
		ResultActions result = book(dealership(dealership), Guest.seeded(plate), oilChange, start);

		// Then
		result.andExpect(status().isCreated())
			.andExpect(jsonPath("$.startTime").value(start));
	}

	@Test
	void shouldAddRealMinutesWhenAppointmentSpansSpringForward() throws Exception {
		// Given — night-shift dealership in London, open 00:00-06:00; clocks jump 01:00 GMT -> 02:00 BST
		long nightShift = fixtureDealership("IT API Night Shift", "Europe/London", "00:00", "06:00");
		fixtureBay(nightShift, "IT API Night Bay", true);
		fixtureTechnician(nightShift, "IT API Night Tech", true, fullService);

		// When — FULL_SERVICE (120 min) from 00:30 GMT on the spring-forward Sunday
		ResultActions result = book(nightShift, JOHN, fullService, "2099-03-29T00:30:00Z");

		// Then — 120 real minutes later is 02:30Z (03:30 BST local), not 02:30 local
		result.andExpect(status().isCreated())
			.andExpect(jsonPath("$.startTime").value("2099-03-29T00:30:00Z"))
			.andExpect(jsonPath("$.endTime").value("2099-03-29T02:30:00Z"));
	}

	// ── 404: unknown references ────────────────────────────────────────────

	@ParameterizedTest(name = "unknown {0}")
	@CsvSource({
			"dealershipId,  Dealership",
			"serviceTypeId, Service type",
	})
	void shouldReturn404WhenReferencedResourceDoesNotExist(String field, String resource) throws Exception {
		// Given
		Map<String, Object> request = JOHN.request(london, oilChange, DAY + "T09:00:00Z");
		request.put(field, UNKNOWN_ID);

		// When
		ResultActions result = post(Guest.toJson(request));

		// Then
		result.andExpectAll(problem(HttpStatus.NOT_FOUND, "NOT_FOUND",
				resource + " with id 999999 does not exist"));
	}

	// ── 422: business rules ────────────────────────────────────────────────

	@Test
	void shouldReturn422WhenStartIsInThePast() throws Exception {
		// When
		ResultActions result = book(london, JOHN, oilChange, "2020-01-06T09:00:00Z");

		// Then
		result.andExpectAll(problem(HttpStatus.UNPROCESSABLE_CONTENT, "START_IN_PAST",
				"Requested start time 2020-01-06T09:00:00Z is in the past"));
	}

	@ParameterizedTest(name = "{0}")
	@CsvSource(delimiter = '|', textBlock = """
			ends after close            | Keyloop London | LD19KXP | BRAKE_SERVICE | 2099-01-05T17:00:00Z | Requested time 17:00-18:30 is outside opening hours 08:00-18:00 (Europe/London)
			starts before open          | Keyloop London | LD19KXP | OIL_CHANGE    | 2099-01-05T07:45:00Z | Requested time 07:45-08:15 is outside opening hours 08:00-18:00 (Europe/London)
			before open in Berlin (CET) | Keyloop Berlin | BLF1234 | OIL_CHANGE    | 2099-01-05T06:00:00Z | Requested time 07:00-07:30 is outside opening hours 07:30-17:30 (Europe/Berlin)
			after close in London (BST) | Keyloop London | LD19KXP | OIL_CHANGE    | 2099-07-06T16:45:00Z | Requested time 17:45-18:15 is outside opening hours 08:00-18:00 (Europe/London)
			""")
	void shouldReturn422WhenOutsideOpeningHours(String scenario, String dealership, String plate,
			String serviceCode, String start, String detail) throws Exception {
		// When — opening hours are checked in the dealership's own zone
		ResultActions result = book(dealership(dealership), Guest.seeded(plate), serviceType(serviceCode), start);

		// Then
		result.andExpectAll(problem(HttpStatus.UNPROCESSABLE_CONTENT, "OUTSIDE_OPENING_HOURS", detail));
	}

	@Test
	void shouldReturn422WhenVehicleIsNotOwnedByCustomer() throws Exception {
		// When — the Fiat belongs to Maria, not John
		ResultActions result = book(london, JOHN.withVehicle("MR68FIA", "Fiat", "500"), oilChange,
				DAY + "T09:00:00Z");

		// Then
		result.andExpectAll(problem(HttpStatus.UNPROCESSABLE_CONTENT, "VEHICLE_NOT_OWNED_BY_CUSTOMER",
				OWNED_BY_ANOTHER.formatted("MR68FIA")));
	}

	@Test
	void shouldReportVehicleNotOwnedBeforeVehicleAlreadyBooked() throws Exception {
		// Given — Maria's Fiat is booked 09:00-09:30
		bookCreated(london, MARIA, oilChange, DAY + "T09:00:00Z");

		// When — John books Maria's Fiat at the same time: both rules fail, ownership (422) comes first
		ResultActions result = book(london, JOHN.withVehicle("MR68FIA", "Fiat", "500"), brakeService,
				DAY + "T09:00:00Z");

		// Then
		result.andExpectAll(problem(HttpStatus.UNPROCESSABLE_CONTENT, "VEHICLE_NOT_OWNED_BY_CUSTOMER",
				OWNED_BY_ANOTHER.formatted("MR68FIA")));
	}

	@Test
	void shouldReturn422WhenNoTechnicianAtDealershipHasTheSkill() throws Exception {
		// Given — every seed service is offered at both seed dealerships, so use a fixture service nobody holds
		long unoffered = fixtureServiceType("IT_API_UNOFFERED");

		// When
		ResultActions result = book(london, JOHN, unoffered, DAY + "T09:00:00Z");

		// Then
		result.andExpectAll(problem(HttpStatus.UNPROCESSABLE_CONTENT, "SERVICE_NOT_OFFERED",
				"No technician at dealership " + london + " is qualified for service type IT_API_UNOFFERED"));
	}

	@Test
	void shouldReturn422WhenOnlyQualifiedTechnicianIsInactive() throws Exception {
		// Given — the only OIL_CHANGE technician at the fixture dealership is inactive
		long dealership = fixtureDealership("IT API Inactive Only");
		fixtureBay(dealership, "IT API Bay", true);
		fixtureTechnician(dealership, "IT API Inactive Tech", false, oilChange);

		// When
		ResultActions result = book(dealership, JOHN, oilChange, DAY + "T09:00:00Z");

		// Then
		result.andExpectAll(problem(HttpStatus.UNPROCESSABLE_CONTENT, "SERVICE_NOT_OFFERED",
				"No technician at dealership " + dealership + " is qualified for service type OIL_CHANGE"));
	}

	@Test
	void shouldReturn422WhenOnlyTechnicianAtAnotherDealershipHasTheSkill() throws Exception {
		// Given — only a Berlin technician holds the fixture service
		long berlinOnly = fixtureServiceType("IT_API_BERLIN_ONLY");
		fixtureTechnician(berlin, "IT API Berlin Tech", true, berlinOnly);

		// When — booked in London
		ResultActions result = book(london, JOHN, berlinOnly, DAY + "T09:00:00Z");

		// Then
		result.andExpectAll(problem(HttpStatus.UNPROCESSABLE_CONTENT, "SERVICE_NOT_OFFERED",
				"No technician at dealership " + london + " is qualified for service type IT_API_BERLIN_ONLY"));
	}

	// ── 409: no capacity ───────────────────────────────────────────────────

	@Test
	void shouldReturn409WhenOnlyQualifiedTechnicianIsBusy() throws Exception {
		// Given — Bob is the only BRAKE_SERVICE technician in London: 09:00-10:30
		bookCreated(london, JOHN, brakeService, DAY + "T09:00:00Z");

		// When — overlaps the tail of Bob's appointment
		ResultActions result = book(london, MARIA, brakeService, DAY + "T10:00:00Z");

		// Then
		result.andExpectAll(problem(HttpStatus.CONFLICT, "NO_CAPACITY",
				"No qualified technician and service bay are both free from 10:00 to 11:30 (Europe/London) on "
						+ DAY + " at dealership " + london));
	}

	@Test
	void shouldReturn409WhenOnlyUnqualifiedTechnicianIsFree() throws Exception {
		// Given — Alice and Bob (the OIL_CHANGE technicians) are busy; Carol and Bay 3 are free
		bookCreated(london, JOHN, oilChange, DAY + "T09:00:00Z");
		bookCreated(london, MARIA, oilChange, DAY + "T09:00:00Z");

		// When
		ResultActions result = book(london, LENA, oilChange, DAY + "T09:00:00Z");

		// Then
		result.andExpectAll(problem(HttpStatus.CONFLICT, "NO_CAPACITY",
				"No qualified technician and service bay are both free from 09:00 to 09:30 (Europe/London) on "
						+ DAY + " at dealership " + london));
	}

	@Test
	void shouldReturn409WhenEveryBayIsBusyWhileQualifiedTechnicianIsFree() throws Exception {
		// Given — fixture dealership with ONE bay and TWO OIL_CHANGE technicians; the bay is taken
		long oneBay = fixtureDealership("IT API One Bay");
		fixtureBay(oneBay, "IT API Bay", true);
		fixtureTechnician(oneBay, "IT API Tech One", true, oilChange);
		fixtureTechnician(oneBay, "IT API Tech Two", true, oilChange);
		bookCreated(oneBay, JOHN, oilChange, DAY + "T09:00:00Z");

		// When — Tech Two is free, the only bay is not
		ResultActions result = book(oneBay, MARIA, oilChange, DAY + "T09:00:00Z");

		// Then
		result.andExpectAll(problem(HttpStatus.CONFLICT, "NO_CAPACITY",
				"No qualified technician and service bay are both free from 09:00 to 09:30 (Europe/London) on "
						+ DAY + " at dealership " + oneBay));
	}

	@Test
	void shouldReturn409WhenExistingBookingOverlapsOnlyTheTailOfRequest() throws Exception {
		// Given — Bob, the only BRAKE_SERVICE technician in London, is booked 10:00-11:30
		bookCreated(london, JOHN, brakeService, DAY + "T10:00:00Z");

		// When — 09:00-10:30 starts before Bob's booking and runs into it
		ResultActions result = book(london, MARIA, brakeService, DAY + "T09:00:00Z");

		// Then
		result.andExpectAll(problem(HttpStatus.CONFLICT, "NO_CAPACITY",
				"No qualified technician and service bay are both free from 09:00 to 10:30 (Europe/London) on "
						+ DAY + " at dealership " + london));
	}

	@Test
	void shouldReturn409WhenRequestContainsExistingBooking() throws Exception {
		// Given — Alice (lowest-id OIL_CHANGE and only FULL_SERVICE technician) is booked 09:30-10:00
		bookCreated(london, JOHN, oilChange, DAY + "T09:30:00Z");

		// When — FULL_SERVICE 09:00-11:00 contains Alice's booking; must be a 409, not a 500 from 23P01
		ResultActions result = book(london, MARIA, fullService, DAY + "T09:00:00Z");

		// Then
		result.andExpectAll(problem(HttpStatus.CONFLICT, "NO_CAPACITY",
				"No qualified technician and service bay are both free from 09:00 to 11:00 (Europe/London) on "
						+ DAY + " at dealership " + london));
	}

	@Test
	void shouldReturn409WhenDealershipHasNoActiveBay() throws Exception {
		// Given — a free, qualified technician but only an inactive bay
		long dealership = fixtureDealership("IT API No Active Bay");
		fixtureBay(dealership, "IT API Closed Bay", false);
		fixtureTechnician(dealership, "IT API Tech", true, oilChange);

		// When
		ResultActions result = book(dealership, JOHN, oilChange, DAY + "T09:00:00Z");

		// Then
		result.andExpectAll(problem(HttpStatus.CONFLICT, "NO_CAPACITY",
				"No qualified technician and service bay are both free from 09:00 to 09:30 (Europe/London) on "
						+ DAY + " at dealership " + dealership));
	}

	// ── assignment ─────────────────────────────────────────────────────────

	@Test
	void shouldAssignNextQualifiedTechnicianWhenLowestIdOneIsBusy() throws Exception {
		// Given — Alice and Bay 1 are taken 09:00-09:30
		bookCreated(london, JOHN, oilChange, DAY + "T09:00:00Z");

		// When
		ResultActions result = book(london, MARIA, oilChange, DAY + "T09:00:00Z");

		// Then
		result.andExpect(status().isCreated());
		assertThat(assignment(result)).containsExactlyInAnyOrderEntriesOf(
				Map.of("technician_id", bob, "service_bay_id", bay(london, "Bay 2")));
	}

	@Test
	void shouldSkipFreeUnqualifiedTechnicianWithLowerId() throws Exception {
		// Given — Alice busy 09:00-11:00; Bob (lower id than Carol) is free but cannot do TYRE_ROTATION
		bookCreated(london, JOHN, fullService, DAY + "T09:00:00Z");

		// When
		ResultActions result = book(london, MARIA, tyreRotation, DAY + "T09:00:00Z");

		// Then
		assertThat(bob).isLessThan(carol);
		result.andExpect(status().isCreated());
		assertThat(assignment(result)).containsExactlyInAnyOrderEntriesOf(
				Map.of("technician_id", carol, "service_bay_id", bay(london, "Bay 2")));
	}

	@Test
	void shouldAllowBackToBackBookingOnSameResources() throws Exception {
		// Given — Focus, Alice and Bay 1 taken 09:00-09:30
		bookCreated(london, JOHN, oilChange, DAY + "T09:00:00Z");

		// When — half-open intervals: 09:30 is free again for the same vehicle, technician and bay
		ResultActions result = book(london, JOHN, oilChange, DAY + "T09:30:00Z");

		// Then
		result.andExpect(status().isCreated())
			.andExpect(jsonPath("$.startTime").value(DAY + "T09:30:00Z"))
			.andExpect(jsonPath("$.endTime").value(DAY + "T10:00:00Z"));
		assertThat(assignment(result)).containsExactlyInAnyOrderEntriesOf(
				Map.of("technician_id", alice, "service_bay_id", bay(london, "Bay 1")));
		assertThat(appointmentCount()).isEqualTo(2);
	}

	@Test
	void shouldAllowBookingThatEndsWhenExistingBookingStarts() throws Exception {
		// Given — Focus, Alice and Bay 1 taken 09:30-10:00
		bookCreated(london, JOHN, oilChange, DAY + "T09:30:00Z");

		// When — 09:00-09:30 ends exactly when the existing booking starts
		ResultActions result = book(london, JOHN, oilChange, DAY + "T09:00:00Z");

		// Then
		result.andExpect(status().isCreated())
			.andExpect(jsonPath("$.startTime").value(DAY + "T09:00:00Z"))
			.andExpect(jsonPath("$.endTime").value(DAY + "T09:30:00Z"));
		assertThat(assignment(result)).containsExactlyInAnyOrderEntriesOf(
				Map.of("technician_id", alice, "service_bay_id", bay(london, "Bay 1")));
		assertThat(appointmentCount()).isEqualTo(2);
	}

	@Test
	void shouldIgnoreCancelledAppointmentOnSameTechnicianBayAndVehicle() throws Exception {
		// Given — a CANCELLED appointment holds Focus, Alice and Bay 1 at 09:00-09:30
		long bay1 = bay(london, "Bay 1");
		insertAppointment(london, john, focus, oilChange, alice, bay1,
				DAY + "T09:00:00Z", DAY + "T09:30:00Z", "CANCELLED");

		// When
		ResultActions result = book(london, JOHN, oilChange, DAY + "T09:00:00Z");

		// Then — cancelled bookings free every resource, so the lowest ids are assigned again
		result.andExpect(status().isCreated());
		assertThat(assignment(result)).containsExactlyInAnyOrderEntriesOf(
				Map.of("technician_id", alice, "service_bay_id", bay1));
		assertThat(appointmentCount()).isEqualTo(2);
	}

	@Test
	void shouldNeverAssignInactiveTechnicianWithLowerId() throws Exception {
		// Given — the inactive OIL_CHANGE technician is created first, so has the lower id
		long dealership = fixtureDealership("IT API Inactive Tech");
		long bay = fixtureBay(dealership, "IT API Bay", true);
		long inactive = fixtureTechnician(dealership, "IT API Inactive Tech", false, oilChange);
		long active = fixtureTechnician(dealership, "IT API Active Tech", true, oilChange);

		// When
		ResultActions result = book(dealership, JOHN, oilChange, DAY + "T09:00:00Z");

		// Then
		assertThat(inactive).isLessThan(active);
		result.andExpect(status().isCreated());
		assertThat(assignment(result)).containsExactlyInAnyOrderEntriesOf(
				Map.of("technician_id", active, "service_bay_id", bay));
	}

	@Test
	void shouldNeverAssignInactiveBayWithLowerId() throws Exception {
		// Given — the inactive bay is created first, so has the lower id
		long dealership = fixtureDealership("IT API Inactive Bay");
		long inactive = fixtureBay(dealership, "IT API Closed Bay", false);
		long active = fixtureBay(dealership, "IT API Open Bay", true);
		long technician = fixtureTechnician(dealership, "IT API Tech", true, oilChange);

		// When
		ResultActions result = book(dealership, JOHN, oilChange, DAY + "T09:00:00Z");

		// Then
		assertThat(inactive).isLessThan(active);
		result.andExpect(status().isCreated());
		assertThat(assignment(result)).containsExactlyInAnyOrderEntriesOf(
				Map.of("technician_id", technician, "service_bay_id", active));
	}

	// ── 409: vehicle already booked ────────────────────────────────────────

	@Test
	void shouldReturn409WhenVehicleAlreadyBookedAtSameDealership() throws Exception {
		// Given — Focus booked 09:00-09:30 with Alice
		bookCreated(london, JOHN, oilChange, DAY + "T09:00:00Z");

		// When — Bob is free for brakes, so capacity is not the problem
		ResultActions result = book(london, JOHN, brakeService, DAY + "T09:15:00Z");

		// Then
		result.andExpectAll(problem(HttpStatus.CONFLICT, "VEHICLE_ALREADY_BOOKED", ALREADY_BOOKED.formatted("LD19KXP")));
		assertThat(appointmentCount()).isEqualTo(1);
	}

	@Test
	void shouldReturn409WhenVehicleAlreadyBookedAtDifferentDealership() throws Exception {
		// Given — Focus booked in London 09:00-09:30Z
		bookCreated(london, JOHN, oilChange, DAY + "T09:00:00Z");

		// When — same instant in Berlin (10:00 local, open, Dieter free)
		ResultActions result = book(berlin, JOHN, oilChange, DAY + "T09:00:00Z");

		// Then
		result.andExpectAll(problem(HttpStatus.CONFLICT, "VEHICLE_ALREADY_BOOKED", ALREADY_BOOKED.formatted("LD19KXP")));
	}

	@Test
	void shouldReportVehicleAlreadyBookedBeforeNoCapacity() throws Exception {
		// Given — Focus has Alice (the only FULL_SERVICE technician) 09:00-11:00
		bookCreated(london, JOHN, fullService, DAY + "T09:00:00Z");

		// When — both rules fail; the vehicle check comes first
		ResultActions result = book(london, JOHN, fullService, DAY + "T10:00:00Z");

		// Then
		result.andExpectAll(problem(HttpStatus.CONFLICT, "VEHICLE_ALREADY_BOOKED", ALREADY_BOOKED.formatted("LD19KXP")));
	}

	@ParameterizedTest(name = "{0}")
	@CsvSource(delimiter = '|', textBlock = """
			existing overlaps the tail of the request | 2099-01-05T10:00:00Z | BRAKE_SERVICE | 2099-01-05T09:00:00Z
			request contains the existing booking     | 2099-01-05T09:30:00Z | FULL_SERVICE  | 2099-01-05T09:00:00Z
			""")
	void shouldReturn409WhenVehicleBookingElsewhereOverlaps(String scenario, String existingStart,
			String requestedService, String requestedStart) throws Exception {
		// Given — Focus has a 30-minute OIL_CHANGE in London
		bookCreated(london, JOHN, oilChange, existingStart);

		// When — booked in Berlin, where Eva (brakes) and Dieter (full service) are free, so capacity is no issue
		ResultActions result = book(berlin, JOHN, serviceType(requestedService), requestedStart);

		// Then
		result.andExpectAll(problem(HttpStatus.CONFLICT, "VEHICLE_ALREADY_BOOKED", ALREADY_BOOKED.formatted("LD19KXP")));
	}

	// ── helpers: HTTP ──────────────────────────────────────────────────────

	private ResultActions book(long dealership, Guest guest, long serviceType, String start) throws Exception {
		return post(guest.json(dealership, serviceType, start));
	}

	private void bookCreated(long dealership, Guest guest, long serviceType, String start) throws Exception {
		book(dealership, guest, serviceType, start).andExpect(status().isCreated());
	}

	/** Every request goes through here, so {@link #problem} can check that a 4xx wrote no appointment row. */
	private ResultActions post(String body) throws Exception {
		appointmentsBeforeRequest = appointmentCount();
		return mvc.perform(MockMvcRequestBuilders.post(APPOINTMENTS)
			.contentType(MediaType.APPLICATION_JSON)
			.content(body));
	}

	private static String referenceOf(ResultActions result) throws Exception {
		return JsonPath.read(result.andReturn().getResponse().getContentAsString(), "$.bookingReference");
	}

	/** The technician and bay assigned to the booking, read from its row: the confirmation does not show them. */
	private Map<String, Object> assignment(ResultActions result) throws Exception {
		return jdbc.queryForMap("SELECT technician_id, service_bay_id FROM appointment WHERE " + Guest.BY_REFERENCE,
				referenceOf(result));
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

	private void deleteAppointmentsAndFixtures() {
		Guest.deleteBookingsAndGuests(jdbc);
		jdbc.update("""
				DELETE FROM technician_skill
				WHERE technician_id IN (SELECT id FROM technician WHERE name LIKE 'IT API %')
				   OR service_type_id IN (SELECT id FROM service_type WHERE code LIKE 'IT\\_API\\_%')
				""");
		jdbc.update("DELETE FROM technician WHERE name LIKE 'IT API %'");
		jdbc.update("DELETE FROM service_bay WHERE name LIKE 'IT API %'");
		jdbc.update("DELETE FROM dealership WHERE name LIKE 'IT API %'");
		jdbc.update("DELETE FROM service_type WHERE code LIKE 'IT\\_API\\_%'");
	}

	/** A dealership in Europe/London open 08:00-18:00, like the London seed. */
	private long fixtureDealership(String name) {
		return fixtureDealership(name, "Europe/London", "08:00", "18:00");
	}

	/** Always in GB, so the seeded UK phone numbers are read the same way as in London. */
	private long fixtureDealership(String name, String zone, String opensAt, String closesAt) {
		return id("INSERT INTO dealership (name, time_zone, country_code, opens_at, closes_at) "
				+ "VALUES (?, ?, 'GB', CAST(? AS time), CAST(? AS time)) RETURNING id", name, zone, opensAt, closesAt);
	}

	private long fixtureBay(long dealership, String name, boolean active) {
		return id("INSERT INTO service_bay (dealership_id, name, active) VALUES (?, ?, ?) RETURNING id",
				dealership, name, active);
	}

	private long fixtureTechnician(long dealership, String name, boolean active, long skill) {
		long technician = id("INSERT INTO technician (dealership_id, name, active) VALUES (?, ?, ?) RETURNING id",
				dealership, name, active);
		jdbc.update("INSERT INTO technician_skill (technician_id, service_type_id) VALUES (?, ?)", technician, skill);
		return technician;
	}

	/** A 60-minute service type; the code must start with {@code IT_API_} so teardown removes it. */
	private long fixtureServiceType(String code) {
		return id("INSERT INTO service_type (code, name, duration_minutes) VALUES (?, 'IT API service', 60) RETURNING id",
				code);
	}

	/** Plain JDBC, so the row can be CANCELLED from the start; the reference hash is random. */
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

	private long dealership(String name) {
		return id("SELECT id FROM dealership WHERE name = ?", name);
	}

	private long serviceType(String code) {
		return id("SELECT id FROM service_type WHERE code = ?", code);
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

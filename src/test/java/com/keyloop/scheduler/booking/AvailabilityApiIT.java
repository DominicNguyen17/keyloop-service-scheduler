package com.keyloop.scheduler.booking;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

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
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Phase 6 acceptance tests: {@code GET /api/v1/dealerships/{id}/availability?serviceTypeId=&date=}. Candidate
 * starts every 15 minutes from opening time on the dealership's local date; a slot is listed when a qualified
 * active technician and an active bay are both free for the whole service, it ends by closing time, and it does not
 * start in the past. Slots are UTC instants in chronological order. Availability is advisory and writes nothing.
 * <p>
 * Busy-resource scenarios use {@code IT API} dealerships with an exact number of technicians and bays, so the
 * expected slots do not depend on the seed. Not {@code @Transactional}: booked rows are written by the server.
 * <p>
 * 2099-01-05 is a Monday in GMT; London is 08:00-18:00, Berlin 07:30-17:30 (CET = UTC+1 in January).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class AvailabilityApiIT {

	private static final String DAY = "2099-01-05";
	private static final long UNKNOWN_ID = 999_999;
	private static final ZoneId LONDON = ZoneId.of("Europe/London");

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	// seed ids, looked up by natural key
	long london;
	long berlin;
	long oilChange; // 30 minutes
	long fullService; // 120 minutes
	long john;
	long focus; // John's LD19KXP

	long appointmentsBefore;
	long customersBefore;
	long vehiclesBefore;

	@BeforeEach
	void setUp() {
		deleteAll();
		london = id("SELECT id FROM dealership WHERE name = ?", "Keyloop London");
		berlin = id("SELECT id FROM dealership WHERE name = ?", "Keyloop Berlin");
		oilChange = id("SELECT id FROM service_type WHERE code = ?", "OIL_CHANGE");
		fullService = id("SELECT id FROM service_type WHERE code = ?", "FULL_SERVICE");
		john = id("SELECT id FROM customer WHERE phone = ?", "+447400123456");
		focus = id("SELECT id FROM vehicle WHERE registration = ?", "LD19KXP");
	}

	@AfterEach
	void tearDown() {
		deleteAll();
	}

	// ── empty day ──────────────────────────────────────────────────────────

	@Test
	void shouldListEveryQuarterHourFromOpeningToLastFittingStartWhenLondonDayIsEmpty() throws Exception {
		// When
		ResultActions result = availability(london, oilChange, DAY);

		// Then — 08:00 to 17:30 local (= UTC in January): 39 slots, the last ending at closing time
		result.andExpect(status().isOk())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
			.andExpect(content().json("""
					{"dealershipId": %d, "serviceTypeId": %d, "date": "2099-01-05", "timeZone": "Europe/London",
					 "durationMinutes": 30, "slots": %s}
					""".formatted(london, oilChange, slotsJson(LocalDate.parse(DAY), LONDON, "08:00", "17:30", 30)),
					JsonCompareMode.STRICT))
			.andExpect(jsonPath("$.slots.length()").value(39))
			.andExpect(jsonPath("$.slots[0].startTime").value("2099-01-05T08:00:00Z"))
			.andExpect(jsonPath("$.slots[38].endTime").value("2099-01-05T18:00:00Z"));
		assertNothingWritten();
	}

	@Test
	void shouldStopAtTheLastStartThatEndsByClosingWhenServiceIsLonger() throws Exception {
		// When — FULL_SERVICE takes 120 minutes
		ResultActions result = availability(london, fullService, DAY);

		// Then — 08:00 to 16:00: 33 slots
		result.andExpect(status().isOk())
			.andExpect(jsonPath("$.durationMinutes").value(120))
			.andExpect(jsonPath("$.slots.length()").value(33))
			.andExpect(jsonPath("$.slots[0].startTime").value("2099-01-05T08:00:00Z"))
			.andExpect(jsonPath("$.slots[0].endTime").value("2099-01-05T10:00:00Z"))
			.andExpect(jsonPath("$.slots[32].startTime").value("2099-01-05T16:00:00Z"))
			.andExpect(jsonPath("$.slots[32].endTime").value("2099-01-05T18:00:00Z"));
	}

	@Test
	void shouldUseBerlinsOwnZoneAndOpeningHours() throws Exception {
		// When
		ResultActions result = availability(berlin, oilChange, DAY);

		// Then — 07:30 to 17:00 CET is 06:30Z to 16:00Z: 39 slots
		result.andExpect(status().isOk())
			.andExpect(content().json("""
					{"dealershipId": %d, "serviceTypeId": %d, "date": "2099-01-05", "timeZone": "Europe/Berlin",
					 "durationMinutes": 30, "slots": %s}
					""".formatted(berlin, oilChange,
					slotsJson(LocalDate.parse(DAY), ZoneId.of("Europe/Berlin"), "07:30", "17:00", 30)),
					JsonCompareMode.STRICT))
			.andExpect(jsonPath("$.slots[0].startTime").value("2099-01-05T06:30:00Z"))
			.andExpect(jsonPath("$.slots[38].startTime").value("2099-01-05T16:00:00Z"));
	}

	@ParameterizedTest(name = "{0} ({1}): first slot {2}")
	@CsvSource({
			"2099-03-28, Saturday before spring forward (GMT), 2099-03-28T08:00:00Z, 2099-03-28T17:30:00Z",
			"2099-03-29, spring forward day (BST),             2099-03-29T07:00:00Z, 2099-03-29T16:30:00Z",
			"2099-10-24, Saturday before fall back (BST),      2099-10-24T07:00:00Z, 2099-10-24T16:30:00Z",
			"2099-10-25, fall back day (GMT),                  2099-10-25T08:00:00Z, 2099-10-25T17:30:00Z" })
	void shouldStartAtLocalOpeningTimeOnDaylightSavingChangeDays(String date, String scenario, String firstStart,
			String lastStart) throws Exception {
		// When
		ResultActions result = availability(london, oilChange, date);

		// Then — 08:00-17:30 local every day; the UTC instants move with the offset
		result.andExpect(status().isOk())
			.andExpect(jsonPath("$.date").value(date))
			.andExpect(jsonPath("$.slots.length()").value(39))
			.andExpect(jsonPath("$.slots[0].startTime").value(firstStart))
			.andExpect(jsonPath("$.slots[38].startTime").value(lastStart));
	}

	// ── busy resources ─────────────────────────────────────────────────────

	@Test
	void shouldOmitEverySlotTouchingTheBusyIntervalWhenNoQualifiedTechnicianIsFree() throws Exception {
		// Given — one technician, two bays; the technician is busy 10:00-11:00
		long dealership = fixtureDealership("IT API Avail Technician");
		long technician = fixtureTechnician(dealership, "IT API Tech 1", true);
		long bay1 = fixtureBay(dealership, "IT API Bay 1", true);
		fixtureBay(dealership, "IT API Bay 2", true);
		insertAppointment(dealership, technician, bay1, "10:00", "11:00", "CONFIRMED");

		// When
		ResultActions result = availability(dealership, oilChange, DAY);

		// Then — 09:45 to 10:45 overlap partly or fully and are gone; 09:30 (ends 10:00) and 11:00 stay
		result.andExpect(status().isOk()).andExpect(jsonPath("$.slots[*].startTime")
			.value(startsUtc("08:00", "09:30", "11:00", "17:30")));
	}

	@Test
	void shouldOmitEverySlotTouchingTheBusyIntervalWhenNoBayIsFree() throws Exception {
		// Given — two technicians, one bay; the bay is busy 10:00-11:00
		long dealership = fixtureDealership("IT API Avail Bay");
		long technician1 = fixtureTechnician(dealership, "IT API Tech 1", true);
		fixtureTechnician(dealership, "IT API Tech 2", true);
		long bay = fixtureBay(dealership, "IT API Bay 1", true);
		insertAppointment(dealership, technician1, bay, "10:00", "11:00", "CONFIRMED");

		// When
		ResultActions result = availability(dealership, oilChange, DAY);

		// Then
		result.andExpect(status().isOk()).andExpect(jsonPath("$.slots[*].startTime")
			.value(startsUtc("08:00", "09:30", "11:00", "17:30")));
	}

	@Test
	void shouldKeepBackToBackSlotsAroundABookingThatDoesNotStartOnTheGrid() throws Exception {
		// Given — capacity one, busy 09:10-10:00: every slot that touches it goes, the 10:00 slot stays
		long dealership = fixtureDealership("IT API Avail Back To Back");
		long technician = fixtureTechnician(dealership, "IT API Tech 1", true);
		long bay = fixtureBay(dealership, "IT API Bay 1", true);
		insertAppointment(dealership, technician, bay, "09:10", "10:00", "CONFIRMED");

		// When
		ResultActions result = availability(dealership, oilChange, DAY);

		// Then — 08:30 ends 09:00 (kept); 08:45 ends 09:15 (overlaps by 5 minutes, gone); 10:00 starts at the end
		result.andExpect(status().isOk()).andExpect(jsonPath("$.slots[*].startTime")
			.value(startsUtc("08:00", "08:30", "10:00", "17:30")));
	}

	@Test
	void shouldKeepSlotWhenOneTechnicianIsBusyButAnotherQualifiedOneIsFree() throws Exception {
		// Given — London: Alice busy 10:00-11:00 in Bay 1; Bob (also OIL_CHANGE) and Bays 2-3 are free
		long alice = id("SELECT id FROM technician WHERE name = ?", "Alice Smith");
		long bay1 = id("SELECT id FROM service_bay WHERE dealership_id = ? AND name = 'Bay 1'", london);
		insertAppointment(london, alice, bay1, "10:00", "11:00", "CONFIRMED");

		// When
		ResultActions result = availability(london, oilChange, DAY);

		// Then — the whole day
		result.andExpect(status().isOk()).andExpect(jsonPath("$.slots.length()").value(39))
			.andExpect(jsonPath("$.slots[*].startTime").value(startsUtc("08:00", "17:30")));
	}

	@Test
	void shouldNotLetCancelledAppointmentsBlockSlots() throws Exception {
		// Given — capacity one; only a CANCELLED appointment at 10:00-11:00
		long dealership = fixtureDealership("IT API Avail Cancelled");
		long technician = fixtureTechnician(dealership, "IT API Tech 1", true);
		long bay = fixtureBay(dealership, "IT API Bay 1", true);
		insertAppointment(dealership, technician, bay, "10:00", "11:00", "CANCELLED");

		// When
		ResultActions result = availability(dealership, oilChange, DAY);

		// Then
		result.andExpect(status().isOk()).andExpect(jsonPath("$.slots[*].startTime").value(startsUtc("08:00", "17:30")));
	}

	@Test
	void shouldNeverCountAnInactiveTechnician() throws Exception {
		// Given — the only free qualified technician is inactive; two active bays
		long dealership = fixtureDealership("IT API Avail Inactive Tech");
		long active = fixtureTechnician(dealership, "IT API Tech 1", true);
		fixtureTechnician(dealership, "IT API Tech 2 inactive", false);
		long bay1 = fixtureBay(dealership, "IT API Bay 1", true);
		fixtureBay(dealership, "IT API Bay 2", true);
		insertAppointment(dealership, active, bay1, "10:00", "11:00", "CONFIRMED");

		// When
		ResultActions result = availability(dealership, oilChange, DAY);

		// Then
		result.andExpect(status().isOk()).andExpect(jsonPath("$.slots[*].startTime")
			.value(startsUtc("08:00", "09:30", "11:00", "17:30")));
	}

	@Test
	void shouldNeverCountAnInactiveBay() throws Exception {
		// Given — two active technicians; the only free bay is inactive
		long dealership = fixtureDealership("IT API Avail Inactive Bay");
		long technician1 = fixtureTechnician(dealership, "IT API Tech 1", true);
		fixtureTechnician(dealership, "IT API Tech 2", true);
		long bay1 = fixtureBay(dealership, "IT API Bay 1", true);
		fixtureBay(dealership, "IT API Bay 2 inactive", false);
		insertAppointment(dealership, technician1, bay1, "10:00", "11:00", "CONFIRMED");

		// When
		ResultActions result = availability(dealership, oilChange, DAY);

		// Then
		result.andExpect(status().isOk()).andExpect(jsonPath("$.slots[*].startTime")
			.value(startsUtc("08:00", "09:30", "11:00", "17:30")));
	}

	// ── past slots ─────────────────────────────────────────────────────────

	@Test
	void shouldReturnNoSlotsWhenDateIsInThePast() throws Exception {
		// When
		ResultActions result = availability(london, oilChange, "2020-01-06");

		// Then
		result.andExpect(status().isOk()).andExpect(content().json("""
				{"dealershipId": %d, "serviceTypeId": %d, "date": "2020-01-06", "timeZone": "Europe/London",
				 "durationMinutes": 30, "slots": []}
				""".formatted(london, oilChange), JsonCompareMode.STRICT));
		assertNothingWritten();
	}

	@Test
	void shouldNotListAnySlotStartingBeforeNowWhenDateIsTodayInTheDealershipsZone() throws Exception {
		// Given — today's local date in London; the day has no appointments
		Instant before = Instant.now();
		LocalDate today = LocalDate.now(LONDON);

		// When
		ResultActions result = availability(london, oilChange, today.toString());
		Instant after = Instant.now();

		// Then — nothing before the request was received
		result.andExpect(status().isOk()).andExpect(jsonPath("$.date").value(today.toString()));
		List<Instant> starts = starts(result);
		assertThat(starts).allSatisfy(start -> assertThat(start).isAfterOrEqualTo(before));
		assertThat(starts).isSorted();

		// Then — and nothing missing after it. The server read its clock somewhere between `before` and `after`,
		// so the first slot is the first quarter hour (from 08:00) at or after one of them: a quarter-hour boundary
		// or 08:00 passing during the call is tolerated. Skipped from 17:00 (near closing) and if the local date
		// changed mid-test.
		boolean sameDate = before.atZone(LONDON).toLocalDate().equals(today)
				&& after.atZone(LONDON).toLocalDate().equals(today);
		if (sameDate && after.atZone(LONDON).toLocalTime().isBefore(LocalTime.of(17, 0))) {
			Instant opening = today.atTime(8, 0).atZone(LONDON).toInstant();
			assertThat(starts).isNotEmpty();
			assertThat(starts.get(0)).isBetween(nextQuarterHour(max(before, opening)),
					nextQuarterHour(max(after, opening)));
		}
	}

	/** The first quarter hour at or after {@code instant}; London's offsets are whole hours, so UTC and local agree. */
	private static Instant nextQuarterHour(Instant instant) {
		long quarter = Duration.ofMinutes(15).toSeconds();
		long seconds = instant.getEpochSecond();
		boolean onBoundary = seconds % quarter == 0 && instant.getNano() == 0;
		return Instant.ofEpochSecond(onBoundary ? seconds : (seconds / quarter + 1) * quarter);
	}

	private static Instant max(Instant a, Instant b) {
		return a.isAfter(b) ? a : b;
	}

	// ── availability reserves nothing ──────────────────────────────────────

	@Test
	void shouldStopListingTheBookedSlotWhenTheOnlyPairIsTaken() throws Exception {
		// Given — capacity one; a guest books the first slot offered
		long dealership = fixtureDealership("IT API Avail Book First");
		fixtureTechnician(dealership, "IT API Tech 1", true);
		fixtureBay(dealership, "IT API Bay 1", true);
		String first = JsonPath.read(availabilityBody(dealership, oilChange, DAY), "$.slots[0].startTime");
		book(dealership, Guest.newGuest("IT API Avail Guest", "07400 300001", "it-avail 1"), first)
			.andExpect(status().isCreated());

		// When
		ResultActions result = availability(dealership, oilChange, DAY);

		// Then — 08:00 and 08:15 now overlap the booking; the next free start is 08:30
		result.andExpect(status().isOk()).andExpect(jsonPath("$.slots[*].startTime")
			.value(startsUtc("08:30", "17:30")));
	}

	@Test
	void shouldStillListTheBookedSlotWhenAnotherPairIsFree() throws Exception {
		// Given — London has two OIL_CHANGE technicians; a guest books the first slot offered
		String first = JsonPath.read(availabilityBody(london, oilChange, DAY), "$.slots[0].startTime");
		book(london, Guest.JOHN_FOCUS, first).andExpect(status().isCreated());

		// When
		ResultActions result = availability(london, oilChange, DAY);

		// Then — Bob and Bay 2 are still free at 08:00
		result.andExpect(status().isOk()).andExpect(jsonPath("$.slots[0].startTime").value(first))
			.andExpect(jsonPath("$.slots.length()").value(39));
	}

	@Test
	void shouldGiveTheSameAnswerTwiceAndWriteNothing() throws Exception {
		// Given — capacity one
		long dealership = fixtureDealership("IT API Avail Twice");
		fixtureTechnician(dealership, "IT API Tech 1", true);
		fixtureBay(dealership, "IT API Bay 1", true);

		// When
		String firstAnswer = availabilityBody(dealership, oilChange, DAY);
		assertNothingWritten();
		String secondAnswer = availabilityBody(dealership, oilChange, DAY);

		// Then
		assertNothingWritten();
		assertThat(JsonPath.<List<?>>read(firstAnswer, "$.slots")).hasSize(39);
		assertThat(secondAnswer).isEqualTo(firstAnswer);
	}

	@Test
	void shouldNeverExposeCustomerOrVehicleData() throws Exception {
		// Given — John's Focus is booked at 09:00
		book(london, Guest.JOHN_FOCUS, DAY + "T09:00:00Z").andExpect(status().isCreated());

		// When
		ResultActions result = availability(london, oilChange, DAY);

		// Then — only the six documented fields, and none of the booking's personal data
		result.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(6))
			.andExpect(jsonPath("$.slots[0].length()").value(2));
		for (String personal : List.of("John", "Carter", "+447400123456", "john.carter", "LD19KXP", "Ford", "Focus",
				"WF0XXXGCDX1234567", "customer", "vehicle", "bookingReference", "technician", "Bay")) {
			result.andExpect(content().string(not(containsString(personal))));
		}
	}

	// ── errors ─────────────────────────────────────────────────────────────

	@Test
	void shouldReturn404WhenDealershipDoesNotExist() throws Exception {
		// When
		ResultActions result = availability(UNKNOWN_ID, oilChange, DAY);

		// Then
		result.andExpectAll(problem(HttpStatus.NOT_FOUND, "NOT_FOUND", "Dealership with id 999999 does not exist"));
	}

	@Test
	void shouldReturn404WhenServiceTypeDoesNotExist() throws Exception {
		// When
		ResultActions result = availability(london, UNKNOWN_ID, DAY);

		// Then
		result.andExpectAll(problem(HttpStatus.NOT_FOUND, "NOT_FOUND", "Service type with id 999999 does not exist"));
	}

	@Test
	void shouldReturn422ServiceNotOfferedWhenOnlyAnInactiveTechnicianIsQualified() throws Exception {
		// Given — same rule and detail as booking
		long dealership = fixtureDealership("IT API Avail Not Offered");
		fixtureTechnician(dealership, "IT API Tech 1 inactive", false);
		fixtureBay(dealership, "IT API Bay 1", true);

		// When
		ResultActions result = availability(dealership, oilChange, DAY);

		// Then
		result.andExpectAll(problem(HttpStatus.UNPROCESSABLE_CONTENT, "SERVICE_NOT_OFFERED",
				"No technician at dealership " + dealership + " is qualified for service type OIL_CHANGE"));
	}

	@Test
	void shouldReturn422ServiceNotOfferedWhenNoTechnicianHoldsTheSkill() throws Exception {
		// Given — nobody at Berlin is qualified for a new service type
		long serviceType = id("INSERT INTO service_type (code, name, duration_minutes) "
				+ "VALUES ('IT_API_AVAIL', 'IT API service', 60) RETURNING id");

		// When
		ResultActions result = availability(berlin, serviceType, DAY);

		// Then
		result.andExpectAll(problem(HttpStatus.UNPROCESSABLE_CONTENT, "SERVICE_NOT_OFFERED",
				"No technician at dealership " + berlin + " is qualified for service type IT_API_AVAIL"));
	}

	@Test
	void shouldReturn400ListingBothParametersWhenServiceTypeAndDateAreMissing() throws Exception {
		// When
		ResultActions result = availability(london, null, null);

		// Then — in field-name order
		result.andExpectAll(problem(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED",
				"Request has invalid fields: date is required; serviceTypeId is required"))
			.andExpect(jsonPath("$.errors.length()").value(2))
			.andExpect(jsonPath("$.errors[0].field").value("date"))
			.andExpect(jsonPath("$.errors[0].message").value("is required"))
			.andExpect(jsonPath("$.errors[1].field").value("serviceTypeId"))
			.andExpect(jsonPath("$.errors[1].message").value("is required"));
	}

	@Test
	void shouldReturn400WhenDateIsMissing() throws Exception {
		// When
		ResultActions result = availability(london, oilChange, null);

		// Then
		result.andExpectAll(invalidField("date", "is required"));
	}

	@ParameterizedTest(name = "date {0}")
	@ValueSource(strings = { "abc", "2099-02-30", "05/01/2099" })
	void shouldReturn400WhenDateIsNotAnIsoDate(String date) throws Exception {
		// When
		ResultActions result = availability(london, oilChange, date);

		// Then
		result.andExpectAll(invalidField("date", "must be a date in ISO format, e.g. 2099-01-05"));
	}

	@ParameterizedTest(name = "serviceTypeId {0}")
	@ValueSource(strings = { "x", "1.5" })
	void shouldReturn400WhenServiceTypeIdIsNotAWholeNumber(String serviceTypeId) throws Exception {
		// When
		ResultActions result = availability(london, serviceTypeId, DAY);

		// Then
		result.andExpectAll(invalidField("serviceTypeId", "must be a whole number"));
	}

	@Test
	void shouldReturn400WhenDealershipIdInThePathIsNotAWholeNumber() throws Exception {
		// When
		ResultActions result = availability("abc", oilChange, DAY);

		// Then
		result.andExpectAll(invalidField("dealershipId", "must be a whole number"));
	}

	/** The query parameter as received (MockMvc does not URL-decode params, so {@code +} is literal here). */
	@ParameterizedTest(name = "date {0}")
	@ValueSource(strings = { "+999999999-12-31", "+300000-01-01", "-5000-01-01", "0000-01-01" })
	void shouldReturn400WhenDateIsOutsideYearsOneTo9999(String date) throws Exception {
		// When
		ResultActions result = availability(london, oilChange, date);

		// Then — never a 500 from date arithmetic or a timestamptz overflow
		result.andExpectAll(invalidField("date", "must be between 0001-01-01 and 9999-12-31"));
	}

	@Test
	void shouldListSlotsOnTheLastSupportedDate() throws Exception {
		// When
		ResultActions result = availability(london, oilChange, "9999-12-31");

		// Then — the upper bound is inclusive
		result.andExpect(status().isOk())
			.andExpect(jsonPath("$.date").value("9999-12-31"))
			.andExpect(jsonPath("$.slots.length()").value(39))
			.andExpect(jsonPath("$.slots[0].startTime").value("9999-12-31T08:00:00Z"));
		assertNothingWritten();
	}

	// ── round 2 pins: empty days, zones, edges ─────────────────────────────

	@Test
	void shouldReturnNoSlotsWhenTheOnlyPairIsBusyAllDay() throws Exception {
		// Given — capacity one, busy for the whole of opening hours
		long dealership = fixtureDealership("IT API Avail Busy Day");
		long technician = fixtureTechnician(dealership, "IT API Tech 1", true);
		long bay = fixtureBay(dealership, "IT API Bay 1", true);
		insertAppointment(dealership, technician, bay, "08:00", "18:00", "CONFIRMED");

		// When
		ResultActions result = availability(dealership, oilChange, DAY);

		// Then
		result.andExpect(status().isOk()).andExpect(content().json("""
				{"dealershipId": %d, "serviceTypeId": %d, "date": "2099-01-05", "timeZone": "Europe/London",
				 "durationMinutes": 30, "slots": []}
				""".formatted(dealership, oilChange), JsonCompareMode.STRICT));
	}

	@Test
	void shouldReturnNoSlotsRatherThan422WhenDealershipHasNoActiveBay() throws Exception {
		// Given — a qualified technician, but the only bay is inactive
		long dealership = fixtureDealership("IT API Avail No Bay");
		fixtureTechnician(dealership, "IT API Tech 1", true);
		fixtureBay(dealership, "IT API Bay 1 inactive", false);

		// When
		ResultActions result = availability(dealership, oilChange, DAY);

		// Then
		result.andExpect(status().isOk()).andExpect(jsonPath("$.slots.length()").value(0));
	}

	@Test
	void shouldReturnNoSlotsWhenServiceIsLongerThanOpeningHours() throws Exception {
		// Given — 601 minutes, one more than London's 08:00-18:00
		long serviceType = id("INSERT INTO service_type (code, name, duration_minutes) "
				+ "VALUES ('IT_API_LONG', 'IT API long service', 601) RETURNING id");
		long dealership = fixtureDealership("IT API Avail Long Service");
		long technician = fixtureTechnician(dealership, "IT API Tech 1", true);
		jdbc.update("INSERT INTO technician_skill (technician_id, service_type_id) VALUES (?, ?)", technician,
				serviceType);
		fixtureBay(dealership, "IT API Bay 1", true);

		// When
		ResultActions result = availability(dealership, serviceType, DAY);

		// Then
		result.andExpect(status().isOk())
			.andExpect(jsonPath("$.durationMinutes").value(601))
			.andExpect(jsonPath("$.slots.length()").value(0));
	}

	@Test
	void shouldUseTheLocalDateWhenTheZoneIsFarFromUtc() throws Exception {
		// Given — Tokyo (UTC+9), capacity one, booked 08:00-09:00 local = 2099-01-04T23:00Z to 2099-01-05T00:00Z
		long dealership = fixtureDealership("IT API Avail Tokyo", "Asia/Tokyo");
		long technician = fixtureTechnician(dealership, "IT API Tech 1", true);
		long bay = fixtureBay(dealership, "IT API Bay 1", true);
		insertAppointmentAt(dealership, technician, bay, "2099-01-04T23:00:00Z", "2099-01-05T00:00:00Z", "CONFIRMED");

		// When
		ResultActions result = availability(dealership, oilChange, DAY);

		// Then — the first free slot is 09:00 local; the last starts 17:30 local
		result.andExpect(status().isOk())
			.andExpect(jsonPath("$.timeZone").value("Asia/Tokyo"))
			.andExpect(jsonPath("$.slots.length()").value(35))
			.andExpect(jsonPath("$.slots[0].startTime").value("2099-01-05T00:00:00Z"))
			.andExpect(jsonPath("$.slots[34].startTime").value("2099-01-05T08:30:00Z"));
	}

	@Test
	void shouldBlockSlotsOverlappedByABookingThatStartedOnThePreviousLocalDay() throws Exception {
		// Given — capacity one, busy from 23:00 the day before until 09:00
		long dealership = fixtureDealership("IT API Avail Overnight");
		long technician = fixtureTechnician(dealership, "IT API Tech 1", true);
		long bay = fixtureBay(dealership, "IT API Bay 1", true);
		insertAppointmentAt(dealership, technician, bay, "2099-01-04T23:00:00Z", "2099-01-05T09:00:00Z", "CONFIRMED");

		// When
		ResultActions result = availability(dealership, oilChange, DAY);

		// Then
		result.andExpect(status().isOk())
			.andExpect(jsonPath("$.slots[*].startTime").value(startsUtc("09:00", "17:30")));
	}

	@Test
	void shouldReturn404WhenDealershipIdIsNegative() throws Exception {
		// When
		ResultActions result = availability(-1, oilChange, DAY);

		// Then
		result.andExpectAll(problem(HttpStatus.NOT_FOUND, "NOT_FOUND", "Dealership with id -1 does not exist"));
	}

	@Test
	void shouldReturnTheDealership404WhenDealershipAndServiceTypeAreBothUnknown() throws Exception {
		// When
		ResultActions result = availability(UNKNOWN_ID, UNKNOWN_ID, DAY);

		// Then
		result.andExpectAll(problem(HttpStatus.NOT_FOUND, "NOT_FOUND", "Dealership with id 999999 does not exist"));
	}

	// ── availability agrees with booking ───────────────────────────────────

	@Test
	void shouldBookEveryListedSlotAndRejectEveryUnlistedQuarterHour() throws Exception {
		// Given — capacity one, busy 09:10-10:00 and 14:00-15:00
		long dealership = fixtureDealership("IT API Avail Consistency");
		long technician = fixtureTechnician(dealership, "IT API Tech 1", true);
		long bay = fixtureBay(dealership, "IT API Bay 1", true);
		insertAppointment(dealership, technician, bay, "09:10", "10:00", "CONFIRMED");
		insertAppointment(dealership, technician, bay, "14:00", "15:00", "CONFIRMED");
		List<String> listed = JsonPath.read(availabilityBody(dealership, oilChange, DAY), "$.slots[*].startTime");
		assertThat(listed).isNotEmpty();

		// When / Then — every quarter hour of the day, each by a fresh guest
		int n = 0;
		for (String start : startsUtc("08:00", "17:45")) {
			Guest guest = Guest.newGuest("IT API Consistency Guest", "07400 4000%02d".formatted(n),
					"it-cons %02d".formatted(n));
			n++;
			ResultActions booking = book(dealership, guest, start);
			int status = booking.andReturn().getResponse().getStatus();
			String body = booking.andReturn().getResponse().getContentAsString();
			if (listed.contains(start)) {
				assertThat(status).as("listed %s: %s", start, body).isEqualTo(201);
				String reference = JsonPath.read(body, "$.bookingReference");
				mvc.perform(MockMvcRequestBuilders.post("/api/v1/appointments/" + reference + "/cancel"))
					.andExpect(status().isOk());
			}
			else {
				assertThat(status).as("unlisted %s: %s", start, body).isIn(409, 422);
				assertThat(JsonPath.<String>read(body, "$.code")).as("unlisted %s", start)
					.isIn("NO_CAPACITY", "OUTSIDE_OPENING_HOURS");
			}
		}
		assertThat(count("SELECT count(*) FROM appointment WHERE dealership_id = ? AND status = 'CONFIRMED'",
				dealership)).isEqualTo(2);
	}

	// ── helpers: HTTP ──────────────────────────────────────────────────────

	/** {@code null} omits the query parameter. */
	private ResultActions availability(Object dealership, Object serviceType, String date) throws Exception {
		MockHttpServletRequestBuilder request = get("/api/v1/dealerships/" + dealership + "/availability");
		if (serviceType != null) {
			request.param("serviceTypeId", String.valueOf(serviceType));
		}
		if (date != null) {
			request.param("date", date);
		}
		return perform(request);
	}

	private String availabilityBody(long dealership, long serviceType, String date) throws Exception {
		return availability(dealership, serviceType, date).andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString();
	}

	private ResultActions book(long dealership, Guest guest, String start) throws Exception {
		return perform(MockMvcRequestBuilders.post("/api/v1/appointments")
			.contentType(MediaType.APPLICATION_JSON)
			.content(guest.json(dealership, oilChange, start)));
	}

	/** Every request goes through here, so {@link #problem} can check that nothing was written. */
	private ResultActions perform(RequestBuilder request) throws Exception {
		appointmentsBefore = count("SELECT count(*) FROM appointment");
		customersBefore = count("SELECT count(*) FROM customer");
		vehiclesBefore = count("SELECT count(*) FROM vehicle");
		return mvc.perform(request);
	}

	private static List<Instant> starts(ResultActions result) throws Exception {
		List<String> starts = JsonPath.read(result.andReturn().getResponse().getContentAsString(),
				"$.slots[*].startTime");
		return starts.stream().map(Instant::parse).toList();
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

	/** RFC 9457 problem with the project's {@code code} and an exact detail; no appointment, customer or vehicle row written. */
	private ResultMatcher[] problem(HttpStatus status, String code, String detail) {
		return new ResultMatcher[] {
				status().is(status.value()),
				content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON),
				jsonPath("$.status").value(status.value()),
				jsonPath("$.title").isNotEmpty(),
				jsonPath("$.code").value(code),
				jsonPath("$.detail").value(detail),
				result -> assertNothingWritten() };
	}

	private void assertNothingWritten() {
		assertThat(count("SELECT count(*) FROM appointment")).as("appointment rows").isEqualTo(appointmentsBefore);
		assertThat(count("SELECT count(*) FROM customer")).as("customer rows").isEqualTo(customersBefore);
		assertThat(count("SELECT count(*) FROM vehicle")).as("vehicle rows").isEqualTo(vehiclesBefore);
	}

	// ── helpers: expected slots ────────────────────────────────────────────

	/**
	 * Start times on {@link #DAY} in UTC (= London local in January), every 15 minutes, for each inclusive
	 * {@code from, to} pair, e.g. {@code startsUtc("08:00", "09:30", "11:00", "17:30")}.
	 */
	private static List<String> startsUtc(String... fromToPairs) {
		List<String> starts = new ArrayList<>();
		for (int i = 0; i < fromToPairs.length; i += 2) {
			for (LocalTime t = LocalTime.parse(fromToPairs[i]); !t.isAfter(LocalTime.parse(fromToPairs[i + 1]));
					t = t.plusMinutes(15)) {
				starts.add(DAY + "T" + t + ":00Z");
			}
		}
		return starts;
	}

	/** The {@code slots} array for local starts {@code from..to} (inclusive, every 15 minutes) in {@code zone}. */
	private static String slotsJson(LocalDate date, ZoneId zone, String from, String to, int minutes) {
		List<String> slots = new ArrayList<>();
		for (LocalTime t = LocalTime.parse(from); !t.isAfter(LocalTime.parse(to)); t = t.plusMinutes(15)) {
			Instant start = date.atTime(t).atZone(zone).toInstant();
			slots.add("{\"startTime\": \"%s\", \"endTime\": \"%s\"}".formatted(start, start.plusSeconds(60L * minutes)));
		}
		return slots.stream().collect(Collectors.joining(", ", "[", "]"));
	}

	// ── helpers: database ──────────────────────────────────────────────────

	private void deleteAll() {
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

	/** Europe/London, open 08:00-18:00 like the London seed. */
	private long fixtureDealership(String name) {
		return fixtureDealership(name, "Europe/London");
	}

	/** Open 08:00-18:00 local in {@code zone}. */
	private long fixtureDealership(String name, String zone) {
		return id("INSERT INTO dealership (name, time_zone, country_code, opens_at, closes_at) "
				+ "VALUES (?, ?, 'GB', '08:00', '18:00') RETURNING id", name, zone);
	}

	private long fixtureBay(long dealership, String name, boolean active) {
		return id("INSERT INTO service_bay (dealership_id, name, active) VALUES (?, ?, ?) RETURNING id",
				dealership, name, active);
	}

	/** Qualified for OIL_CHANGE only. */
	private long fixtureTechnician(long dealership, String name, boolean active) {
		long technician = id("INSERT INTO technician (dealership_id, name, active) VALUES (?, ?, ?) RETURNING id",
				dealership, name, active);
		jdbc.update("INSERT INTO technician_skill (technician_id, service_type_id) VALUES (?, ?)", technician, oilChange);
		return technician;
	}

	/** Plain JDBC on {@link #DAY}, UTC times; John's Focus, so the vehicle is irrelevant to the assignment. */
	private void insertAppointment(long dealership, long technician, long bay, String from, String to, String status) {
		insertAppointmentAt(dealership, technician, bay, DAY + "T" + from + ":00Z", DAY + "T" + to + ":00Z", status);
	}

	/** Plain JDBC with full ISO-8601 instants, so a booking can span midnight. */
	private void insertAppointmentAt(long dealership, long technician, long bay, String start, String end,
			String status) {
		jdbc.update("""
				INSERT INTO appointment (dealership_id, customer_id, vehicle_id, service_type_id, technician_id,
				                         service_bay_id, start_time, end_time, status, booking_reference_hash)
				VALUES (?, ?, ?, ?, ?, ?, CAST(? AS timestamptz), CAST(? AS timestamptz), ?,
				        sha256(convert_to(gen_random_uuid()::text, 'UTF8')))
				""", dealership, john, focus, oilChange, technician, bay, start, end, status);
	}

	private long count(String sql, Object... args) {
		return jdbc.queryForObject(sql, Long.class, args);
	}

	private long id(String sql, Object... args) {
		return jdbc.queryForObject(sql, Long.class, args);
	}

}

package com.keyloop.scheduler.booking;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;

import javax.sql.DataSource;

import com.jayway.jsonpath.JsonPath;
import com.keyloop.scheduler.TestcontainersConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Phase 4 (rule 3): parallel {@code POST /api/v1/appointments} requests for the same slot, released together.
 * <p>
 * Real HTTP on a random port, so every request runs on its own Tomcat thread in its own transaction; MockMvc
 * would not give that guarantee. Twenty requests against Hikari's default pool of 10 connections is
 * deliberate: at most 10 transactions are open at once and the rest queue for a connection, but they still
 * race each other for the same slot, which is what the test needs.
 * <p>
 * Every scenario uses its own {@code IT API} dealerships, technicians, bays, customers and vehicles, so the
 * capacity is exact and independent of the seed. Except in the same-vehicle and first-time-guest scenarios, each
 * request books a different vehicle so the vehicle rule cannot interfere. Requests carry the guest-booking body
 * (Phase 5): the guest's phone and plate. Not {@code @Transactional}: the rows are written by the server's
 * threads, so they are deleted around every test instead.
 * <p>
 * A {@code 23P01} raised by the database must give the same 409 {@code code} and {@code detail} as the
 * service's own pre-check, so the exact counts below hold whichever path caught the race.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class ConcurrentBookingIT {

	private static final int REQUESTS = 20;
	private static final String DAY = "2099-01-05"; // a Monday in GMT
	private static final LocalTime NINE = LocalTime.of(9, 0);
	private static final int OIL_CHANGE_MINUTES = 30;
	/** London is on GMT in January, so these UTC times are also the local times in the detail. */
	private static final String NO_CAPACITY_DETAIL =
			"No qualified technician and service bay are both free from %s to %s (Europe/London) on " + DAY
					+ " at dealership %d";

	/** A first-time guest, as typed (national phone, plate in lower case with a hyphen and a space) and as stored. */
	private static final String NEW_PHONE = "07400 200001";
	private static final String NEW_PHONE_E164 = "+447400200001";
	private static final String NEW_PLATE = "it-race 1";
	private static final String NEW_PLATE_NORMALISED = "ITRACE1";
	private static final String RACE_VIN = "1HGCM82633A004352";

	private static final HttpClient HTTP = HttpClient.newBuilder()
		.version(HttpClient.Version.HTTP_1_1)
		.connectTimeout(Duration.ofSeconds(10))
		.build();

	@LocalServerPort
	int port;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	DataSource dataSource;

	long oilChange; // 30 minutes

	@BeforeEach
	void setUp() {
		deleteAppointmentsAndFixtures();
		oilChange = id("SELECT id FROM service_type WHERE code = 'OIL_CHANGE'");
	}

	@AfterEach
	void tearDown() {
		deleteAppointmentsAndFixtures();
	}

	@RepeatedTest(5)
	void shouldConfirmExactlyOneBookingWhenTwentyRequestsRaceForCapacityOne() throws Exception {
		// Given — one qualified technician and one bay
		long dealership = fixtureDealership("IT API Race Capacity One");
		long bay = fixtureBay(dealership, "IT API Bay 1");
		long technician = fixtureTechnician(dealership, "IT API Tech 1");
		List<Booking> bookings = new ArrayList<>();
		for (int i = 0; i < REQUESTS; i++) {
			bookings.add(newCustomerBooking(dealership, i));
		}

		// When
		List<Outcome> outcomes = race(bookings);

		// Then — exactly one winner, everyone else a clean 409 NO_CAPACITY, no 500
		assertThat(statusCounts(outcomes)).containsExactlyInAnyOrderEntriesOf(Map.of(201, 1L, 409, 19L));
		assertConflicts(outcomes, "NO_CAPACITY", ConcurrentBookingIT::noCapacityDetail);
		assertThat(confirmedRows(dealership)).containsExactly(Map.of("technician_id", technician, "service_bay_id", bay));
	}

	@RepeatedTest(5)
	void shouldConfirmExactlyTwoBookingsOnDistinctResourcesWhenTwentyRequestsRaceForCapacityTwo() throws Exception {
		// Given — two qualified technicians and two bays
		long dealership = fixtureDealership("IT API Race Capacity Two");
		long bay1 = fixtureBay(dealership, "IT API Bay 1");
		long bay2 = fixtureBay(dealership, "IT API Bay 2");
		long technician1 = fixtureTechnician(dealership, "IT API Tech 1");
		long technician2 = fixtureTechnician(dealership, "IT API Tech 2");
		List<Booking> bookings = new ArrayList<>();
		for (int i = 0; i < REQUESTS; i++) {
			bookings.add(newCustomerBooking(dealership, i));
		}

		// When
		List<Outcome> outcomes = race(bookings);

		// Then — both pairs used, no technician or bay twice
		assertThat(statusCounts(outcomes)).containsExactlyInAnyOrderEntriesOf(Map.of(201, 2L, 409, 18L));
		assertConflicts(outcomes, "NO_CAPACITY", ConcurrentBookingIT::noCapacityDetail);
		List<Map<String, Object>> rows = confirmedRows(dealership);
		assertThat(rows).extracting(row -> row.get("technician_id"))
			.containsExactlyInAnyOrder(technician1, technician2);
		assertThat(rows).extracting(row -> row.get("service_bay_id")).containsExactlyInAnyOrder(bay1, bay2);
	}

	@RepeatedTest(5)
	void shouldConfirmExactlyOneBookingWhenSameVehicleRacesAtTwoDealerships() throws Exception {
		// Given — two dealerships with a free slot each; the dealership lock cannot serialise across them,
		// only the vehicle exclusion constraint can
		long first = fixtureDealership("IT API Race Vehicle A");
		fixtureBay(first, "IT API Bay A");
		fixtureTechnician(first, "IT API Tech A");
		long second = fixtureDealership("IT API Race Vehicle B");
		fixtureBay(second, "IT API Bay B");
		fixtureTechnician(second, "IT API Tech B");
		Booking fixture = newCustomerBooking(first, 0);
		long vehicle = vehicleId(fixture.plate());
		List<Booking> bookings = new ArrayList<>();
		for (int i = 0; i < REQUESTS; i++) {
			bookings.add(new Booking(i % 2 == 0 ? first : second, fixture.phone(), fixture.plate()));
		}

		// When
		List<Outcome> outcomes = race(bookings);

		// Then
		assertThat(statusCounts(outcomes)).containsExactlyInAnyOrderEntriesOf(Map.of(201, 1L, 409, 19L));
		assertConflicts(outcomes, "VEHICLE_ALREADY_BOOKED", ConcurrentBookingIT::alreadyBookedDetail);
		assertThat(id("SELECT count(*) FROM appointment WHERE vehicle_id = ? AND status = 'CONFIRMED'", vehicle))
			.isEqualTo(1);
	}

	// ── first-time guests racing (Phase 5) ─────────────────────────────────
	// Requests at ONE dealership are serialised by its lock before the customer and vehicle are looked up, so only
	// requests at different dealerships race on the unique phone and plate. Each race therefore alternates between
	// two dealerships.

	@RepeatedTest(5)
	void shouldCreateOneCustomerAndOneVehicleWhenFirstTimeBookingsWithSamePhoneAndPlateRaceAtDifferentTimes()
			throws Exception {
		// Given — a phone and plate nobody has; twenty non-overlapping 30-minute slots from 08:00 to 18:00,
		// alternating between two dealerships with one technician and one bay each
		long first = fixtureDealership("IT API Race Guest A");
		fixtureBay(first, "IT API Bay A");
		fixtureTechnician(first, "IT API Tech A");
		long second = fixtureDealership("IT API Race Guest B");
		fixtureBay(second, "IT API Bay B");
		fixtureTechnician(second, "IT API Tech B");
		LocalTime eight = LocalTime.of(8, 0);
		List<Booking> bookings = new ArrayList<>();
		for (int i = 0; i < REQUESTS; i++) {
			bookings.add(new Booking(i % 2 == 0 ? first : second, NEW_PHONE, NEW_PLATE, eight.plusMinutes(30L * i)));
		}

		// When
		List<Outcome> outcomes = race(bookings);

		// Then — every booking confirmed, all on the one customer and the one vehicle; no unique violation leaked
		assertThat(statusCounts(outcomes)).containsExactlyInAnyOrderEntriesOf(Map.of(201, (long) REQUESTS));
		assertThat(id("SELECT count(*) FROM customer WHERE phone = ?", NEW_PHONE_E164)).isEqualTo(1);
		assertThat(id("SELECT count(*) FROM vehicle WHERE registration = ?", NEW_PLATE_NORMALISED)).isEqualTo(1);
		long customer = customerId(NEW_PHONE_E164);
		long vehicle = vehicleId(NEW_PLATE_NORMALISED);
		assertThat(id("SELECT customer_id FROM vehicle WHERE id = ?", vehicle)).isEqualTo(customer);
		assertThat(id("SELECT count(*) FROM appointment WHERE customer_id = ? AND vehicle_id = ? AND status = 'CONFIRMED'",
				customer, vehicle)).isEqualTo(REQUESTS);
	}

	@RepeatedTest(5)
	void shouldConfirmExactlyOneBookingWhenFirstTimeBookingsWithSamePhoneAndPlateRaceForTheSameTime()
			throws Exception {
		// Given — a phone and plate nobody has; both dealerships have a free slot at 09:00
		long first = fixtureDealership("IT API Race Guest A");
		fixtureBay(first, "IT API Bay A");
		fixtureTechnician(first, "IT API Tech A");
		long second = fixtureDealership("IT API Race Guest B");
		fixtureBay(second, "IT API Bay B");
		fixtureTechnician(second, "IT API Tech B");
		List<Booking> bookings = new ArrayList<>();
		for (int i = 0; i < REQUESTS; i++) {
			bookings.add(new Booking(i % 2 == 0 ? first : second, NEW_PHONE, NEW_PLATE));
		}

		// When
		List<Outcome> outcomes = race(bookings);

		// Then — one winner; every loser is told its vehicle is booked, never a 500 from a unique violation
		assertThat(statusCounts(outcomes)).containsExactlyInAnyOrderEntriesOf(Map.of(201, 1L, 409, 19L));
		assertConflicts(outcomes, "VEHICLE_ALREADY_BOOKED", ConcurrentBookingIT::alreadyBookedDetail);
		assertThat(id("SELECT count(*) FROM customer WHERE phone = ?", NEW_PHONE_E164)).isEqualTo(1);
		assertThat(id("SELECT count(*) FROM vehicle WHERE registration = ?", NEW_PLATE_NORMALISED)).isEqualTo(1);
		assertThat(id("SELECT count(*) FROM appointment WHERE vehicle_id = ?", vehicleId(NEW_PLATE_NORMALISED)))
			.isEqualTo(1);
	}

	@RepeatedTest(5)
	void shouldConfirmOneBookingPerDealershipWhenTwoDealershipsAreRacedTogether() throws Exception {
		// Given — two dealerships with capacity 1 each
		long first = fixtureDealership("IT API Race Parallel A");
		long firstBay = fixtureBay(first, "IT API Bay A");
		long firstTechnician = fixtureTechnician(first, "IT API Tech A");
		long second = fixtureDealership("IT API Race Parallel B");
		long secondBay = fixtureBay(second, "IT API Bay B");
		long secondTechnician = fixtureTechnician(second, "IT API Tech B");
		List<Booking> bookings = new ArrayList<>();
		for (int i = 0; i < REQUESTS; i++) {
			bookings.add(newCustomerBooking(i % 2 == 0 ? first : second, i));
		}

		// When
		List<Outcome> outcomes = race(bookings);

		// Then — one winner per dealership; a lock on one dealership never costs the other its booking
		assertThat(statusCounts(outcomes)).containsExactlyInAnyOrderEntriesOf(Map.of(201, 2L, 409, 18L));
		assertThat(outcomes).filteredOn(outcome -> outcome.status() == 201)
			.extracting(outcome -> outcome.booking().dealership())
			.containsExactlyInAnyOrder(first, second);
		assertConflicts(outcomes, "NO_CAPACITY", ConcurrentBookingIT::noCapacityDetail);
		assertThat(confirmedRows(first))
			.containsExactly(Map.of("technician_id", firstTechnician, "service_bay_id", firstBay));
		assertThat(confirmedRows(second))
			.containsExactly(Map.of("technician_id", secondTechnician, "service_bay_id", secondBay));
	}

	@RepeatedTest(5)
	void shouldConfirmExactlyOneBookingWhenThirtyRequestsRaceForPartiallyOverlappingSlots() throws Exception {
		// Given — capacity 1; 09:00-09:30, 09:10-09:40 and 09:20-09:50 pairwise overlap, so only one can win
		long dealership = fixtureDealership("IT API Race Partial Overlap");
		long bay = fixtureBay(dealership, "IT API Bay 1");
		long technician = fixtureTechnician(dealership, "IT API Tech 1");
		List<LocalTime> starts = List.of(NINE, NINE.plusMinutes(10), NINE.plusMinutes(20));
		List<Booking> bookings = new ArrayList<>();
		for (int i = 0; i < 30; i++) {
			bookings.add(newCustomerBooking(dealership, i, starts.get(i % 3)));
		}

		// When
		List<Outcome> outcomes = race(bookings);

		// Then — each 409 names the interval its own request asked for
		assertThat(statusCounts(outcomes)).containsExactlyInAnyOrderEntriesOf(Map.of(201, 1L, 409, 29L));
		assertConflicts(outcomes, "NO_CAPACITY", ConcurrentBookingIT::noCapacityDetail);
		assertThat(confirmedRows(dealership)).containsExactly(Map.of("technician_id", technician, "service_bay_id", bay));
	}

	@RepeatedTest(5)
	void shouldConfirmOneBookingPerSlotWhenTwentyRequestsRaceForBackToBackSlots() throws Exception {
		// Given — capacity 1; 09:00-09:30 and 09:30-10:00 touch but do not overlap ([) intervals)
		long dealership = fixtureDealership("IT API Race Back To Back");
		long bay = fixtureBay(dealership, "IT API Bay 1");
		long technician = fixtureTechnician(dealership, "IT API Tech 1");
		LocalTime nineThirty = NINE.plusMinutes(30);
		List<Booking> bookings = new ArrayList<>();
		for (int i = 0; i < REQUESTS; i++) {
			bookings.add(newCustomerBooking(dealership, i, i % 2 == 0 ? NINE : nineThirty));
		}

		// When
		List<Outcome> outcomes = race(bookings);

		// Then — one winner per slot, both on the only technician and bay
		assertThat(statusCounts(outcomes)).containsExactlyInAnyOrderEntriesOf(Map.of(201, 2L, 409, 18L));
		assertThat(outcomes).filteredOn(outcome -> outcome.status() == 201)
			.extracting(outcome -> outcome.booking().start())
			.containsExactlyInAnyOrder(NINE, nineThirty);
		assertConflicts(outcomes, "NO_CAPACITY", ConcurrentBookingIT::noCapacityDetail);
		Map<String, Object> onlyPair = Map.of("technician_id", technician, "service_bay_id", bay);
		assertThat(confirmedRows(dealership)).containsExactly(onlyPair, onlyPair);
	}

	@RepeatedTest(5)
	void shouldGiveTheNewPlateToExactlyOneOfManyNewCustomersRacingForIt() throws Exception {
		// Given — one new plate, twenty different new phones, alternating between two dealerships
		long first = fixtureDealership("IT API Race Guest A");
		fixtureBay(first, "IT API Bay A");
		fixtureTechnician(first, "IT API Tech A");
		long second = fixtureDealership("IT API Race Guest B");
		fixtureBay(second, "IT API Bay B");
		fixtureTechnician(second, "IT API Tech B");
		List<Booking> bookings = new ArrayList<>();
		for (int i = 0; i < REQUESTS; i++) {
			bookings.add(new Booking(i % 2 == 0 ? first : second, "+4474003%05d".formatted(i), "it-race 2"));
		}

		// When
		List<Outcome> outcomes = race(bookings);

		// Then — one owner; everyone else is told the plate is someone else's; the losers' customers rolled back
		assertThat(statusCounts(outcomes)).containsExactlyInAnyOrderEntriesOf(Map.of(201, 1L, 422, 19L));
		assertRejections(outcomes, 422, "VEHICLE_NOT_OWNED_BY_CUSTOMER", booking -> "Vehicle ITRACE2 is registered "
				+ "to another customer. Ownership changes are made by the dealership, not through online booking.");
		assertThat(id("SELECT count(*) FROM vehicle WHERE registration = 'ITRACE2'")).isEqualTo(1);
		assertThat(jdbc.queryForList("SELECT id FROM customer WHERE phone LIKE '+4474003%'", Long.class))
			.containsExactly(id("SELECT customer_id FROM vehicle WHERE registration = 'ITRACE2'"));
	}

	@RepeatedTest(5)
	void shouldRegisterTheNewVinOnExactlyOneOfManyNewPlatesRacingForIt() throws Exception {
		// Given — twenty new guests with different phones and plates, all with the same new VIN
		long first = fixtureDealership("IT API Race Guest A");
		fixtureBay(first, "IT API Bay A");
		fixtureTechnician(first, "IT API Tech A");
		long second = fixtureDealership("IT API Race Guest B");
		fixtureBay(second, "IT API Bay B");
		fixtureTechnician(second, "IT API Tech B");
		List<Booking> bookings = new ArrayList<>();
		for (int i = 0; i < REQUESTS; i++) {
			bookings.add(new Booking(i % 2 == 0 ? first : second, "+4474004%05d".formatted(i),
					"ITVIN%02d".formatted(i), NINE, RACE_VIN));
		}

		// When
		List<Outcome> outcomes = race(bookings);

		// Then
		assertThat(statusCounts(outcomes)).containsExactlyInAnyOrderEntriesOf(Map.of(201, 1L, 422, 19L));
		assertRejections(outcomes, 422, "VIN_ALREADY_REGISTERED",
				booking -> "VIN " + RACE_VIN + " is already registered to another vehicle");
		assertThat(id("SELECT count(*) FROM vehicle WHERE vin = ?", RACE_VIN)).isEqualTo(1);
		assertThat(id("SELECT count(*) FROM vehicle WHERE registration LIKE 'ITVIN%'")).isEqualTo(1);
		assertThat(id("SELECT count(*) FROM customer WHERE phone LIKE '+4474004%'")).isEqualTo(1);
	}

	@RepeatedTest(5)
	void shouldCreateOneCustomerWithManyVehiclesWhenOneNewGuestBooksManyNewPlatesAtOnce() throws Exception {
		// Given — one new phone, twenty new plates, non-overlapping slots from 08:00, two dealerships
		long first = fixtureDealership("IT API Race Guest A");
		fixtureBay(first, "IT API Bay A");
		fixtureTechnician(first, "IT API Tech A");
		long second = fixtureDealership("IT API Race Guest B");
		fixtureBay(second, "IT API Bay B");
		fixtureTechnician(second, "IT API Tech B");
		LocalTime eight = LocalTime.of(8, 0);
		List<Booking> bookings = new ArrayList<>();
		for (int i = 0; i < REQUESTS; i++) {
			bookings.add(new Booking(i % 2 == 0 ? first : second, "07400 500001", "it-multi %02d".formatted(i),
					eight.plusMinutes(30L * i)));
		}

		// When
		List<Outcome> outcomes = race(bookings);

		// Then
		assertThat(statusCounts(outcomes)).containsExactlyInAnyOrderEntriesOf(Map.of(201, (long) REQUESTS));
		assertThat(id("SELECT count(*) FROM customer WHERE phone = '+447400500001'")).isEqualTo(1);
		assertThat(id("SELECT count(*) FROM vehicle WHERE customer_id = ?", customerId("+447400500001")))
			.isEqualTo(REQUESTS);
	}

	// ── cancel races (Phase 6) ─────────────────────────────────────────────

	@RepeatedTest(5)
	void shouldCancelExactlyOnceWhenTwentyCancelsOfOneReferenceRace() throws Exception {
		// Given — one confirmed appointment
		long dealership = fixtureDealership("IT API Race Cancel Twice");
		fixtureBay(dealership, "IT API Bay 1");
		fixtureTechnician(dealership, "IT API Tech 1");
		Booking booked = newCustomerBooking(dealership, 0);
		String reference = bookCreated(booked);
		List<Callable<Outcome>> cancels = new ArrayList<>();
		for (int i = 0; i < REQUESTS; i++) {
			cancels.add(() -> cancel(booked, reference));
		}

		// When
		List<Outcome> outcomes = raceAll(cancels);

		// Then — one 200, every other cancel a clean 409 INVALID_STATE, no 500; the row is CANCELLED
		assertThat(statusCounts(outcomes)).containsExactlyInAnyOrderEntriesOf(Map.of(200, 1L, 409, 19L));
		assertRejections(outcomes, 409, "INVALID_STATE", ignored -> "This appointment is already CANCELLED");
		assertThat(statusOf(reference)).isEqualTo("CANCELLED");
		assertThat(id("SELECT count(*) FROM appointment")).isEqualTo(1);
	}

	@RepeatedTest(5)
	void shouldNeverDoubleBookFreedResourcesWhenCancelRacesTwentyBookingsForTheSlot() throws Exception {
		// Given — capacity one, already taken at 09:00; twenty new guests want the same slot
		long dealership = fixtureDealership("IT API Race Cancel Rebook");
		fixtureBay(dealership, "IT API Bay 1");
		fixtureTechnician(dealership, "IT API Tech 1");
		Booking booked = newCustomerBooking(dealership, 0);
		String reference = bookCreated(booked);
		List<Callable<Outcome>> requests = new ArrayList<>();
		for (int i = 1; i <= REQUESTS; i++) {
			Booking booking = newCustomerBooking(dealership, i);
			requests.add(() -> send(booking));
		}
		requests.add(() -> cancel(booked, reference)); // last, so outcomes.get(REQUESTS) is the cancel

		// When — the cancel and the bookings are released together
		List<Outcome> outcomes = raceAll(requests);

		// Then — the cancel succeeds whatever the interleaving
		Outcome cancelled = outcomes.get(REQUESTS);
		assertThat(cancelled.status()).as(cancelled.body()).isEqualTo(200);
		assertThat(statusOf(reference)).isEqualTo("CANCELLED");

		// Then — every booking is a 201 or a clean 409 NO_CAPACITY, never a 500
		List<Outcome> bookings = outcomes.subList(0, REQUESTS);
		assertThat(bookings).allSatisfy(outcome -> assertThat(outcome.status()).as(outcome.body()).isIn(201, 409));
		assertConflicts(bookings, "NO_CAPACITY", ConcurrentBookingIT::noCapacityDetail);

		// Then — at most one new confirmed appointment took the freed pair, and the DB agrees with the 201s
		long created = statusCounts(bookings).getOrDefault(201, 0L);
		assertThat(created).isLessThanOrEqualTo(1);
		assertThat(confirmedRows(dealership)).hasSize((int) created);
		assertThat(overlappingConfirmedPairs()).as("confirmed appointments sharing a technician or bay").isZero();

		// Then — if every booking lost to the not-yet-committed cancel, the slot is free now
		if (created == 0) {
			Outcome fresh = send(newCustomerBooking(dealership, REQUESTS + 1));
			assertThat(fresh.status()).as("fresh booking after the race: %s", fresh.body()).isEqualTo(201);
		}
		assertThat(confirmedRows(dealership)).as("confirmed appointments on the freed pair").hasSize(1);
		assertThat(overlappingConfirmedPairs()).isZero();
	}

	// ── deterministic lock tests ───────────────────────────────────────────
	// A race cannot prove the locks are needed: without them the 23P01 backstop returns the same 409. These
	// tests hold the row lock from a plain JDBC transaction instead. The holder uses FOR NO KEY UPDATE: it
	// conflicts with the service's PESSIMISTIC_WRITE but not with the FOR KEY SHARE taken by the appointment
	// insert's foreign-key checks, so only the service's own lock can make the booking wait.

	@Test
	void shouldAssignSecondPairWhenBookingWaitsOnDealershipLock() throws Exception {
		// Given — capacity 2; a concurrent transaction holds the dealership lock and has taken (t1, b1) at
		// 09:00 without committing
		long dealership = fixtureDealership("IT API Lock Dealership");
		long bay1 = fixtureBay(dealership, "IT API Bay 1");
		long bay2 = fixtureBay(dealership, "IT API Bay 2");
		long technician1 = fixtureTechnician(dealership, "IT API Tech 1");
		long technician2 = fixtureTechnician(dealership, "IT API Tech 2");
		Booking held = newCustomerBooking(dealership, 0);
		Booking booking = newCustomerBooking(dealership, 1);
		try (Connection holder = dataSource.getConnection()) {
			holder.setAutoCommit(false);
			try {
				int holderPid = lockRow(holder, "dealership", dealership);
				try (Statement insert = holder.createStatement()) {
					insert.executeUpdate("""
							INSERT INTO appointment (dealership_id, customer_id, vehicle_id, service_type_id,
							                         technician_id, service_bay_id, start_time, end_time, status,
							                         booking_reference_hash)
							VALUES (%d, %d, %d, %d, %d, %d, '%s', '%s', 'CONFIRMED',
							        sha256(convert_to(gen_random_uuid()::text, 'UTF8')))
							""".formatted(dealership, customerId(held.phone()), vehicleId(held.plate()), oilChange,
							technician1, bay1, startTime(held), DAY + "T09:30:00Z"));
				}

				// When — the booking must queue behind the holder, then see its committed row
				CompletableFuture<Outcome> response = sendAsync(booking);
				assertThat(awaitBlockedBy(holderPid, response)).as("booking waits on the dealership lock").isTrue();
				holder.commit();

				// Then — the lock made it read (t1, b1) as taken, so it got the second pair (rows in id order)
				Outcome outcome = response.get(30, TimeUnit.SECONDS);
				assertThat(outcome.status()).as(outcome.body()).isEqualTo(201);
				assertThat(confirmedRows(dealership)).containsExactly(
						Map.of("technician_id", technician1, "service_bay_id", bay1),
						Map.of("technician_id", technician2, "service_bay_id", bay2));
			}
			finally {
				holder.rollback(); // no-op after commit; releases the lock if an assertion failed first
			}
		}
	}

	@Test
	void shouldWaitForVehicleLockBeforeBooking() throws Exception {
		// Given — a concurrent transaction holds the vehicle's row lock
		long dealership = fixtureDealership("IT API Lock Vehicle");
		fixtureBay(dealership, "IT API Bay 1");
		fixtureTechnician(dealership, "IT API Tech 1");
		Booking booking = newCustomerBooking(dealership, 0);
		try (Connection holder = dataSource.getConnection()) {
			holder.setAutoCommit(false);
			try {
				int holderPid = lockRow(holder, "vehicle", vehicleId(booking.plate()));

				// When
				CompletableFuture<Outcome> response = sendAsync(booking);

				// Then — it waits for the holder, and books once the lock is released
				assertThat(awaitBlockedBy(holderPid, response)).as("booking waits on the vehicle lock").isTrue();
				assertThat(response).isNotDone();
				holder.commit();
				Outcome outcome = response.get(30, TimeUnit.SECONDS);
				assertThat(outcome.status()).as(outcome.body()).isEqualTo(201);
				assertThat(JsonPath.<String>read(outcome.body(), "$.vehicle.registration")).isEqualTo(booking.plate());
			}
			finally {
				holder.rollback();
			}
		}
	}

	// ── cancel and the locks (Phase 6, round 2) ────────────────────────────

	@Test
	void shouldCancelWithoutWaitingForTheBookingLocksOnDealershipAndVehicle() throws Exception {
		// Given — a confirmed appointment; a concurrent booking transaction holds its dealership and vehicle rows
		long dealership = fixtureDealership("IT API Lock Cancel Free");
		fixtureBay(dealership, "IT API Bay 1");
		fixtureTechnician(dealership, "IT API Tech 1");
		Booking booked = newCustomerBooking(dealership, 0);
		String reference = bookCreated(booked);
		try (Connection holder = dataSource.getConnection()) {
			holder.setAutoCommit(false);
			try {
				lockRow(holder, "dealership", dealership);
				lockRow(holder, "vehicle", vehicleId(booked.plate()));

				// When
				Outcome outcome = cancelAsync(booked, reference).get(5, TimeUnit.SECONDS);

				// Then — answered while the holder still holds both locks
				assertThat(outcome.status()).as(outcome.body()).isEqualTo(200);
				assertThat(JsonPath.<String>read(outcome.body(), "$.status")).isEqualTo("CANCELLED");
			}
			finally {
				holder.rollback();
			}
		}
		assertThat(statusOf(reference)).isEqualTo("CANCELLED");
	}

	@Test
	void shouldSerialiseACancelBehindAnUncommittedCancelOfTheSameAppointment() throws Exception {
		// Given — a concurrent transaction has cancelled the appointment but not committed
		long dealership = fixtureDealership("IT API Lock Cancel Twice");
		fixtureBay(dealership, "IT API Bay 1");
		fixtureTechnician(dealership, "IT API Tech 1");
		Booking booked = newCustomerBooking(dealership, 0);
		String reference = bookCreated(booked);
		try (Connection holder = dataSource.getConnection()) {
			holder.setAutoCommit(false);
			try {
				int holderPid = cancelUncommitted(holder, reference);

				// When
				CompletableFuture<Outcome> response = cancelAsync(booked, reference);

				// Then — it waits on the row, then sees the committed CANCELLED
				assertThat(awaitBlockedBy(holderPid, response)).as("cancel waits on the appointment row").isTrue();
				holder.commit();
				Outcome outcome = response.get(30, TimeUnit.SECONDS);
				assertThat(outcome.status()).as(outcome.body()).isEqualTo(409);
				assertThat(JsonPath.<String>read(outcome.body(), "$.code")).isEqualTo("INVALID_STATE");
				assertThat(JsonPath.<String>read(outcome.body(), "$.detail"))
					.isEqualTo("This appointment is already CANCELLED");
			}
			finally {
				holder.rollback();
			}
		}
		assertThat(id("SELECT version FROM appointment WHERE " + Guest.BY_REFERENCE, reference))
			.as("only the holder's update").isEqualTo(1);
	}

	@Test
	void shouldRejectBookingWithoutWaitingWhenTheOccupyingAppointmentIsCancelledButNotCommitted() throws Exception {
		// Given — capacity one, full at 09:00; a concurrent transaction has cancelled the occupant, uncommitted
		long dealership = fixtureDealership("IT API Lock Cancel Uncommitted");
		fixtureBay(dealership, "IT API Bay 1");
		fixtureTechnician(dealership, "IT API Tech 1");
		Booking occupant = newCustomerBooking(dealership, 0);
		String reference = bookCreated(occupant);
		Booking booking = newCustomerBooking(dealership, 1);
		try (Connection holder = dataSource.getConnection()) {
			holder.setAutoCommit(false);
			try {
				cancelUncommitted(holder, reference);

				// When
				Outcome outcome = sendAsync(booking).get(5, TimeUnit.SECONDS);

				// Then — READ COMMITTED: the booking still sees the committed CONFIRMED row and does not block on it
				assertThat(outcome.status()).as(outcome.body()).isEqualTo(409);
				assertThat(JsonPath.<String>read(outcome.body(), "$.code")).isEqualTo("NO_CAPACITY");
				assertThat(JsonPath.<String>read(outcome.body(), "$.detail")).isEqualTo(noCapacityDetail(booking));
			}
			finally {
				holder.rollback();
			}
		}
		assertThat(statusOf(reference)).isEqualTo("CONFIRMED");
		assertThat(confirmedRows(dealership)).hasSize(1);
	}

	// ── race harness ───────────────────────────────────────────────────────

	/** One OIL_CHANGE starting at {@code start} (UTC) on {@link #DAY} for a guest's phone and plate, sent by one thread. */
	private record Booking(long dealership, String phone, String plate, LocalTime start, String vin) {

		Booking(long dealership, String phone, String plate, LocalTime start) {
			this(dealership, phone, plate, start, null);
		}

		Booking(long dealership, String phone, String plate) {
			this(dealership, phone, plate, NINE);
		}

	}

	private record Outcome(Booking booking, int status, String body) {
	}

	/**
	 * Sends every booking from its own thread. Each thread reports ready and then blocks on the start
	 * latch, so all requests are released at the same instant.
	 */
	private List<Outcome> race(List<Booking> bookings) throws Exception {
		return raceAll(bookings.stream().<Callable<Outcome>>map(booking -> () -> send(booking)).toList());
	}

	/** Same latch release for any mix of requests (bookings and cancels); outcomes in the order of {@code requests}. */
	private List<Outcome> raceAll(List<Callable<Outcome>> requests) throws Exception {
		CountDownLatch ready = new CountDownLatch(requests.size());
		CountDownLatch start = new CountDownLatch(1);
		ExecutorService executor = Executors.newFixedThreadPool(requests.size());
		try {
			List<Future<Outcome>> futures = new ArrayList<>();
			for (Callable<Outcome> request : requests) {
				futures.add(executor.submit(() -> {
					ready.countDown();
					start.await();
					return request.call();
				}));
			}
			assertThat(ready.await(10, TimeUnit.SECONDS)).as("all threads ready").isTrue();
			start.countDown();
			List<Outcome> outcomes = new ArrayList<>();
			for (Future<Outcome> future : futures) {
				outcomes.add(future.get(60, TimeUnit.SECONDS));
			}
			return outcomes;
		}
		finally {
			executor.shutdownNow();
		}
	}

	private Outcome send(Booking booking) throws Exception {
		return sendAsync(booking).get(60, TimeUnit.SECONDS);
	}

	private CompletableFuture<Outcome> sendAsync(Booking booking) {
		String json = Guest.newGuest("IT API Race Guest", booking.phone(), booking.plate())
			.withVin(booking.vin())
			.json(booking.dealership(), oilChange, startTime(booking));
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/appointments"))
			.timeout(Duration.ofSeconds(60))
			.header("Content-Type", "application/json")
			.POST(HttpRequest.BodyPublishers.ofString(json))
			.build();
		return HTTP.sendAsync(request, HttpResponse.BodyHandlers.ofString())
			.thenApply(response -> new Outcome(booking, response.statusCode(), response.body()));
	}

	/** {@code POST /appointments/{reference}/cancel}, no body; the outcome carries the booking that was cancelled. */
	private Outcome cancel(Booking booked, String reference) throws Exception {
		return cancelAsync(booked, reference).get(60, TimeUnit.SECONDS);
	}

	private CompletableFuture<Outcome> cancelAsync(Booking booked, String reference) {
		HttpRequest request = HttpRequest
			.newBuilder(URI.create("http://localhost:" + port + "/api/v1/appointments/" + reference + "/cancel"))
			.timeout(Duration.ofSeconds(60))
			.POST(HttpRequest.BodyPublishers.noBody())
			.build();
		return HTTP.sendAsync(request, HttpResponse.BodyHandlers.ofString())
			.thenApply(response -> new Outcome(booked, response.statusCode(), response.body()));
	}

	/** In {@code holder}'s open transaction, cancels the appointment like a concurrent request; returns its pid. */
	private static int cancelUncommitted(Connection holder, String reference) throws Exception {
		try (PreparedStatement update = holder.prepareStatement(
				"UPDATE appointment SET status = 'CANCELLED', version = version + 1 WHERE " + Guest.BY_REFERENCE)) {
			update.setString(1, reference);
			assertThat(update.executeUpdate()).isEqualTo(1);
		}
		try (Statement statement = holder.createStatement(); ResultSet pid = statement.executeQuery("SELECT pg_backend_pid()")) {
			pid.next();
			return pid.getInt(1);
		}
	}

	/** Books sequentially, expects 201 and returns the booking reference. */
	private String bookCreated(Booking booking) throws Exception {
		Outcome outcome = send(booking);
		assertThat(outcome.status()).as(outcome.body()).isEqualTo(201);
		return JsonPath.read(outcome.body(), "$.bookingReference");
	}

	private String statusOf(String reference) {
		return jdbc.queryForObject("SELECT status FROM appointment WHERE " + Guest.BY_REFERENCE, String.class,
				reference);
	}

	/** Pairs of CONFIRMED appointments that share a technician or a bay and overlap in time. */
	private long overlappingConfirmedPairs() {
		return id("""
				SELECT count(*) FROM appointment a JOIN appointment b ON a.id < b.id
				WHERE a.status = 'CONFIRMED' AND b.status = 'CONFIRMED'
				  AND (a.technician_id = b.technician_id OR a.service_bay_id = b.service_bay_id)
				  AND tstzrange(a.start_time, a.end_time, '[)') && tstzrange(b.start_time, b.end_time, '[)')
				""");
	}

	private static String startTime(Booking booking) {
		return DAY + "T" + booking.start() + ":00Z";
	}

	/** The NO_CAPACITY detail for the booking's own interval and dealership. */
	private static String noCapacityDetail(Booking booking) {
		return NO_CAPACITY_DETAIL.formatted(booking.start(), booking.start().plusMinutes(OIL_CHANGE_MINUTES),
				booking.dealership());
	}

	/** The VEHICLE_ALREADY_BOOKED detail, naming the booking's plate as normalised. */
	private static String alreadyBookedDetail(Booking booking) {
		return "Vehicle %s already has a confirmed appointment overlapping the requested time"
			.formatted(booking.plate().toUpperCase().replaceAll("[ -]", ""));
	}

	/** Takes the row lock in {@code holder}'s open transaction and returns its backend pid. */
	private static int lockRow(Connection holder, String table, long id) throws Exception {
		try (Statement statement = holder.createStatement()) {
			statement.executeQuery("SELECT id FROM " + table + " WHERE id = " + id + " FOR NO KEY UPDATE").close();
			try (ResultSet pid = statement.executeQuery("SELECT pg_backend_pid()")) {
				pid.next();
				return pid.getInt(1);
			}
		}
	}

	/**
	 * Polls for up to 10 s until some backend waits on a lock held by {@code holderPid}. Gives up early if
	 * the booking completes, since then it never waited.
	 */
	private boolean awaitBlockedBy(int holderPid, CompletableFuture<Outcome> booking) throws InterruptedException {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		while (System.nanoTime() < deadline && !booking.isDone()) {
			Integer waiting = jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity "
					+ "WHERE wait_event_type = 'Lock' AND ? = ANY(pg_blocking_pids(pid))", Integer.class, holderPid);
			if (waiting != null && waiting > 0) {
				return true;
			}
			Thread.sleep(20);
		}
		return false;
	}

	/** Status code to number of responses; a failed assertion prints the observed distribution. */
	private static Map<Integer, Long> statusCounts(List<Outcome> outcomes) {
		return outcomes.stream().collect(Collectors.groupingBy(Outcome::status, Collectors.counting()));
	}

	/** Every 409 carries {@code code} and the detail expected for the booking that received it. */
	private static void assertConflicts(List<Outcome> outcomes, String code, Function<Booking, String> detail) {
		assertRejections(outcomes, 409, code, detail);
	}

	/** Every response with {@code status} carries {@code code} and the detail expected for its booking. */
	private static void assertRejections(List<Outcome> outcomes, int status, String code,
			Function<Booking, String> detail) {
		assertThat(outcomes).filteredOn(outcome -> outcome.status() == status).allSatisfy(outcome -> {
			assertThat(JsonPath.<String>read(outcome.body(), "$.code")).as(outcome.body()).isEqualTo(code);
			assertThat(JsonPath.<String>read(outcome.body(), "$.detail")).isEqualTo(detail.apply(outcome.booking()));
		});
	}

	// ── fixtures ───────────────────────────────────────────────────────────

	/** A booking by a fresh customer with their own vehicle, so the vehicle rule never interferes. */
	private Booking newCustomerBooking(long dealership, int n) {
		return newCustomerBooking(dealership, n, NINE);
	}

	/** The guest already exists (JDBC), and the request sends the stored E.164 phone and normalised plate. */
	private Booking newCustomerBooking(long dealership, int n, LocalTime start) {
		String phone = "+44740010%04d".formatted(n);
		String plate = "ITRACE%02d".formatted(n);
		long customer = id("INSERT INTO customer (name, phone, email) VALUES (?, ?, ?) RETURNING id",
				"IT API Customer " + n, phone, "it-api-race-" + n + "@example.com");
		jdbc.update("INSERT INTO vehicle (customer_id, registration, make, model) VALUES (?, ?, 'IT API', 'Race')",
				customer, plate);
		return new Booking(dealership, phone, plate, start);
	}

	private void deleteAppointmentsAndFixtures() {
		Guest.deleteBookingsAndGuests(jdbc);
		jdbc.update("DELETE FROM technician_skill WHERE technician_id IN (SELECT id FROM technician WHERE name LIKE 'IT API %')");
		jdbc.update("DELETE FROM technician WHERE name LIKE 'IT API %'");
		jdbc.update("DELETE FROM service_bay WHERE name LIKE 'IT API %'");
		jdbc.update("DELETE FROM dealership WHERE name LIKE 'IT API %'");
	}

	/** Europe/London, open 08:00-18:00 like the London seed. */
	private long fixtureDealership(String name) {
		return id("INSERT INTO dealership (name, time_zone, country_code, opens_at, closes_at) "
				+ "VALUES (?, 'Europe/London', 'GB', '08:00', '18:00') RETURNING id", name);
	}

	private long fixtureBay(long dealership, String name) {
		return id("INSERT INTO service_bay (dealership_id, name, active) VALUES (?, ?, true) RETURNING id",
				dealership, name);
	}

	/** An active technician qualified for OIL_CHANGE only. */
	private long fixtureTechnician(long dealership, String name) {
		long technician = id("INSERT INTO technician (dealership_id, name, active) VALUES (?, ?, true) RETURNING id",
				dealership, name);
		jdbc.update("INSERT INTO technician_skill (technician_id, service_type_id) VALUES (?, ?)", technician,
				oilChange);
		return technician;
	}

	private long customerId(String phone) {
		return id("SELECT id FROM customer WHERE phone = ?", phone);
	}

	private long vehicleId(String registration) {
		return id("SELECT id FROM vehicle WHERE registration = ?", registration);
	}

	private List<Map<String, Object>> confirmedRows(long dealership) {
		return jdbc.queryForList("SELECT technician_id, service_bay_id FROM appointment "
				+ "WHERE dealership_id = ? AND status = 'CONFIRMED' ORDER BY id", dealership);
	}

	private long id(String sql, Object... args) {
		return jdbc.queryForObject(sql, Long.class, args);
	}

}

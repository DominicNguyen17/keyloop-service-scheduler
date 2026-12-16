package com.keyloop.scheduler.booking;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
 * capacity is exact and independent of the seed. Except in the same-vehicle scenario, each request books a
 * different vehicle so the vehicle rule cannot interfere. Not {@code @Transactional}: the rows are written by
 * the server's threads, so they are deleted around every test instead.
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
		long customer = fixtureCustomer(0);
		long vehicle = fixtureVehicle(customer, 0);
		List<Booking> bookings = new ArrayList<>();
		for (int i = 0; i < REQUESTS; i++) {
			bookings.add(new Booking(i % 2 == 0 ? first : second, customer, vehicle));
		}

		// When
		List<Outcome> outcomes = race(bookings);

		// Then
		assertThat(statusCounts(outcomes)).containsExactlyInAnyOrderEntriesOf(Map.of(201, 1L, 409, 19L));
		assertConflicts(outcomes, "VEHICLE_ALREADY_BOOKED",
				booking -> "Vehicle with id %d already has a confirmed appointment overlapping the requested time"
					.formatted(vehicle));
		assertThat(id("SELECT count(*) FROM appointment WHERE vehicle_id = ? AND status = 'CONFIRMED'", vehicle))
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
							                         technician_id, service_bay_id, start_time, end_time, status)
							VALUES (%d, %d, %d, %d, %d, %d, '%s', '%s', 'CONFIRMED')
							""".formatted(dealership, held.customer(), held.vehicle(), oilChange, technician1, bay1,
							startTime(held), DAY + "T09:30:00Z"));
				}

				// When — the booking must queue behind the holder, then see its committed row
				CompletableFuture<Outcome> response = sendAsync(booking);
				assertThat(awaitBlockedBy(holderPid, response)).as("booking waits on the dealership lock").isTrue();
				holder.commit();

				// Then — the lock made it read (t1, b1) as taken, so it got the second pair
				Outcome outcome = response.get(30, TimeUnit.SECONDS);
				assertThat(outcome.status()).as(outcome.body()).isEqualTo(201);
				assertThat(JsonPath.<Number>read(outcome.body(), "$.technician.id").longValue()).isEqualTo(technician2);
				assertThat(JsonPath.<Number>read(outcome.body(), "$.serviceBay.id").longValue()).isEqualTo(bay2);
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
				int holderPid = lockRow(holder, "vehicle", booking.vehicle());

				// When
				CompletableFuture<Outcome> response = sendAsync(booking);

				// Then — it waits for the holder, and books once the lock is released
				assertThat(awaitBlockedBy(holderPid, response)).as("booking waits on the vehicle lock").isTrue();
				assertThat(response).isNotDone();
				holder.commit();
				Outcome outcome = response.get(30, TimeUnit.SECONDS);
				assertThat(outcome.status()).as(outcome.body()).isEqualTo(201);
				assertThat(JsonPath.<Number>read(outcome.body(), "$.vehicle.id").longValue()).isEqualTo(booking.vehicle());
			}
			finally {
				holder.rollback();
			}
		}
	}

	// ── race harness ───────────────────────────────────────────────────────

	/** One OIL_CHANGE starting at {@code start} (UTC) on {@link #DAY}, sent by one thread. */
	private record Booking(long dealership, long customer, long vehicle, LocalTime start) {

		Booking(long dealership, long customer, long vehicle) {
			this(dealership, customer, vehicle, NINE);
		}

	}

	private record Outcome(Booking booking, int status, String body) {
	}

	/**
	 * Sends every booking from its own thread. Each thread reports ready and then blocks on the start
	 * latch, so all requests are released at the same instant.
	 */
	private List<Outcome> race(List<Booking> bookings) throws Exception {
		CountDownLatch ready = new CountDownLatch(bookings.size());
		CountDownLatch start = new CountDownLatch(1);
		ExecutorService executor = Executors.newFixedThreadPool(bookings.size());
		try {
			List<Future<Outcome>> futures = new ArrayList<>();
			for (Booking booking : bookings) {
				futures.add(executor.submit(() -> {
					ready.countDown();
					start.await();
					return send(booking);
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
		String json = """
				{"dealershipId": %d, "customerId": %d, "vehicleId": %d, "serviceTypeId": %d, "startTime": "%s"}
				""".formatted(booking.dealership(), booking.customer(), booking.vehicle(), oilChange,
				startTime(booking));
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/appointments"))
			.timeout(Duration.ofSeconds(60))
			.header("Content-Type", "application/json")
			.POST(HttpRequest.BodyPublishers.ofString(json))
			.build();
		return HTTP.sendAsync(request, HttpResponse.BodyHandlers.ofString())
			.thenApply(response -> new Outcome(booking, response.statusCode(), response.body()));
	}

	private static String startTime(Booking booking) {
		return DAY + "T" + booking.start() + ":00Z";
	}

	/** The NO_CAPACITY detail for the booking's own interval and dealership. */
	private static String noCapacityDetail(Booking booking) {
		return NO_CAPACITY_DETAIL.formatted(booking.start(), booking.start().plusMinutes(OIL_CHANGE_MINUTES),
				booking.dealership());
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
		assertThat(outcomes).filteredOn(outcome -> outcome.status() == 409).allSatisfy(outcome -> {
			assertThat(JsonPath.<String>read(outcome.body(), "$.code")).as(outcome.body()).isEqualTo(code);
			assertThat(JsonPath.<String>read(outcome.body(), "$.detail")).isEqualTo(detail.apply(outcome.booking()));
		});
	}

	// ── fixtures ───────────────────────────────────────────────────────────

	/** A booking by a fresh customer with their own vehicle, so the vehicle rule never interferes. */
	private Booking newCustomerBooking(long dealership, int n) {
		return newCustomerBooking(dealership, n, NINE);
	}

	private Booking newCustomerBooking(long dealership, int n, LocalTime start) {
		long customer = fixtureCustomer(n);
		return new Booking(dealership, customer, fixtureVehicle(customer, n), start);
	}

	private void deleteAppointmentsAndFixtures() {
		jdbc.update("DELETE FROM appointment");
		jdbc.update("DELETE FROM technician_skill WHERE technician_id IN (SELECT id FROM technician WHERE name LIKE 'IT API %')");
		jdbc.update("DELETE FROM technician WHERE name LIKE 'IT API %'");
		jdbc.update("DELETE FROM service_bay WHERE name LIKE 'IT API %'");
		jdbc.update("DELETE FROM dealership WHERE name LIKE 'IT API %'");
		jdbc.update("DELETE FROM vehicle WHERE customer_id IN (SELECT id FROM customer WHERE name LIKE 'IT API %')");
		jdbc.update("DELETE FROM customer WHERE name LIKE 'IT API %'");
	}

	/** Europe/London, open 08:00-18:00 like the London seed. */
	private long fixtureDealership(String name) {
		return id("INSERT INTO dealership (name, time_zone, opens_at, closes_at) "
				+ "VALUES (?, 'Europe/London', '08:00', '18:00') RETURNING id", name);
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

	private long fixtureCustomer(int n) {
		return id("INSERT INTO customer (name, email) VALUES (?, ?) RETURNING id", "IT API Customer " + n,
				"it-api-race-" + n + "@example.com");
	}

	private long fixtureVehicle(long customer, int n) {
		return id("INSERT INTO vehicle (customer_id, vin, make, model) VALUES (?, ?, 'IT API', 'Race') RETURNING id",
				customer, "ITAPI%012d".formatted(n));
	}

	private List<Map<String, Object>> confirmedRows(long dealership) {
		return jdbc.queryForList("SELECT technician_id, service_bay_id FROM appointment "
				+ "WHERE dealership_id = ? AND status = 'CONFIRMED' ORDER BY id", dealership);
	}

	private long id(String sql, Object... args) {
		return jdbc.queryForObject(sql, Long.class, args);
	}

}

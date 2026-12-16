package com.keyloop.scheduler.booking;

import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import com.keyloop.scheduler.TestcontainersConfiguration;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.postgresql.util.PSQLException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jdbc.test.autoconfigure.JdbcTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * CLAUDE.md rule 4: the database alone rejects overlapping appointments.
 * Every insert goes through plain JDBC, bypassing any application service or repository.
 * Each test runs in a transaction that is rolled back, so fixtures never leak between tests.
 */
@JdbcTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(TestcontainersConfiguration.class)
class AppointmentConstraintIT {

	private static final String EXCLUSION_VIOLATION = "23P01";
	private static final String CHECK_VIOLATION = "23514";
	private static final String FOREIGN_KEY_VIOLATION = "23503";

	private static final LocalDate DAY = LocalDate.of(2030, 1, 7);

	@Autowired
	JdbcTemplate jdbc;

	// fixture ids, created fresh in every (rolled-back) test transaction
	long dealership1;
	long dealership2;
	long customer;
	long serviceType;
	long vehicle1;
	long vehicle2;
	long tech1;
	long tech2;
	long techAtDealership2;
	long bay1;
	long bay2;
	long bayAtDealership2;

	@BeforeEach
	void createFixtures() {
		dealership1 = id("INSERT INTO dealership (name, time_zone, opens_at, closes_at) "
				+ "VALUES ('IT Dealer London', 'Europe/London', '08:00', '18:00') RETURNING id");
		dealership2 = id("INSERT INTO dealership (name, time_zone, opens_at, closes_at) "
				+ "VALUES ('IT Dealer Berlin', 'Europe/Berlin', '08:00', '18:00') RETURNING id");
		serviceType = id("INSERT INTO service_type (code, name, duration_minutes) "
				+ "VALUES ('IT_CONSTRAINT_SVC', 'Constraint test service', 60) RETURNING id");
		customer = id("INSERT INTO customer (name, email) "
				+ "VALUES ('IT Customer', 'constraint-it@example.com') RETURNING id");
		vehicle1 = id("INSERT INTO vehicle (customer_id, vin, make, model) "
				+ "VALUES (?, 'ITCONSTRAINT00001', 'Ford', 'Focus') RETURNING id", customer);
		vehicle2 = id("INSERT INTO vehicle (customer_id, vin, make, model) "
				+ "VALUES (?, 'ITCONSTRAINT00002', 'VW', 'Golf') RETURNING id", customer);
		tech1 = technician(dealership1, "IT Tech One");
		tech2 = technician(dealership1, "IT Tech Two");
		techAtDealership2 = technician(dealership2, "IT Tech Berlin");
		bay1 = bay(dealership1, "IT Bay One");
		bay2 = bay(dealership1, "IT Bay Two");
		bayAtDealership2 = bay(dealership2, "IT Bay Berlin");
	}

	// ── exclusion constraints: each guard fires on its own ─────────────────

	@Test
	void shouldRejectOverlapForSameTechnician() {
		// Given
		insert(dealership1, vehicle1, tech1, bay1, "09:00", "10:00", "CONFIRMED");

		// When / Then — different bay and vehicle, so only the technician guard can fire
		assertRejected(() -> insert(dealership1, vehicle2, tech1, bay2, "09:30", "10:30", "CONFIRMED"),
				EXCLUSION_VIOLATION, "appointment_technician_no_overlap");
	}

	@Test
	void shouldRejectOverlapForSameBay() {
		// Given
		insert(dealership1, vehicle1, tech1, bay1, "09:00", "10:00", "CONFIRMED");

		// When / Then — different technician and vehicle, so only the bay guard can fire
		assertRejected(() -> insert(dealership1, vehicle2, tech2, bay1, "09:30", "10:30", "CONFIRMED"),
				EXCLUSION_VIOLATION, "appointment_bay_no_overlap");
	}

	@Test
	void shouldRejectOverlapForSameVehicle() {
		// Given
		insert(dealership1, vehicle1, tech1, bay1, "09:00", "10:00", "CONFIRMED");

		// When / Then — different technician and bay, so only the vehicle guard can fire
		assertRejected(() -> insert(dealership1, vehicle1, tech2, bay2, "09:30", "10:30", "CONFIRMED"),
				EXCLUSION_VIOLATION, "appointment_vehicle_no_overlap");
	}

	@Test
	void shouldRejectOverlapForSameVehicleAtDifferentDealership() {
		// Given
		insert(dealership1, vehicle1, tech1, bay1, "09:00", "10:00", "CONFIRMED");

		// When / Then — a car cannot be in two dealerships at once
		assertRejected(() -> insert(dealership2, vehicle1, techAtDealership2, bayAtDealership2,
				"09:30", "10:30", "CONFIRMED"),
				EXCLUSION_VIOLATION, "appointment_vehicle_no_overlap");
	}

	@ParameterizedTest(name = "{0}: [{1},{2}) vs existing [10:00,12:00)")
	@CsvSource({
			"overlaps start, 09:00, 11:00",
			"overlaps end,   11:00, 13:00",
			"contains,       09:00, 13:00",
			"contained,      10:30, 11:30",
			"identical,      10:00, 12:00",
	})
	void shouldRejectEveryOverlapShape(String shape, String start, String end) {
		// Given
		insert(dealership1, vehicle1, tech1, bay1, "10:00", "12:00", "CONFIRMED");

		// When / Then
		assertRejected(() -> insert(dealership1, vehicle2, tech1, bay2, start, end, "CONFIRMED"),
				EXCLUSION_VIOLATION, "appointment_technician_no_overlap");
	}

	// ── accepted cases ─────────────────────────────────────────────────────

	@Test
	void shouldAcceptBackToBackAppointmentsForSameResources() {
		// Given
		insert(dealership1, vehicle1, tech1, bay1, "09:00", "10:00", "CONFIRMED");

		// When — half-open [start, end): 10:00 is free again
		insert(dealership1, vehicle1, tech1, bay1, "10:00", "11:00", "CONFIRMED");

		// Then
		assertThat(appointmentCount()).isEqualTo(2);
	}

	@Test
	void shouldAcceptOverlapWhenEarlierAppointmentIsCancelled() {
		// Given
		insert(dealership1, vehicle1, tech1, bay1, "09:00", "10:00", "CANCELLED");

		// When — constraints are partial (status = 'CONFIRMED'), so cancelled rows free the slot
		insert(dealership1, vehicle1, tech1, bay1, "09:00", "10:00", "CONFIRMED");

		// Then
		assertThat(appointmentCount()).isEqualTo(2);
	}

	@Test
	void shouldAcceptOverlapWhenTechnicianBayAndVehicleAllDiffer() {
		// Given
		insert(dealership1, vehicle1, tech1, bay1, "09:00", "10:00", "CONFIRMED");

		// When
		insert(dealership1, vehicle2, tech2, bay2, "09:00", "10:00", "CONFIRMED");

		// Then
		assertThat(appointmentCount()).isEqualTo(2);
	}

	// ── check constraints ──────────────────────────────────────────────────

	@ParameterizedTest(name = "[{0},{1})")
	@CsvSource({ "10:00, 10:00", "10:00, 09:00" })
	void shouldRejectEndNotAfterStart(String start, String end) {
		// When / Then
		assertRejected(() -> insert(dealership1, vehicle1, tech1, bay1, start, end, "CONFIRMED"),
				CHECK_VIOLATION, "ck_appointment_interval");
	}

	@Test
	void shouldRejectUnknownStatus() {
		// When / Then
		assertRejected(() -> insert(dealership1, vehicle1, tech1, bay1, "09:00", "10:00", "PENDING"),
				CHECK_VIOLATION, "ck_appointment_status");
	}

	// ── composite foreign keys: resources must belong to the dealership ────

	@Test
	void shouldRejectTechnicianFromAnotherDealership() {
		// When / Then
		assertRejected(() -> insert(dealership1, vehicle1, techAtDealership2, bay1, "09:00", "10:00", "CONFIRMED"),
				FOREIGN_KEY_VIOLATION, "fk_appointment_technician_dealership");
	}

	@Test
	void shouldRejectBayFromAnotherDealership() {
		// When / Then
		assertRejected(() -> insert(dealership1, vehicle1, tech1, bayAtDealership2, "09:00", "10:00", "CONFIRMED"),
				FOREIGN_KEY_VIOLATION, "fk_appointment_bay_dealership");
	}

	// ── dealership opening hours ───────────────────────────────────────────

	@ParameterizedTest(name = "opens {0}, closes {1}")
	@CsvSource({ "18:00, 08:00", "08:00, 08:00" })
	void shouldRejectDealershipNotClosingAfterOpening(String opensAt, String closesAt) {
		// When / Then
		assertRejected(() -> jdbc.update("INSERT INTO dealership (name, time_zone, opens_at, closes_at) "
				+ "VALUES ('IT Bad Hours', 'Europe/London', ?::time, ?::time)", opensAt, closesAt),
				CHECK_VIOLATION, "ck_dealership_hours");
	}

	// ── helpers ────────────────────────────────────────────────────────────

	private void insert(long dealership, long vehicle, long technician, long bay,
			String start, String end, String status) {
		jdbc.update("""
				INSERT INTO appointment (dealership_id, customer_id, vehicle_id, service_type_id,
				                         technician_id, service_bay_id, start_time, end_time,
				                         status, created_at, version)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, now(), 0)
				""",
				dealership, customer, vehicle, serviceType, technician, bay, at(start), at(end), status);
	}

	private static OffsetDateTime at(String hhmm) {
		return OffsetDateTime.of(DAY, LocalTime.parse(hhmm), ZoneOffset.UTC);
	}

	private long technician(long dealership, String name) {
		long id = id("INSERT INTO technician (dealership_id, name, active) VALUES (?, ?, true) RETURNING id",
				dealership, name);
		jdbc.update("INSERT INTO technician_skill (technician_id, service_type_id) VALUES (?, ?)", id, serviceType);
		return id;
	}

	private long bay(long dealership, String name) {
		return id("INSERT INTO service_bay (dealership_id, name, active) VALUES (?, ?, true) RETURNING id",
				dealership, name);
	}

	private long id(String sql, Object... args) {
		return jdbc.queryForObject(sql, Long.class, args);
	}

	private long appointmentCount() {
		return jdbc.queryForObject("SELECT count(*) FROM appointment WHERE dealership_id IN (?, ?)",
				Long.class, dealership1, dealership2);
	}

	/** Asserts the SQLSTATE and the name of the constraint that fired. */
	private static void assertRejected(ThrowingCallable insert, String sqlState, String constraint) {
		assertThatThrownBy(insert).satisfies(thrown -> {
			SQLException sql = sqlException(thrown);
			assertThat(sql.getSQLState()).as("SQLSTATE of: %s", sql.getMessage()).isEqualTo(sqlState);
			assertThat((Object) sql).isInstanceOf(PSQLException.class); // SQLException is Iterable: cast avoids ambiguity
			assertThat(((PSQLException) sql).getServerErrorMessage().getConstraint())
					.as("constraint of: %s", sql.getMessage())
					.isEqualTo(constraint);
		});
	}

	private static SQLException sqlException(Throwable thrown) {
		for (Throwable t = thrown; t != null; t = t.getCause()) {
			if (t instanceof SQLException sql) {
				return sql;
			}
		}
		throw new AssertionError("No SQLException in cause chain", thrown);
	}

}

package com.keyloop.scheduler.booking;

import java.security.SecureRandom;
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
import org.junit.jupiter.params.provider.ValueSource;
import org.postgresql.util.PSQLException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jdbc.test.autoconfigure.JdbcTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * CLAUDE.md rule 4: the database alone rejects overlapping appointments. Since guest booking (Phase 5) it also
 * keeps phone, plate and booking-reference hash unique, and refuses a phone or plate that skipped normalisation.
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
	private static final String UNIQUE_VIOLATION = "23505";
	private static final String NOT_NULL_VIOLATION = "23502";
	private static final SecureRandom RANDOM = new SecureRandom();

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
		dealership1 = id("INSERT INTO dealership (name, time_zone, country_code, opens_at, closes_at) "
				+ "VALUES ('IT Dealer London', 'Europe/London', 'GB', '08:00', '18:00') RETURNING id");
		dealership2 = id("INSERT INTO dealership (name, time_zone, country_code, opens_at, closes_at) "
				+ "VALUES ('IT Dealer Berlin', 'Europe/Berlin', 'DE', '08:00', '18:00') RETURNING id");
		serviceType = id("INSERT INTO service_type (code, name, duration_minutes) "
				+ "VALUES ('IT_CONSTRAINT_SVC', 'Constraint test service', 60) RETURNING id");
		customer = id("INSERT INTO customer (name, phone, email) "
				+ "VALUES ('IT Customer', '+447400999001', 'constraint-it@example.com') RETURNING id");
		vehicle1 = id("INSERT INTO vehicle (customer_id, registration, vin, make, model) "
				+ "VALUES (?, 'ITCONSTRAINT1', 'ITCONSTRAINT00001', 'Ford', 'Focus') RETURNING id", customer);
		vehicle2 = id("INSERT INTO vehicle (customer_id, registration, vin, make, model) "
				+ "VALUES (?, 'ITCONSTRAINT2', 'ITCONSTRAINT00002', 'VW', 'Golf') RETURNING id", customer);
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
		assertRejected(() -> jdbc.update("INSERT INTO dealership (name, time_zone, country_code, opens_at, closes_at) "
				+ "VALUES ('IT Bad Hours', 'Europe/London', 'GB', ?::time, ?::time)", opensAt, closesAt),
				CHECK_VIOLATION, "ck_dealership_hours");
	}

	// ── guest booking (Phase 5): identity keys and normalised values ───────

	@Test
	void shouldRejectSecondCustomerWithSamePhone() {
		// When / Then — the phone is the customer's matching key
		assertRejected(() -> jdbc.update("INSERT INTO customer (name, phone) VALUES ('IT Other', '+447400999001')"),
				UNIQUE_VIOLATION, "uq_customer_phone");
	}

	@Test
	void shouldRejectSecondVehicleWithSameRegistration() {
		// When / Then — the normalised plate is the vehicle's key, even for another customer
		long other = id("INSERT INTO customer (name, phone) VALUES ('IT Other', '+447400999002') RETURNING id");
		assertRejected(() -> jdbc.update("INSERT INTO vehicle (customer_id, registration, make, model) "
				+ "VALUES (?, 'ITCONSTRAINT1', 'Kia', 'Ceed')", other),
				UNIQUE_VIOLATION, "uq_vehicle_registration");
	}

	@Test
	void shouldRejectSecondVehicleWithSameVin() {
		// When / Then — the VIN is optional but unique when present
		assertRejected(() -> jdbc.update("INSERT INTO vehicle (customer_id, registration, vin, make, model) "
				+ "VALUES (?, 'ITCONSTRAINT3', 'ITCONSTRAINT00001', 'Kia', 'Ceed')", customer),
				UNIQUE_VIOLATION, "vehicle_vin_key");
	}

	@ParameterizedTest(name = "country_code ''{0}''")
	@ValueSource(strings = { "gb", "Gb", "G1", "G" })
	void shouldRejectCountryCodeThatIsNotTwoUpperCaseLetters(String countryCode) {
		// When / Then — national phone numbers are read in this country, so it must be an ISO 3166-1 alpha-2 code
		assertRejected(() -> jdbc.update("INSERT INTO dealership (name, time_zone, country_code, opens_at, closes_at) "
				+ "VALUES ('IT Bad Country', 'Europe/London', ?, '08:00', '18:00')", countryCode),
				CHECK_VIOLATION, "ck_dealership_country_code");
	}

	@Test
	void shouldRejectCountryCodeLongerThanTwoCharacters() {
		// When / Then — char(2) refuses 'GBR' before any CHECK runs (22001, value too long)
		assertThatThrownBy(() -> jdbc.update("INSERT INTO dealership (name, time_zone, country_code, opens_at, "
				+ "closes_at) VALUES ('IT Bad Country', 'Europe/London', 'GBR', '08:00', '18:00')"))
			.satisfies(thrown -> assertThat(sqlException(thrown).getSQLState()).isIn("22001", CHECK_VIOLATION));
	}

	@Test
	void shouldRejectSecondAppointmentWithSameBookingReferenceHash() {
		// Given — two rows that do not overlap, so only the reference can clash
		byte[] hash = new byte[32];
		hash[0] = 42;
		insert(dealership1, vehicle1, tech1, bay1, "09:00", "10:00", "CONFIRMED", hash);

		// When / Then
		assertRejected(() -> insert(dealership1, vehicle2, tech2, bay2, "11:00", "12:00", "CONFIRMED", hash),
				UNIQUE_VIOLATION, "uq_appointment_booking_reference");
	}

	@ParameterizedTest(name = "phone ''{0}''")
	@ValueSource(strings = { "07400123456", "+44 7400 123456", "447400123456", "+0447400123456", "+44-7400-1234" })
	void shouldRejectPhoneThatIsNotE164(String phone) {
		// When / Then — a value that skipped normalisation is refused on every write path
		assertRejected(() -> jdbc.update("INSERT INTO customer (name, phone) VALUES ('IT Other', ?)", phone),
				CHECK_VIOLATION, "ck_customer_phone_e164");
	}

	@ParameterizedTest(name = "registration ''{0}''")
	@ValueSource(strings = { "ab12 cde", "AB12 CDE", "AB-12-CDE", "ab12cde", "" })
	void shouldRejectRegistrationThatIsNotNormalised(String registration) {
		// When / Then
		assertRejected(() -> jdbc.update("INSERT INTO vehicle (customer_id, registration, make, model) "
				+ "VALUES (?, ?, 'Kia', 'Ceed')", customer, registration),
				CHECK_VIOLATION, "ck_vehicle_registration");
	}

	@ParameterizedTest(name = "{0}.{1}")
	@CsvSource(delimiter = '|', quoteCharacter = '"', textBlock = """
			dealership | country_code | INSERT INTO dealership (name, time_zone, opens_at, closes_at) VALUES ('IT No Country', 'Europe/London', '08:00', '18:00')
			customer   | phone        | INSERT INTO customer (name, email) VALUES ('IT No Phone', 'no-phone@example.com')
			vehicle    | registration | INSERT INTO vehicle (customer_id, make, model) SELECT id, 'Kia', 'Ceed' FROM customer WHERE phone = '+447400999001'
			""")
	void shouldRequireTheNewIdentityColumns(String table, String column, String insert) {
		// When / Then
		assertNotNull(() -> jdbc.update(insert), column);
	}

	@Test
	void shouldRequireBookingReferenceHash() {
		// When / Then
		assertNotNull(() -> insert(dealership1, vehicle1, tech1, bay1, "09:00", "10:00", "CONFIRMED", null),
				"booking_reference_hash");
	}

	@Test
	void shouldAcceptCustomersSharingAnEmailOrWithoutOne() {
		// When — email is contact data, not identity, and optional
		jdbc.update("INSERT INTO customer (name, phone, email) VALUES ('IT Same Email', '+447400999003', "
				+ "'constraint-it@example.com')");
		jdbc.update("INSERT INTO customer (name, phone) VALUES ('IT No Email', '+447400999004')");

		// Then — the fixture customer and the new one share the email
		assertThat(jdbc.queryForObject("SELECT count(*) FROM customer WHERE email = 'constraint-it@example.com'",
				Long.class)).isEqualTo(2);
		assertThat(jdbc.queryForObject("SELECT email FROM customer WHERE phone = '+447400999004'", String.class))
			.isNull();
	}

	@Test
	void shouldAcceptVehiclesWithoutVin() {
		// When — the VIN is optional, and two vehicles without one do not clash
		jdbc.update("INSERT INTO vehicle (customer_id, registration, make, model) VALUES (?, 'ITNOVIN1', 'Kia', 'Ceed')",
				customer);
		jdbc.update("INSERT INTO vehicle (customer_id, registration, make, model) VALUES (?, 'ITNOVIN2', 'Kia', 'Rio')",
				customer);

		// Then
		assertThat(jdbc.queryForObject("SELECT count(*) FROM vehicle WHERE customer_id = ? AND vin IS NULL",
				Long.class, customer)).isEqualTo(2);
	}

	// ── helpers ────────────────────────────────────────────────────────────

	/** A random 32-byte booking-reference hash, so only the constraint under test can fire. */
	private void insert(long dealership, long vehicle, long technician, long bay,
			String start, String end, String status) {
		byte[] hash = new byte[32];
		RANDOM.nextBytes(hash);
		insert(dealership, vehicle, technician, bay, start, end, status, hash);
	}

	private void insert(long dealership, long vehicle, long technician, long bay,
			String start, String end, String status, byte[] bookingReferenceHash) {
		jdbc.update("""
				INSERT INTO appointment (dealership_id, customer_id, vehicle_id, service_type_id,
				                         technician_id, service_bay_id, start_time, end_time,
				                         status, booking_reference_hash, created_at, version)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now(), 0)
				""",
				dealership, customer, vehicle, serviceType, technician, bay, at(start), at(end), status,
				bookingReferenceHash);
	}

	/** SQLSTATE 23502 on {@code column}; a NOT NULL violation names the column, not a constraint. */
	private static void assertNotNull(ThrowingCallable insert, String column) {
		assertThatThrownBy(insert).satisfies(thrown -> {
			SQLException sql = sqlException(thrown);
			assertThat(sql.getSQLState()).as("SQLSTATE of: %s", sql.getMessage()).isEqualTo(NOT_NULL_VIOLATION);
			assertThat(((PSQLException) sql).getServerErrorMessage().getColumn()).isEqualTo(column);
		});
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

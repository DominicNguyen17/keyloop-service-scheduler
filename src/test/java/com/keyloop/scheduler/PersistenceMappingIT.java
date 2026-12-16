package com.keyloop.scheduler;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import com.keyloop.scheduler.booking.Appointment;
import com.keyloop.scheduler.booking.AppointmentRepository;
import com.keyloop.scheduler.booking.AppointmentStatus;
import com.keyloop.scheduler.dealership.TechnicianRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Flyway migrates the real schema and Hibernate validates the entities against it
 * (ddl-auto=validate) during context start-up; a mapping mismatch fails every test here.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(TestcontainersConfiguration.class)
class PersistenceMappingIT {

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	TestEntityManager entityManager;

	@Autowired
	AppointmentRepository appointments;

	@Autowired
	TechnicianRepository technicians;

	// ── seed / demo data (V1_1, V2_1) ──────────────────────────────────────

	@Test
	void shouldSeedAtLeastTwoDealershipsInDifferentIanaTimeZones() {
		// When
		List<String> zones = jdbc.queryForList("SELECT time_zone FROM dealership", String.class);

		// Then
		assertThat(zones).hasSizeGreaterThanOrEqualTo(2);
		assertThat(zones).allSatisfy(zone -> assertThat(ZoneId.getAvailableZoneIds()).contains(zone));
		assertThat(zones.stream().distinct()).hasSizeGreaterThanOrEqualTo(2);
	}

	@Test
	void shouldSeedAtLeastTwoActiveBaysAndTechniciansPerDealership() {
		// When
		List<Long> understaffed = jdbc.queryForList("""
				SELECT d.id FROM dealership d
				WHERE (SELECT count(*) FROM service_bay b WHERE b.dealership_id = d.id AND b.active) < 2
				   OR (SELECT count(*) FROM technician t WHERE t.dealership_id = d.id AND t.active) < 2
				""", Long.class);

		// Then
		assertThat(understaffed).as("dealerships with < 2 active bays or technicians").isEmpty();
	}

	@Test
	void shouldGiveEveryTechnicianAtLeastOneSkill() {
		// When
		List<Long> unskilled = jdbc.queryForList("""
				SELECT t.id FROM technician t
				WHERE NOT EXISTS (SELECT 1 FROM technician_skill s WHERE s.technician_id = t.id)
				""", Long.class);

		// Then
		assertThat(technicians.count()).isPositive();
		assertThat(unskilled).as("technicians without skills").isEmpty();
	}

	@Test
	void shouldSeedServiceTypesWithPositiveDurations() {
		// When
		List<Integer> durations = jdbc.queryForList("SELECT duration_minutes FROM service_type", Integer.class);

		// Then
		assertThat(durations).isNotEmpty().allSatisfy(minutes -> assertThat(minutes).isPositive());
	}

	@Test
	void shouldSeedAtLeastOneCustomerWithAVehicle() {
		// When
		Long customersWithVehicles = jdbc.queryForObject(
				"SELECT count(DISTINCT c.id) FROM customer c JOIN vehicle v ON v.customer_id = c.id", Long.class);

		// Then
		assertThat(customersWithVehicles).isPositive();
	}

	@Test
	void shouldSeedGuestBookingDemoDataWithCountriesPhonesAndPlates() {
		// When
		List<String> dealerships = jdbc.queryForList(
				"SELECT name || ' ' || country_code FROM dealership ORDER BY id", String.class);
		List<String> vehiclesByOwner = jdbc.queryForList("""
				SELECT c.name || ' ' || c.phone || ' ' || v.registration || ' ' || v.make || ' ' || v.model
				FROM vehicle v JOIN customer c ON c.id = v.customer_id
				ORDER BY v.registration
				""", String.class);

		// Then — the values the README's example bookings rely on (docs/implementation-plan.md, Phase 5)
		assertThat(dealerships).containsExactly("Keyloop London GB", "Keyloop Berlin DE");
		assertThat(vehiclesByOwner).containsExactly(
				"Lena Fischer +4915123456789 BLF1234 Volkswagen Golf",
				"Lena Fischer +4915123456789 BLF5678 BMW 3 Series",
				"John Carter +447400123456 LD19KXP Ford Focus",
				"John Carter +447400123456 LD21JGX Jaguar XE",
				"Maria Rossi +447400654321 MR68FIA Fiat 500");
	}

	// ── Appointment entity mapping ─────────────────────────────────────────

	@Test
	void shouldLoadAppointmentWithAllAssociations() {
		// Given — a qualified technician, a bay at the same dealership and a customer's vehicle from the seed
		var skill = jdbc.queryForMap("""
				SELECT t.id AS technician_id, t.dealership_id, s.service_type_id
				FROM technician t JOIN technician_skill s ON s.technician_id = t.id
				WHERE t.active ORDER BY t.id LIMIT 1
				""");
		long technicianId = ((Number) skill.get("technician_id")).longValue();
		long dealershipId = ((Number) skill.get("dealership_id")).longValue();
		long serviceTypeId = ((Number) skill.get("service_type_id")).longValue();
		long bayId = jdbc.queryForObject(
				"SELECT id FROM service_bay WHERE dealership_id = ? AND active ORDER BY id LIMIT 1",
				Long.class, dealershipId);
		var owner = jdbc.queryForMap("SELECT id AS vehicle_id, customer_id FROM vehicle ORDER BY id LIMIT 1");
		long vehicleId = ((Number) owner.get("vehicle_id")).longValue();
		long customerId = ((Number) owner.get("customer_id")).longValue();

		Instant start = Instant.parse("2030-01-07T10:00:00Z");
		Instant end = Instant.parse("2030-01-07T11:00:00Z");

		// Given — inserted with plain JDBC, so the column defaults (version, created_at) apply. Saving through JPA,
		// including the booking reference hash, is covered by the booking API tests.
		long id = jdbc.queryForObject("""
				INSERT INTO appointment (dealership_id, customer_id, vehicle_id, service_type_id, technician_id,
				                         service_bay_id, start_time, end_time, status, booking_reference_hash)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'CONFIRMED', sha256(convert_to('persistence-mapping-it', 'UTF8')))
				RETURNING id
				""", Long.class, dealershipId, customerId, vehicleId, serviceTypeId, technicianId, bayId,
				start.atOffset(ZoneOffset.UTC), end.atOffset(ZoneOffset.UTC));

		// When
		entityManager.clear();
		Appointment reloaded = appointments.findById(id).orElseThrow();

		// Then
		assertThat(reloaded.getDealership().getId()).isEqualTo(dealershipId);
		assertThat(reloaded.getCustomer().getId()).isEqualTo(customerId);
		assertThat(reloaded.getVehicle().getId()).isEqualTo(vehicleId);
		assertThat(reloaded.getServiceType().getId()).isEqualTo(serviceTypeId);
		assertThat(reloaded.getTechnician().getId()).isEqualTo(technicianId);
		assertThat(reloaded.getServiceBay().getId()).isEqualTo(bayId);
		assertThat(reloaded.getStartTime()).isEqualTo(start);
		assertThat(reloaded.getEndTime()).isEqualTo(end);
		// the enum is mapped by name, matching ck_appointment_status
		assertThat(reloaded.getStatus()).isEqualTo(AppointmentStatus.CONFIRMED);
		assertThat(reloaded.getVersion()).isZero();
		assertThat(reloaded.getCreatedAt()).isNotNull();
	}

}

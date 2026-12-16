package com.keyloop.scheduler.booking;

import com.keyloop.scheduler.TestcontainersConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doReturn;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The 23P01 -> 409 backstop in {@code BookingService.book}: with the locks in place a real race never reaches the
 * insert, so the spied repository hides the conflicting row from both pre-checks and the exclusion constraint
 * fires on {@code saveAndFlush}. The response must be the same 409 the pre-check gives, and the failed insert
 * must roll back. Separate class because the spy gives it its own Spring context; not {@code @Transactional}
 * for the same reason as {@link AppointmentApiIT}.
 * <p>
 * 2099-01-05 is a Monday in GMT, so 09:00Z is 09:00 in London and 10:00 in Berlin.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ConstraintBackstopApiIT {

	private static final String DAY = "2099-01-05";
	private static final String START = DAY + "T09:00:00Z";
	private static final String END = DAY + "T09:30:00Z";

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@MockitoSpyBean
	AppointmentRepository appointments;

	long london;
	long berlin;
	long oilChange;
	long john;
	long maria;
	long focus; // John's
	long fiat; // Maria's
	long alice; // lowest-id London OIL_CHANGE technician, so the allocator's pick
	long bob; // London OIL_CHANGE
	long londonBay1; // lowest-id London bay, so the allocator's pick
	long londonBay2;

	@BeforeEach
	void setUp() {
		deleteAppointments();
		london = id("SELECT id FROM dealership WHERE name = 'Keyloop London'");
		berlin = id("SELECT id FROM dealership WHERE name = 'Keyloop Berlin'");
		oilChange = id("SELECT id FROM service_type WHERE code = 'OIL_CHANGE'");
		john = id("SELECT id FROM customer WHERE phone = '+447400123456'");
		maria = id("SELECT id FROM customer WHERE phone = '+447400654321'");
		focus = id("SELECT id FROM vehicle WHERE registration = 'LD19KXP'");
		fiat = id("SELECT id FROM vehicle WHERE registration = 'MR68FIA'");
		alice = id("SELECT id FROM technician WHERE name = 'Alice Smith'");
		bob = id("SELECT id FROM technician WHERE name = 'Bob Jones'");
		londonBay1 = bay(london, "Bay 1");
		londonBay2 = bay(london, "Bay 2");

		// both pre-checks see nothing, so only the DB constraint can stop the insert
		doReturn(List.of()).when(appointments).findConfirmedSlotsOverlapping(anyLong(), any(), any());
		doReturn(false).when(appointments).existsConfirmedForVehicleOverlapping(anyLong(), any(), any());
	}

	@AfterEach
	void tearDown() {
		deleteAppointments();
	}

	@Test
	void shouldReturn409VehicleAlreadyBookedWhenVehicleConstraintRejectsInsert() throws Exception {
		// Given — Focus already booked in Berlin (Dieter, Berlin Bay 1) at the same instant
		long dieter = id("SELECT id FROM technician WHERE name = 'Dieter Müller'");
		long fixture = insertConfirmed(berlin, john, focus, dieter, bay(berlin, "Bay 1"));

		// When — London booking gets Alice and London Bay 1, both genuinely free
		ResultActions result = book(london, Guest.JOHN_FOCUS);

		// Then
		expectConflict(result, "VEHICLE_ALREADY_BOOKED",
				"Vehicle LD19KXP already has a confirmed appointment overlapping the requested time");
		assertOnlyFixtureRemains(fixture);
	}

	@Test
	void shouldReturn409NoCapacityWhenTechnicianConstraintRejectsInsert() throws Exception {
		// Given — Alice busy with Maria's Fiat in Bay 2
		long fixture = insertConfirmed(london, maria, fiat, alice, londonBay2);

		// When — the allocator, blind to that row, picks Alice and Bay 1
		ResultActions result = book(london, Guest.JOHN_FOCUS);

		// Then
		expectConflict(result, "NO_CAPACITY", noCapacityDetail());
		assertOnlyFixtureRemains(fixture);
	}

	@Test
	void shouldReturn409NoCapacityWhenBayConstraintRejectsInsert() throws Exception {
		// Given — Bay 1 busy with Bob and Maria's Fiat
		long fixture = insertConfirmed(london, maria, fiat, bob, londonBay1);

		// When — the allocator, blind to that row, picks Alice and Bay 1
		ResultActions result = book(london, Guest.JOHN_FOCUS);

		// Then
		expectConflict(result, "NO_CAPACITY", noCapacityDetail());
		assertOnlyFixtureRemains(fixture);
	}

	@Test
	void shouldRollBackNewCustomerAndVehicleWhenConstraintRejectsInsert() throws Exception {
		// Given — Alice busy with Maria's Fiat in Bay 2; the guest is new, so the booking creates both rows first
		long fixture = insertConfirmed(london, maria, fiat, alice, londonBay2);
		long customers = count("SELECT count(*) FROM customer");
		long vehicles = count("SELECT count(*) FROM vehicle");

		// When
		ResultActions result = book(london, Guest.newGuest("IT API Backstop", "07400 444555", "IT BACK 1"));

		// Then — the 23P01 rolled back the whole transaction, including the new customer and vehicle
		expectConflict(result, "NO_CAPACITY", noCapacityDetail());
		assertOnlyFixtureRemains(fixture);
		assertThat(count("SELECT count(*) FROM customer")).isEqualTo(customers);
		assertThat(count("SELECT count(*) FROM vehicle")).isEqualTo(vehicles);
	}

	// ── helpers ────────────────────────────────────────────────────────────

	private String noCapacityDetail() {
		return "No qualified technician and service bay are both free from 09:00 to 09:30 (Europe/London) on "
				+ DAY + " at dealership " + london;
	}

	private ResultActions book(long dealership, Guest guest) throws Exception {
		return mvc.perform(post("/api/v1/appointments").contentType(MediaType.APPLICATION_JSON)
			.content(guest.json(dealership, oilChange, START)));
	}

	private static void expectConflict(ResultActions result, String code, String detail) throws Exception {
		result.andExpect(status().isConflict())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.status").value(409))
			.andExpect(jsonPath("$.code").value(code))
			.andExpect(jsonPath("$.detail").value(detail));
	}

	/** The failed booking rolled back: every row in the table is the JDBC fixture, still CONFIRMED. */
	private void assertOnlyFixtureRemains(long fixture) {
		assertThat(jdbc.queryForList("SELECT id FROM appointment", Long.class)).containsExactly(fixture);
		assertThat(jdbc.queryForObject("SELECT status FROM appointment WHERE id = ?", String.class, fixture))
			.isEqualTo("CONFIRMED");
	}

	private long insertConfirmed(long dealership, long customer, long vehicle, long technician, long bay) {
		return id("""
				INSERT INTO appointment (dealership_id, customer_id, vehicle_id, service_type_id, technician_id,
				                         service_bay_id, start_time, end_time, status, booking_reference_hash)
				VALUES (?, ?, ?, ?, ?, ?, CAST(? AS timestamptz), CAST(? AS timestamptz), 'CONFIRMED',
				        sha256(convert_to(gen_random_uuid()::text, 'UTF8'))) RETURNING id
				""", dealership, customer, vehicle, oilChange, technician, bay, START, END);
	}

	private void deleteAppointments() {
		Guest.deleteBookingsAndGuests(jdbc);
	}

	private long count(String sql) {
		return jdbc.queryForObject(sql, Long.class);
	}

	private long bay(long dealership, String name) {
		return id("SELECT id FROM service_bay WHERE dealership_id = ? AND name = ?", dealership, name);
	}

	private long id(String sql, Object... args) {
		return jdbc.queryForObject(sql, Long.class, args);
	}

}

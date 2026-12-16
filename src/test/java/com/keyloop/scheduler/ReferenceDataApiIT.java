package com.keyloop.scheduler;

import java.util.List;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Read-only reference data for the frontend test harness: {@code GET /api/v1/dealerships},
 * {@code /service-types} and {@code /customers}. Every list and nested list is sorted by id; the
 * expected JSON is built from ids looked up by natural key, never hard-coded.
 * <p>
 * Not {@code @Transactional}, like the other API tests; {@code IT API} fixture rows are deleted around
 * every test.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ReferenceDataApiIT {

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

	@BeforeEach
	void setUp() {
		deleteFixtures();
		london = id("SELECT id FROM dealership WHERE name = ?", "Keyloop London");
		berlin = id("SELECT id FROM dealership WHERE name = ?", "Keyloop Berlin");
		oilChange = serviceType("OIL_CHANGE");
		brakeService = serviceType("BRAKE_SERVICE");
		fullService = serviceType("FULL_SERVICE");
		tyreRotation = serviceType("TYRE_ROTATION");
	}

	@AfterEach
	void tearDown() {
		deleteFixtures();
	}

	// ── GET /dealerships ───────────────────────────────────────────────────

	@Test
	void shouldListSeedDealershipsWithBaysAndTechniciansSortedById() throws Exception {
		// Given — skills are listed alphabetically, e.g. Alice's FULL_SERVICE before OIL_CHANGE (id order is the reverse)
		String expected = """
				[
				  {"id": %d, "name": "Keyloop London", "timeZone": "Europe/London", "opensAt": "08:00", "closesAt": "18:00",
				   "serviceBays": [
				     {"id": %d, "name": "Bay 1", "active": true},
				     {"id": %d, "name": "Bay 2", "active": true},
				     {"id": %d, "name": "Bay 3", "active": true}],
				   "technicians": [
				     {"id": %d, "name": "Alice Smith", "active": true, "skills": ["FULL_SERVICE", "OIL_CHANGE", "TYRE_ROTATION"]},
				     {"id": %d, "name": "Bob Jones",   "active": true, "skills": ["BRAKE_SERVICE", "OIL_CHANGE"]},
				     {"id": %d, "name": "Carol White", "active": true, "skills": ["TYRE_ROTATION"]}]},
				  {"id": %d, "name": "Keyloop Berlin", "timeZone": "Europe/Berlin", "opensAt": "07:30", "closesAt": "17:30",
				   "serviceBays": [
				     {"id": %d, "name": "Bay 1", "active": true},
				     {"id": %d, "name": "Bay 2", "active": true},
				     {"id": %d, "name": "Bay 3", "active": true}],
				   "technicians": [
				     {"id": %d, "name": "Dieter Müller", "active": true, "skills": ["FULL_SERVICE", "OIL_CHANGE"]},
				     {"id": %d, "name": "Eva Schmidt",   "active": true, "skills": ["BRAKE_SERVICE", "TYRE_ROTATION"]},
				     {"id": %d, "name": "Felix Wagner",  "active": true, "skills": ["OIL_CHANGE"]}]}
				]""".formatted(
				london, bay(london, "Bay 1"), bay(london, "Bay 2"), bay(london, "Bay 3"),
				technician("Alice Smith"), technician("Bob Jones"), technician("Carol White"),
				berlin, bay(berlin, "Bay 1"), bay(berlin, "Bay 2"), bay(berlin, "Bay 3"),
				technician("Dieter Müller"), technician("Eva Schmidt"), technician("Felix Wagner"));

		// When
		ResultActions result = mvc.perform(get("/api/v1/dealerships"));

		// Then — exact shape and order (STRICT: no extra fields, arrays in this order)
		assertThat(london).isLessThan(berlin);
		result.andExpect(status().isOk())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
			.andExpect(content().json(expected, JsonCompareMode.STRICT));
	}

	@Test
	void shouldIncludeInactiveBaysAndTechniciansSortedByIdNotName() throws Exception {
		// Given — inactive ones created first with names sorting LAST, so id order differs from name order
		long dealership = id("INSERT INTO dealership (name, time_zone, opens_at, closes_at) "
				+ "VALUES ('IT API Reference', 'Europe/Berlin', '07:00', '19:30') RETURNING id");
		long closedBay = fixtureBay(dealership, "IT API Z Closed Bay", false);
		long openBay = fixtureBay(dealership, "IT API A Open Bay", true);
		long inactiveTech = fixtureTechnician(dealership, "IT API Z Inactive Tech", false, oilChange, fullService);
		long activeTech = fixtureTechnician(dealership, "IT API A Active Tech", true, tyreRotation);

		// When
		ResultActions result = mvc.perform(get("/api/v1/dealerships"));

		// Then — the fixture has the highest id, so it comes last
		result.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(3))
			.andExpect(jsonPath("$[2].id").value(dealership))
			.andExpect(jsonPath("$[2].name").value("IT API Reference"))
			.andExpect(jsonPath("$[2].timeZone").value("Europe/Berlin"))
			.andExpect(jsonPath("$[2].opensAt").value("07:00"))
			.andExpect(jsonPath("$[2].closesAt").value("19:30"))
			.andExpect(jsonPath("$[2].serviceBays[*].name", contains("IT API Z Closed Bay", "IT API A Open Bay")))
			.andExpect(jsonPath("$[2].serviceBays[*].active", contains(false, true)))
			.andExpect(jsonPath("$[2].technicians[*].name", contains("IT API Z Inactive Tech", "IT API A Active Tech")))
			.andExpect(jsonPath("$[2].technicians[*].active", contains(false, true)))
			.andExpect(jsonPath("$[2].technicians[0].skills", contains("FULL_SERVICE", "OIL_CHANGE")))
			.andExpect(jsonPath("$[2].technicians[1].skills", contains("TYRE_ROTATION")));
		assertThat(ids(result, "$[2].serviceBays[*].id")).containsExactly(closedBay, openBay);
		assertThat(ids(result, "$[2].technicians[*].id")).containsExactly(inactiveTech, activeTech);
	}

	// ── GET /service-types ─────────────────────────────────────────────────

	@Test
	void shouldListServiceTypesSortedById() throws Exception {
		// Given — seed order is OIL_CHANGE, BRAKE_SERVICE, FULL_SERVICE, TYRE_ROTATION (not alphabetical)
		String expected = """
				[
				  {"id": %d, "code": "OIL_CHANGE",    "name": "Oil change",    "durationMinutes": 30},
				  {"id": %d, "code": "BRAKE_SERVICE", "name": "Brake service", "durationMinutes": 90},
				  {"id": %d, "code": "FULL_SERVICE",  "name": "Full service",  "durationMinutes": 120},
				  {"id": %d, "code": "TYRE_ROTATION", "name": "Tyre rotation", "durationMinutes": 45}
				]""".formatted(oilChange, brakeService, fullService, tyreRotation);

		// When
		ResultActions result = mvc.perform(get("/api/v1/service-types"));

		// Then
		assertThat(List.of(oilChange, brakeService, fullService, tyreRotation)).isSorted();
		result.andExpect(status().isOk())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
			.andExpect(content().json(expected, JsonCompareMode.STRICT));
	}

	// ── GET /customers ─────────────────────────────────────────────────────

	@Test
	void shouldListCustomersWithVehiclesSortedByIdAndWithoutEmail() throws Exception {
		// Given — vehicles were seeded in VIN order, so John's Jaguar has a lower id than his Focus
		String expected = """
				[
				  {"id": %d, "name": "John Carter", "vehicles": [
				     {"id": %d, "vin": "SAJAA01T5HA123456", "make": "Jaguar", "model": "XE"},
				     {"id": %d, "vin": "WF0XXXGCDX1234567", "make": "Ford",   "model": "Focus"}]},
				  {"id": %d, "name": "Maria Rossi", "vehicles": [
				     {"id": %d, "vin": "ZFA31200000123456", "make": "Fiat", "model": "500"}]},
				  {"id": %d, "name": "Lena Fischer", "vehicles": [
				     {"id": %d, "vin": "WBA8E9C50GK123456", "make": "BMW",        "model": "3 Series"},
				     {"id": %d, "vin": "WVWZZZ1KZ8W123456", "make": "Volkswagen", "model": "Golf"}]}
				]""".formatted(
				customer("john.carter@example.com"), vehicle("SAJAA01T5HA123456"), vehicle("WF0XXXGCDX1234567"),
				customer("maria.rossi@example.com"), vehicle("ZFA31200000123456"),
				customer("lena.fischer@example.com"), vehicle("WBA8E9C50GK123456"), vehicle("WVWZZZ1KZ8W123456"));

		// When
		ResultActions result = mvc.perform(get("/api/v1/customers"));

		// Then — STRICT, so an "email" field would fail the comparison
		result.andExpect(status().isOk())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
			.andExpect(content().json(expected, JsonCompareMode.STRICT));
	}

	// ── helpers ────────────────────────────────────────────────────────────

	private static List<Long> ids(ResultActions result, String path) throws Exception {
		List<Number> ids = JsonPath.read(result.andReturn().getResponse().getContentAsString(), path);
		return ids.stream().map(Number::longValue).toList();
	}

	private void deleteFixtures() {
		jdbc.update("""
				DELETE FROM technician_skill
				WHERE technician_id IN (SELECT id FROM technician WHERE name LIKE 'IT API %')
				""");
		jdbc.update("DELETE FROM technician WHERE name LIKE 'IT API %'");
		jdbc.update("DELETE FROM service_bay WHERE name LIKE 'IT API %'");
		jdbc.update("DELETE FROM dealership WHERE name LIKE 'IT API %'");
	}

	private long fixtureBay(long dealership, String name, boolean active) {
		return id("INSERT INTO service_bay (dealership_id, name, active) VALUES (?, ?, ?) RETURNING id",
				dealership, name, active);
	}

	/** Skills are inserted in the given order, so the response's alphabetical order is not an accident. */
	private long fixtureTechnician(long dealership, String name, boolean active, long... skills) {
		long technician = id("INSERT INTO technician (dealership_id, name, active) VALUES (?, ?, ?) RETURNING id",
				dealership, name, active);
		for (long skill : skills) {
			jdbc.update("INSERT INTO technician_skill (technician_id, service_type_id) VALUES (?, ?)", technician, skill);
		}
		return technician;
	}

	private long serviceType(String code) {
		return id("SELECT id FROM service_type WHERE code = ?", code);
	}

	private long customer(String email) {
		return id("SELECT id FROM customer WHERE email = ?", email);
	}

	private long vehicle(String vin) {
		return id("SELECT id FROM vehicle WHERE vin = ?", vin);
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

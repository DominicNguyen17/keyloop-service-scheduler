package com.keyloop.scheduler.booking;

import com.jayway.jsonpath.JsonPath;
import com.keyloop.scheduler.TestcontainersConfiguration;
import com.keyloop.scheduler.dealership.TechnicianRepository;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * An unexpected failure inside {@code book(...)} becomes a generic 500 {@code INTERNAL_ERROR} that leaks no
 * exception text, SQL, class name or stack trace. Separate class because the mocked repository gives it its
 * own Spring context.
 */
@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureMetrics
@Import(TestcontainersConfiguration.class)
class UnexpectedErrorApiIT {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@MockitoBean
	TechnicianRepository technicians;

	@Test
	void shouldReturnGeneric500WithoutInternalsWhenBookingFailsUnexpectedly() throws Exception {
		// Given — a valid guest booking (London, John and his Focus, OIL_CHANGE, Monday 09:00) whose technician
		// lookup blows up
		when(technicians.findQualifiedActiveIds(anyLong(), anyLong()))
			.thenThrow(new IllegalStateException("boom SELECT * FROM secret"));
		String json = Guest.JOHN_FOCUS.json(id("SELECT id FROM dealership WHERE name = 'Keyloop London'"),
				id("SELECT id FROM service_type WHERE code = 'OIL_CHANGE'"), "2099-01-05T09:00:00Z");

		// When
		MvcResult result = mvc.perform(post("/api/v1/appointments").contentType(MediaType.APPLICATION_JSON).content(json))
			.andExpect(status().isInternalServerError())
			.andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
			.andExpect(jsonPath("$.detail").value("An unexpected error occurred"))
			.andReturn();

		// Then — nothing internal leaks
		assertThat(result.getResponse().getContentAsString())
			.doesNotContain("boom", "SELECT", "IllegalStateException", "at com.");
	}

	// ── Phase 7: the 500 is traceable and counted ──────────────────────────

	@Test
	void shouldPutATraceIdOnTheGeneric500() throws Exception {
		// Given
		when(technicians.findQualifiedActiveIds(anyLong(), anyLong())).thenThrow(new IllegalStateException("boom"));

		// When
		MvcResult result = mvc.perform(post("/api/v1/appointments").contentType(MediaType.APPLICATION_JSON)
			.content(johnsBooking())).andExpect(status().isInternalServerError()).andReturn();

		// Then — the support ticket's link to the logs
		assertThat(JsonPath.<Object>read(result.getResponse().getContentAsString(), "$"))
			.asInstanceOf(InstanceOfAssertFactories.map(String.class, Object.class))
			.extractingByKey("traceId")
			.asString()
			.matches("^[0-9a-f]{32}$");
	}

	@Test
	void shouldCountAnUnexpectedFailureAsError() throws Exception {
		// Given
		when(technicians.findQualifiedActiveIds(anyLong(), anyLong())).thenThrow(new IllegalStateException("boom"));
		String before = scrape();

		// When
		mvc.perform(post("/api/v1/appointments").contentType(MediaType.APPLICATION_JSON).content(johnsBooking()))
			.andExpect(status().isInternalServerError());

		// Then
		assertThat(errors(scrape()) - errors(before)).isEqualTo(1);
	}

	private String johnsBooking() {
		return Guest.JOHN_FOCUS.json(id("SELECT id FROM dealership WHERE name = 'Keyloop London'"),
				id("SELECT id FROM service_type WHERE code = 'OIL_CHANGE'"), "2099-01-05T09:00:00Z");
	}

	private String scrape() throws Exception {
		return Prometheus.scrape(mvc);
	}

	private static double errors(String scrape) {
		return Prometheus.bookings(scrape, "error");
	}

	private long id(String sql) {
		return jdbc.queryForObject(sql, Long.class);
	}

}

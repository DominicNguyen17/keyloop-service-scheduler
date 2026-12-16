package com.keyloop.scheduler.booking;

import com.keyloop.scheduler.TestcontainersConfiguration;
import com.keyloop.scheduler.dealership.TechnicianRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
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
		// Given — a valid request (London, John's Focus, OIL_CHANGE, Monday 09:00) whose technician lookup blows up
		when(technicians.findQualifiedActiveIds(anyLong(), anyLong()))
			.thenThrow(new IllegalStateException("boom SELECT * FROM secret"));
		String json = """
				{"dealershipId": %d, "customerId": %d, "vehicleId": %d, "serviceTypeId": %d,
				 "startTime": "2099-01-05T09:00:00Z"}
				""".formatted(id("SELECT id FROM dealership WHERE name = 'Keyloop London'"),
				id("SELECT id FROM customer WHERE email = 'john.carter@example.com'"),
				id("SELECT id FROM vehicle WHERE vin = 'WF0XXXGCDX1234567'"),
				id("SELECT id FROM service_type WHERE code = 'OIL_CHANGE'"));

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

	private long id(String sql) {
		return jdbc.queryForObject(sql, Long.class);
	}

}

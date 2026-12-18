package com.keyloop.scheduler.booking;

import java.util.List;
import java.util.Map;

import com.jayway.jsonpath.JsonPath;
import com.keyloop.scheduler.TestcontainersConfiguration;
import com.keyloop.scheduler.customer.CustomerRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Phase 7 round 2: what an unexpected booking failure leaves behind in metrics and logs. Spies make one step of a
 * valid London booking fail, after or before the insert. Own class: the spies give it its own Spring context.
 */
@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureMetrics
@Import(TestcontainersConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class BookingFailureObservabilityIT {

	private static final String START = "2099-01-05T09:00:00Z";
	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@MockitoSpyBean
	AppointmentMapper mapper;

	@MockitoSpyBean
	CustomerRepository customers;

	long london;
	long oilChange;

	@BeforeEach
	void setUp() {
		Guest.deleteBookingsAndGuests(jdbc);
		london = jdbc.queryForObject("SELECT id FROM dealership WHERE name = 'Keyloop London'", Long.class);
		oilChange = jdbc.queryForObject("SELECT id FROM service_type WHERE code = 'OIL_CHANGE'", Long.class);
	}

	@AfterEach
	void tearDown() {
		Guest.deleteBookingsAndGuests(jdbc);
	}

	@Test
	void shouldCountAndLogAFailureAfterTheInsertAsAnErrorNotAConfirmation(CapturedOutput output) throws Exception {
		// Given — the appointment is inserted, then building the confirmation fails
		doThrow(new IllegalStateException("mapper boom")).when(mapper).toConfirmation(any(), any());
		String before = Prometheus.scrape(mvc);
		int mark = output.getOut().length();

		// When
		book(Guest.JOHN_FOCUS).andExpect(status().isInternalServerError());

		// Then — counted and logged as an error, never as confirmed, and nothing was kept
		String after = Prometheus.scrape(mvc);
		assertThat(Prometheus.bookings(after, "error") - Prometheus.bookings(before, "error")).isEqualTo(1);
		assertThat(Prometheus.bookings(after, "confirmed") - Prometheus.bookings(before, "confirmed")).isZero();
		assertThat(jsonLines(output, mark)).noneSatisfy(
				line -> assertThat(line.path("message").asString()).isEqualTo("Booking confirmed"));
		assertThat(jdbc.queryForObject("SELECT count(*) FROM appointment WHERE status = 'CONFIRMED'", Long.class))
			.isZero();
	}

	@Test
	void shouldLogBookingFailedAndAnErrorLineWithTheTraceIdOfThe500(CapturedOutput output) throws Exception {
		// Given — the customer insert blows up
		doThrow(new IllegalStateException("boom")).when(customers).insertIfPhoneIsNew(any(), any(), any());
		int mark = output.getOut().length();

		// When
		MvcResult result = book(Guest.JOHN_FOCUS).andExpect(status().isInternalServerError()).andReturn();

		// Then — the booking line says "failed" with the error code, and an ERROR line exists; both carry the
		// trace id returned to the client
		Map<String, Object> problem = JsonPath.read(result.getResponse().getContentAsString(), "$");
		String traceId = (String) problem.get("traceId");
		List<JsonNode> lines = jsonLines(output, mark);
		List<JsonNode> outcomes = lines.stream().filter(line -> line.has("outcome")).toList();
		assertThat(outcomes).hasSize(1);
		JsonNode booking = outcomes.get(0);
		assertThat(booking.path("message").asString()).isEqualTo("Booking failed");
		assertThat(booking.path("outcome").asString()).isEqualTo("error");
		assertThat(booking.path("code").asString()).isEqualTo("INTERNAL_ERROR");
		assertThat(booking.path("traceId").asString()).isEqualTo(traceId);
		assertThat(lines).filteredOn(line -> "ERROR".equals(line.path("log").path("level").asString()))
			.isNotEmpty()
			.allSatisfy(line -> assertThat(line.path("traceId").asString()).isEqualTo(traceId));
	}

	@Test
	void shouldNotLogPostgresDetailWithPersonalDataWhenAConstraintFailsUnexpectedly(CapturedOutput output)
			throws Exception {
		// Given — the customer insert writes the raw, non-E.164 phone, so the CHECK constraint rejects the row and
		// PostgreSQL's error detail ("Failing row contains ...") holds the name and phone
		doAnswer(invocation -> jdbc.update("INSERT INTO customer (name, phone, email) VALUES (?, ?, NULL)",
				"Zebulon Quixtarr", "07400 987123"))
			.when(customers).insertIfPhoneIsNew(any(), any(), any());
		int mark = output.getOut().length();

		// When
		book(Guest.newGuest("Zebulon Quixtarr", "07400 987123", "zq 98 xyz")).andExpect(status().isInternalServerError());

		// Then
		assertThat(output.getOut().substring(mark)).doesNotContain("Zebulon", "Quixtarr", "987123");
	}

	// ── helpers ────────────────────────────────────────────────────────────

	private ResultActions book(Guest guest) throws Exception {
		return mvc.perform(post("/api/v1/appointments").contentType(MediaType.APPLICATION_JSON)
			.content(guest.json(london, oilChange, START)));
	}

	/** Every console line since {@code mark} that is a JSON object (structured log lines). */
	private static List<JsonNode> jsonLines(CapturedOutput output, int mark) {
		return output.getOut().substring(mark).lines().filter(line -> line.startsWith("{")).map(JSON::readTree)
			.toList();
	}

}

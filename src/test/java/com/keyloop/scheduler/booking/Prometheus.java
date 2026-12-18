package com.keyloop.scheduler.booking;

import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Reads {@code /actuator/prometheus} in the classic text format, so OpenMetrics exemplars never reach the parser. */
final class Prometheus {

	static final String TEXT_FORMAT = "text/plain;version=0.0.4";

	private Prometheus() {
	}

	static String scrape(MockMvc mvc) throws Exception {
		return mvc.perform(get("/actuator/prometheus").header("Accept", TEXT_FORMAT))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString();
	}

	/** {@code scheduler_booking_seconds_count} for one outcome, summed over any other tags; 0 if absent. */
	static double bookings(String scrape, String outcome) {
		return scrape.lines()
			.filter(line -> line.startsWith("scheduler_booking_seconds_count{"))
			.filter(line -> line.contains("outcome=\"" + outcome + "\""))
			.mapToDouble(Prometheus::value)
			.sum();
	}

	/** Every sample of {@code metric}, summed over its tags; 0 if absent. */
	static double sum(String scrape, String metric) {
		return scrape.lines()
			.filter(line -> line.startsWith(metric + "{") || line.startsWith(metric + " "))
			.mapToDouble(Prometheus::value)
			.sum();
	}

	private static double value(String sample) {
		return Double.parseDouble(sample.substring(sample.lastIndexOf(' ') + 1));
	}

}

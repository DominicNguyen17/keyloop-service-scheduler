package com.keyloop.scheduler.dealership;

import java.time.LocalTime;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonFormat;

/** A dealership with all its bays and technicians, active or not, each list sorted by id. */
public record DealershipResponse(
		long id,
		String name,
		String timeZone,
		@JsonFormat(pattern = "HH:mm") LocalTime opensAt,
		@JsonFormat(pattern = "HH:mm") LocalTime closesAt,
		List<ServiceBayResponse> serviceBays,
		List<TechnicianResponse> technicians) {

	public record ServiceBayResponse(long id, String name, boolean active) {
	}

	/** {@code skills} are service-type codes in alphabetical order. */
	public record TechnicianResponse(long id, String name, boolean active, List<String> skills) {
	}

}

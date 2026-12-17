package com.keyloop.scheduler.booking;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** Free start times on a dealership's local {@code date}, in chronological order; instants are UTC. */
public record AvailabilityResponse(
		long dealershipId,
		long serviceTypeId,
		LocalDate date,
		String timeZone,
		int durationMinutes,
		List<Slot> slots) {

	public record Slot(Instant startTime, Instant endTime) {
	}

}

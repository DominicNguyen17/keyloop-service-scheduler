package com.keyloop.scheduler.booking;

import java.time.Instant;

/** An existing confirmed booking that occupies a technician and a bay for its interval. */
public record BookedSlot(long technicianId, long bayId, Interval interval) {

	/** Used by the JPQL constructor expression in {@link AppointmentRepository}. */
	public BookedSlot(long technicianId, long bayId, Instant start, Instant end) {
		this(technicianId, bayId, new Interval(start, end));
	}

}

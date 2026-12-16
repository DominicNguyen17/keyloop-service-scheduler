package com.keyloop.scheduler.booking;

import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/** Daily opening hours, evaluated in the dealership's {@code zone}. */
public record OpeningHours(ZoneId zone, LocalTime opensAt, LocalTime closesAt) {

	/** True if the interval starts and ends on the same local day, within {@code [opensAt, closesAt]}. */
	public boolean contains(Interval interval) {
		ZonedDateTime start = interval.start().atZone(zone);
		ZonedDateTime end = interval.end().atZone(zone);
		return start.toLocalDate().equals(end.toLocalDate())
				&& !start.toLocalTime().isBefore(opensAt)
				&& !end.toLocalTime().isAfter(closesAt);
	}

}

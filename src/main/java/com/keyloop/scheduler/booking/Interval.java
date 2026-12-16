package com.keyloop.scheduler.booking;

import java.time.Instant;

/** Half-open time interval {@code [start, end)}: back-to-back intervals do not overlap. */
public record Interval(Instant start, Instant end) {

	public Interval {
		if (start == null || end == null) {
			throw new IllegalArgumentException("start and end must not be null: start=" + start + ", end=" + end);
		}
		if (!end.isAfter(start)) {
			throw new IllegalArgumentException("end must be after start: start=" + start + ", end=" + end);
		}
	}

	public boolean overlaps(Interval other) {
		return start.isBefore(other.end) && other.start.isBefore(end);
	}

}

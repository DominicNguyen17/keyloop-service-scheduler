package com.keyloop.scheduler.booking;

/** An existing confirmed booking that occupies a technician and a bay for its interval. */
public record BookedSlot(long technicianId, long bayId, Interval interval) {
}

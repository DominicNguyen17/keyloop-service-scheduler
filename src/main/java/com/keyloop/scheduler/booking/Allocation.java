package com.keyloop.scheduler.booking;

/** The technician and bay chosen for a booking. */
public record Allocation(long technicianId, long bayId) {
}

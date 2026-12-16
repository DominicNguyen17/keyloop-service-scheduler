package com.keyloop.scheduler.booking;

import java.time.Instant;

import com.keyloop.scheduler.dealership.ServiceTypeResponse;

/**
 * The guest's booking confirmation, from {@code POST} and {@code GET /appointments/{reference}}; instants are UTC.
 * No internal id, and no technician or bay: those are for staff.
 */
public record BookingConfirmation(
		String bookingReference,
		AppointmentStatus status,
		DealershipSummary dealership,
		VehicleSummary vehicle,
		ServiceTypeResponse serviceType,
		Instant startTime,
		Instant endTime) {

	public record DealershipSummary(long id, String name, String timeZone) {
	}

	public record VehicleSummary(String registration, String make, String model) {
	}

}

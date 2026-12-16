package com.keyloop.scheduler.booking;

import java.time.Instant;

import com.keyloop.scheduler.dealership.ServiceTypeResponse;

/**
 * One appointment in a dealership's day view; instants are UTC. Deliberately no appointment id, customer, vehicle
 * or booking reference, so the view gives away nobody's booking.
 */
public record DayViewAppointment(
		AppointmentStatus status,
		ServiceTypeResponse serviceType,
		TechnicianSummary technician,
		ServiceBaySummary serviceBay,
		Instant startTime,
		Instant endTime) {

	public record TechnicianSummary(long id, String name) {
	}

	public record ServiceBaySummary(long id, String name) {
	}

}

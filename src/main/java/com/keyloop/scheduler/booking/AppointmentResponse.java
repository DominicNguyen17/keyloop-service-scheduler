package com.keyloop.scheduler.booking;

import java.time.Instant;

/** An appointment as returned by the API; all instants are UTC. */
public record AppointmentResponse(
		long id,
		AppointmentStatus status,
		DealershipSummary dealership,
		long customerId,
		VehicleSummary vehicle,
		ServiceTypeSummary serviceType,
		TechnicianSummary technician,
		ServiceBaySummary serviceBay,
		Instant startTime,
		Instant endTime,
		Instant createdAt) {

	public record DealershipSummary(long id, String name) {
	}

	public record VehicleSummary(long id, String vin) {
	}

	public record ServiceTypeSummary(long id, String code, String name, int durationMinutes) {
	}

	public record TechnicianSummary(long id, String name) {
	}

	public record ServiceBaySummary(long id, String name) {
	}

}

package com.keyloop.scheduler.booking;

import java.time.Instant;

import jakarta.validation.constraints.NotNull;

/** Body of {@code POST /api/v1/appointments}; duration comes from the service type, never the client. */
public record BookAppointmentRequest(
		@NotNull Long dealershipId,
		@NotNull Long customerId,
		@NotNull Long vehicleId,
		@NotNull Long serviceTypeId,
		@NotNull @WholeMinute Instant startTime) {
}

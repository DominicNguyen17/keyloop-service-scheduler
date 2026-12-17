package com.keyloop.scheduler.booking;

import java.time.LocalDate;
import java.util.List;

import com.keyloop.scheduler.dealership.Dealership;
import com.keyloop.scheduler.dealership.ServiceType;

import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

@Mapper
interface AppointmentMapper {

	@Mapping(target = "bookingReference", source = "bookingReference")
	BookingConfirmation toConfirmation(Appointment appointment, String bookingReference);

	List<DayViewAppointment> toDayView(List<Appointment> appointments);

	@Mapping(target = "startTime", source = "start")
	@Mapping(target = "endTime", source = "end")
	AvailabilityResponse.Slot toSlot(Interval slot);

	List<AvailabilityResponse.Slot> toSlots(List<Interval> slots);

	@Mapping(target = "dealershipId", source = "dealership.id")
	@Mapping(target = "serviceTypeId", source = "serviceType.id")
	@Mapping(target = "date", source = "date")
	@Mapping(target = "timeZone", source = "dealership.timeZone")
	@Mapping(target = "durationMinutes", source = "serviceType.durationMinutes")
	@Mapping(target = "slots", source = "slots")
	AvailabilityResponse toAvailability(Dealership dealership, ServiceType serviceType, LocalDate date,
			List<Interval> slots);

}

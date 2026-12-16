package com.keyloop.scheduler.booking;

import java.util.List;

import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

@Mapper
interface AppointmentMapper {

	@Mapping(target = "bookingReference", source = "bookingReference")
	BookingConfirmation toConfirmation(Appointment appointment, String bookingReference);

	List<DayViewAppointment> toDayView(List<Appointment> appointments);

}

package com.keyloop.scheduler.booking;

import java.util.List;

import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

@Mapper
interface AppointmentMapper {

	@Mapping(target = "customerId", source = "customer.id")
	AppointmentResponse toResponse(Appointment appointment);

	List<AppointmentResponse> toResponses(List<Appointment> appointments);

}

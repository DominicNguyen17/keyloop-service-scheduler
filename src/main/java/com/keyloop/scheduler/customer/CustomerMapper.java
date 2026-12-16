package com.keyloop.scheduler.customer;

import java.util.List;

import org.mapstruct.Mapper;

@Mapper
interface CustomerMapper {

	CustomerResponse toResponse(Customer customer, List<Vehicle> vehicles);

}

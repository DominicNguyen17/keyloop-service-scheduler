package com.keyloop.scheduler.customer;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read-only reference data: customers with their vehicles. */
@Service
@RequiredArgsConstructor
public class CustomerService {

	private static final Sort BY_ID = Sort.by("id");

	private final CustomerRepository customers;
	private final VehicleRepository vehicles;
	private final CustomerMapper mapper;

	/** Two queries in total; customers and each customer's vehicles are sorted by id. */
	@Transactional(readOnly = true)
	public List<CustomerResponse> list() {
		Map<Long, List<Vehicle>> vehiclesByCustomer = vehicles.findAll(BY_ID).stream()
			.collect(Collectors.groupingBy(vehicle -> vehicle.getCustomer().getId()));
		return customers.findAll(BY_ID).stream()
			.map(customer -> mapper.toResponse(customer, vehiclesByCustomer.getOrDefault(customer.getId(), List.of())))
			.toList();
	}

}

package com.keyloop.scheduler.customer;

import java.util.List;

/** A customer and their vehicles sorted by id; the email is deliberately left out. */
public record CustomerResponse(long id, String name, List<VehicleResponse> vehicles) {

	public record VehicleResponse(long id, String vin, String make, String model) {
	}

}

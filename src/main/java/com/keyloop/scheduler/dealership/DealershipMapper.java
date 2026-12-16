package com.keyloop.scheduler.dealership;

import java.util.List;
import java.util.Set;

import org.mapstruct.Mapper;

@Mapper
interface DealershipMapper {

	DealershipResponse toResponse(Dealership dealership, List<ServiceBay> serviceBays, List<Technician> technicians);

	DealershipResponse.TechnicianResponse toResponse(Technician technician);

	List<ServiceTypeResponse> toServiceTypeResponses(List<ServiceType> serviceTypes);

	/** Skills as service-type codes, alphabetically, so the order never depends on the database. */
	default List<String> skillCodes(Set<ServiceType> skills) {
		return skills.stream().map(ServiceType::getCode).sorted().toList();
	}

}

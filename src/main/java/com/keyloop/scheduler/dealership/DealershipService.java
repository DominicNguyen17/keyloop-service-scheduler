package com.keyloop.scheduler.dealership;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read-only reference data: dealerships with their bays and technicians, and the service types. */
@Service
@RequiredArgsConstructor
public class DealershipService {

	private static final Sort BY_ID = Sort.by("id");

	private final DealershipRepository dealerships;
	private final ServiceBayRepository bays;
	private final TechnicianRepository technicians;
	private final ServiceTypeRepository serviceTypes;
	private final DealershipMapper mapper;

	/** Three queries in total, whatever the number of dealerships; every list is sorted by id. */
	@Transactional(readOnly = true)
	public List<DealershipResponse> list() {
		Map<Long, List<ServiceBay>> baysByDealership = bays.findAll(BY_ID).stream()
			.collect(Collectors.groupingBy(bay -> bay.getDealership().getId()));
		Map<Long, List<Technician>> techniciansByDealership = technicians.findAllWithSkillsByOrderById().stream()
			.collect(Collectors.groupingBy(technician -> technician.getDealership().getId()));
		return dealerships.findAll(BY_ID).stream()
			.map(dealership -> mapper.toResponse(dealership,
					baysByDealership.getOrDefault(dealership.getId(), List.of()),
					techniciansByDealership.getOrDefault(dealership.getId(), List.of())))
			.toList();
	}

	@Transactional(readOnly = true)
	public List<ServiceTypeResponse> listServiceTypes() {
		return mapper.toServiceTypeResponses(serviceTypes.findAll(BY_ID));
	}

}

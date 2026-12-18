package com.keyloop.scheduler.dealership;

import java.util.List;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
class DealershipController {

	private final DealershipService dealershipService;

	@GetMapping("/dealerships")
	List<DealershipResponse> listDealerships() {
		return dealershipService.list();
	}

	@GetMapping("/service-types")
	List<ServiceTypeResponse> listServiceTypes() {
		return dealershipService.listServiceTypes();
	}

}

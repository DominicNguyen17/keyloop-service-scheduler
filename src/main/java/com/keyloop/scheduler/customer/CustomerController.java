package com.keyloop.scheduler.customer;

import java.util.List;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/customers")
@RequiredArgsConstructor
class CustomerController {

	private final CustomerService customerService;

	@GetMapping
	List<CustomerResponse> list() {
		return customerService.list();
	}

}

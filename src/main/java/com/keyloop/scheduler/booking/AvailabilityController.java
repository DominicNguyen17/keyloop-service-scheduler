package com.keyloop.scheduler.booking;

import java.time.LocalDate;

import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/dealerships")
@RequiredArgsConstructor
class AvailabilityController {

	private final BookingService bookingService;

	/** Optional to Spring so that bean validation reports every missing parameter at once, not just the first. */
	@GetMapping("/{dealershipId}/availability")
	AvailabilityResponse availability(@PathVariable long dealershipId,
			@RequestParam(required = false) @NotNull(message = "is required") Long serviceTypeId,
			@RequestParam(required = false) @NotNull(message = "is required")
			@DateTimeFormat(iso = DateTimeFormat.ISO.DATE) @SupportedYears LocalDate date) {
		return bookingService.availability(dealershipId, serviceTypeId, date);
	}

}

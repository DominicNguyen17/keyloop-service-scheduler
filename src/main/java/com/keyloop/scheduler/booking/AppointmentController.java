package com.keyloop.scheduler.booking;

import java.net.URI;
import java.time.LocalDate;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

@RestController
@RequestMapping("/api/v1/appointments")
@RequiredArgsConstructor
class AppointmentController {

	private final BookingService bookingService;

	@PostMapping
	ResponseEntity<BookingConfirmation> book(@Valid @RequestBody BookAppointmentRequest request) {
		BookingConfirmation confirmation = bookingService.book(request);
		URI location = ServletUriComponentsBuilder.fromCurrentRequest()
			.path("/{reference}")
			.buildAndExpand(confirmation.bookingReference())
			.toUri();
		return ResponseEntity.created(location).body(confirmation);
	}

	/** Optional to Spring so that bean validation reports every missing parameter at once, not just the first. */
	@GetMapping
	List<DayViewAppointment> list(
			@RequestParam(required = false) @NotNull(message = "is required") Long dealershipId,
			@RequestParam(required = false) @NotNull(message = "is required")
			@DateTimeFormat(iso = DateTimeFormat.ISO.DATE) @SupportedYears LocalDate date) {
		return bookingService.list(dealershipId, date);
	}

	/** Any text is accepted and looked up by its hash; sequential ids are never a public identifier. */
	@GetMapping("/{reference}")
	BookingConfirmation get(@PathVariable String reference) {
		return bookingService.get(reference);
	}

	@PostMapping("/{reference}/cancel")
	BookingConfirmation cancel(@PathVariable String reference) {
		return bookingService.cancel(reference);
	}

}

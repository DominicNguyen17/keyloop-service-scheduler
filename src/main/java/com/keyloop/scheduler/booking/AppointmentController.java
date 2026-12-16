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
	ResponseEntity<AppointmentResponse> book(@Valid @RequestBody BookAppointmentRequest request) {
		AppointmentResponse appointment = bookingService.book(request);
		URI location = ServletUriComponentsBuilder.fromCurrentRequest()
			.path("/{id}")
			.buildAndExpand(appointment.id())
			.toUri();
		return ResponseEntity.created(location).body(appointment);
	}

	/** Optional to Spring so that bean validation reports every missing parameter at once, not just the first. */
	@GetMapping
	List<AppointmentResponse> list(
			@RequestParam(required = false) @NotNull(message = "is required") Long dealershipId,
			@RequestParam(required = false) @NotNull(message = "is required")
			@DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
		return bookingService.list(dealershipId, date);
	}

	@GetMapping("/{id}")
	AppointmentResponse get(@PathVariable long id) {
		return bookingService.get(id);
	}

}

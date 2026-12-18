package com.keyloop.scheduler.booking;

import java.net.URI;
import java.time.LocalDate;
import java.util.List;

import com.keyloop.scheduler.common.ApiProblem;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/** {@code produces} refuses a client that does not accept JSON (406) before a booking or cancel is written. */
@RestController
@RequestMapping(path = "/api/v1/appointments", produces = MediaType.APPLICATION_JSON_VALUE)
@RequiredArgsConstructor
class AppointmentController {

	/** README scenario a: a booking that succeeds on a fresh database. */
	private static final String BOOKING_EXAMPLE = """
			{"dealershipId":1,"serviceTypeId":1,"startTime":"2099-01-05T09:00:00Z",
			"customer":{"name":"Ana Silva","phone":"07400 111222","email":"ana@example.com"},
			"vehicle":{"registration":"AB12 CDE","make":"Tesla","model":"Model 3"}}""";

	private final BookingService bookingService;

	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	@ApiResponse(responseCode = "201", description = "Booked; the booking reference is shown only here",
			headers = @Header(name = HttpHeaders.LOCATION, description = "URL of the new booking"))
	@ApiResponse(responseCode = "400", description = "Invalid fields, e.g. a phone number that is not valid",
			content = @Content(mediaType = ApiProblem.MEDIA_TYPE, schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "404", description = "Unknown dealership or service type",
			content = @Content(mediaType = ApiProblem.MEDIA_TYPE, schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "409", description = "NO_CAPACITY or VEHICLE_ALREADY_BOOKED",
			content = @Content(mediaType = ApiProblem.MEDIA_TYPE, schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "422", description = "A business rule refuses it, e.g. START_IN_PAST",
			content = @Content(mediaType = ApiProblem.MEDIA_TYPE, schema = @Schema(implementation = ApiProblem.class)))
	@io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(mediaType = "application/json",
			examples = @ExampleObject(name = "New guest", value = BOOKING_EXAMPLE)))
	ResponseEntity<BookingConfirmation> book(@Valid @RequestBody BookAppointmentRequest request) {
		BookingConfirmation confirmation = bookingService.book(request);
		URI location = ServletUriComponentsBuilder.fromCurrentRequestUri()
			.path("/{reference}")
			.buildAndExpand(confirmation.bookingReference())
			.toUri();
		return ResponseEntity.created(location).body(confirmation);
	}

	/** Optional to Spring so that bean validation reports every missing parameter at once, not just the first. */
	@GetMapping
	@ApiResponse(responseCode = "200", description = "Appointments starting on the date, without customer data")
	@ApiResponse(responseCode = "400", description = "Missing or invalid dealershipId or date",
			content = @Content(mediaType = ApiProblem.MEDIA_TYPE, schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "404", description = "Unknown dealership",
			content = @Content(mediaType = ApiProblem.MEDIA_TYPE, schema = @Schema(implementation = ApiProblem.class)))
	List<DayViewAppointment> dayView(
			@RequestParam(required = false) @NotNull(message = "is required") Long dealershipId,
			@RequestParam(required = false) @NotNull(message = "is required")
			@DateTimeFormat(iso = DateTimeFormat.ISO.DATE) @SupportedYears LocalDate date) {
		return bookingService.list(dealershipId, date);
	}

	/** Any text is accepted and looked up by its hash; sequential ids are never a public identifier. */
	@GetMapping("/{reference}")
	@ApiResponse(responseCode = "200", description = "The booking")
	@ApiResponse(responseCode = "404", description = "No appointment matches this booking reference",
			content = @Content(mediaType = ApiProblem.MEDIA_TYPE, schema = @Schema(implementation = ApiProblem.class)))
	BookingConfirmation getByReference(@PathVariable String reference) {
		return bookingService.get(reference);
	}

	@PostMapping("/{reference}/cancel")
	@ApiResponse(responseCode = "200", description = "Cancelled")
	@ApiResponse(responseCode = "404", description = "No appointment matches this booking reference",
			content = @Content(mediaType = ApiProblem.MEDIA_TYPE, schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "409", description = "INVALID_STATE: the appointment is not CONFIRMED",
			content = @Content(mediaType = ApiProblem.MEDIA_TYPE, schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "422", description = "APPOINTMENT_ALREADY_STARTED",
			content = @Content(mediaType = ApiProblem.MEDIA_TYPE, schema = @Schema(implementation = ApiProblem.class)))
	BookingConfirmation cancel(@PathVariable String reference) {
		return bookingService.cancel(reference);
	}

}

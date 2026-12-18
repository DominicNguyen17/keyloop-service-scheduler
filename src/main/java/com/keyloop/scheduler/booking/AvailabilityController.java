package com.keyloop.scheduler.booking;

import java.time.LocalDate;

import com.keyloop.scheduler.common.ApiProblem;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/api/v1/dealerships", produces = MediaType.APPLICATION_JSON_VALUE)
@RequiredArgsConstructor
class AvailabilityController {

	private final BookingService bookingService;

	/** Optional to Spring so that bean validation reports every missing parameter at once, not just the first. */
	@GetMapping("/{dealershipId}/availability")
	@ApiResponse(responseCode = "200", description = "Free start times on the date")
	@ApiResponse(responseCode = "400", description = "Missing or invalid serviceTypeId or date",
			content = @Content(mediaType = ApiProblem.MEDIA_TYPE, schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "404", description = "Unknown dealership or service type",
			content = @Content(mediaType = ApiProblem.MEDIA_TYPE, schema = @Schema(implementation = ApiProblem.class)))
	@ApiResponse(responseCode = "422", description = "SERVICE_NOT_OFFERED at this dealership",
			content = @Content(mediaType = ApiProblem.MEDIA_TYPE, schema = @Schema(implementation = ApiProblem.class)))
	AvailabilityResponse availability(@PathVariable long dealershipId,
			@RequestParam(required = false) @NotNull(message = "is required") Long serviceTypeId,
			@RequestParam(required = false) @NotNull(message = "is required")
			@DateTimeFormat(iso = DateTimeFormat.ISO.DATE) @SupportedYears LocalDate date) {
		return bookingService.availability(dealershipId, serviceTypeId, date);
	}

}

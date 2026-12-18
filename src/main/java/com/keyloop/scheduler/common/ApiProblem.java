package com.keyloop.scheduler.common;

import java.net.URI;
import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.http.MediaType;

/**
 * Documentation only: the flat shape of every error body, for the OpenAPI document. The handler builds a
 * {@link org.springframework.http.ProblemDetail}, whose extension members are a map that springdoc cannot describe.
 */
@Schema(description = "RFC 9457 problem with this API's extension members")
public record ApiProblem(URI type, String title, int status, String detail, URI instance,
		@Schema(description = "Stable error code, e.g. NO_CAPACITY or VALIDATION_FAILED") String code,
		@Schema(description = "Trace id of the request, to find it in the logs") String traceId,
		@Schema(description = "One entry per invalid field; only for VALIDATION_FAILED")
		List<ApiExceptionHandler.InvalidField> errors) {

	public static final String MEDIA_TYPE = MediaType.APPLICATION_PROBLEM_JSON_VALUE;

}

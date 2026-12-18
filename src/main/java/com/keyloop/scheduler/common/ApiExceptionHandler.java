package com.keyloop.scheduler.common;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.TypeMismatchException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import tools.jackson.core.JacksonException;
import tools.jackson.core.exc.InputCoercionException;
import tools.jackson.databind.exc.MismatchedInputException;

/**
 * Turns every failure into an RFC 9457 {@link ProblemDetail} with a {@code code} property and the current
 * {@code traceId}, which links a support ticket to the logs.
 */
@Slf4j
@RestControllerAdvice
@RequiredArgsConstructor
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

	private static final String UNEXPECTED = "An unexpected error occurred";

	/** The first path segment after {@code /api/v1/appointments/}, where a booking reference goes. */
	private static final Pattern REFERENCE_SEGMENT = Pattern.compile("^(/api/v1/appointments/)[^/]+");

	private final Tracer tracer;

	@ExceptionHandler(ApiException.class)
	ResponseEntity<ProblemDetail> handleApiException(ApiException ex) {
		return ResponseEntity.status(ex.getStatus()).body(problemDetail(ex.getStatus(), ex.getCode(), ex.getMessage()));
	}

	@ExceptionHandler(InvalidFieldsException.class)
	ResponseEntity<Object> handleInvalidFields(InvalidFieldsException ex) {
		return validationFailed(ex.getMessages().entrySet().stream()
			.map(error -> new InvalidField(error.getKey(), error.getValue()))
			.toList());
	}

	@ExceptionHandler(Exception.class)
	ResponseEntity<ProblemDetail> handleUnexpected(Exception ex) {
		log.error("Unexpected error", ex);
		return ResponseEntity.internalServerError()
			.body(problemDetail(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", UNEXPECTED));
	}

	/**
	 * Every framework exception handled by the base class ends here: gives it a {@code code} and a {@code traceId}
	 * and hides the framework's text behind a generic message for 5xx.
	 */
	@Override
	protected ResponseEntity<Object> handleExceptionInternal(Exception ex, Object body, HttpHeaders headers,
			HttpStatusCode statusCode, WebRequest request) {
		if (statusCode.is5xxServerError()) {
			log.error("Unexpected error", ex);
			body = problemDetail(statusCode, "INTERNAL_ERROR", UNEXPECTED);
		}
		ResponseEntity<Object> response = super.handleExceptionInternal(ex, body, headers, statusCode, request);
		if (response != null && response.getBody() instanceof ProblemDetail problem
				&& (problem.getProperties() == null || !problem.getProperties().containsKey("code"))) {
			problem.setProperty("code", statusCode.value() == 400 ? "MALFORMED_REQUEST"
					: HttpStatus.valueOf(statusCode.value()).name());
		}
		if (response != null && response.getBody() instanceof ProblemDetail problem) {
			addTraceId(problem);
		}
		return response;
	}

	@Override
	protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
			HttpHeaders headers, HttpStatusCode status, WebRequest request) {
		return validationFailed(ex.getBindingResult().getFieldErrors().stream()
			.map(error -> new InvalidField(error.getField(), error.getDefaultMessage()))
			.toList());
	}

	/** Constraint violations on query parameters, e.g. {@code @NotNull}; every parameter is reported at once. */
	@Override
	protected ResponseEntity<Object> handleHandlerMethodValidationException(HandlerMethodValidationException ex,
			HttpHeaders headers, HttpStatusCode status, WebRequest request) {
		return validationFailed(ex.getParameterValidationResults().stream()
			.flatMap(result -> result.getResolvableErrors().stream()
				.map(error -> new InvalidField(result.getMethodParameter().getParameterName(), error.getDefaultMessage())))
			.toList());
	}

	/** Valid JSON with a field of the wrong type or format is a validation error on that field. */
	@Override
	protected ResponseEntity<Object> handleHttpMessageNotReadable(HttpMessageNotReadableException ex,
			HttpHeaders headers, HttpStatusCode status, WebRequest request) {
		if (ex.getCause() instanceof JacksonException cause) {
			String problem = cause instanceof MismatchedInputException mismatch ? expectedFormat(mismatch.getTargetType())
					: cause instanceof InputCoercionException ? "is out of range" : null;
			String field = cause.getPath().stream()
				.map(JacksonException.Reference::getPropertyName)
				.filter(Objects::nonNull)
				.collect(Collectors.joining("."));
			if (problem != null && !field.isEmpty()) {
				return validationFailed(List.of(new InvalidField(field, problem)));
			}
		}
		return ResponseEntity.badRequest().body(problemDetail(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST",
				"Request body is missing or is not valid JSON"));
	}

	/** A path variable or query parameter that cannot be converted, e.g. {@code /appointments/abc}. */
	@Override
	protected ResponseEntity<Object> handleTypeMismatch(TypeMismatchException ex, HttpHeaders headers,
			HttpStatusCode status, WebRequest request) {
		return validationFailed(List.of(new InvalidField(ex.getPropertyName(), expectedFormat(ex.getRequiredType()))));
	}

	@Override
	protected ResponseEntity<Object> handleNoResourceFoundException(NoResourceFoundException ex, HttpHeaders headers,
			HttpStatusCode status, WebRequest request) {
		ex.getBody().setDetail("No endpoint %s %s".formatted(ex.getHttpMethod(), maskedPath(request)));
		return super.handleNoResourceFoundException(ex, headers, status, request);
	}

	@Override
	protected ResponseEntity<Object> handleHttpRequestMethodNotSupported(HttpRequestMethodNotSupportedException ex,
			HttpHeaders headers, HttpStatusCode status, WebRequest request) {
		ex.getBody().setDetail("Method %s is not supported for %s".formatted(ex.getMethod(), maskedPath(request)));
		return super.handleHttpRequestMethodNotSupported(ex, headers, status, request);
	}

	@Override
	protected ResponseEntity<Object> handleHttpMediaTypeNotSupported(HttpMediaTypeNotSupportedException ex,
			HttpHeaders headers, HttpStatusCode status, WebRequest request) {
		MediaType contentType = ex.getContentType();
		String received = contentType == null ? "(none)" : contentType.getType() + "/" + contentType.getSubtype();
		ex.getBody().setDetail("Content type %s is not supported; use application/json".formatted(received));
		return super.handleHttpMediaTypeNotSupported(ex, headers, status, request);
	}

	@Override
	protected ResponseEntity<Object> handleHttpMediaTypeNotAcceptable(HttpMediaTypeNotAcceptableException ex,
			HttpHeaders headers, HttpStatusCode status, WebRequest request) {
		ex.getBody()
			.setDetail("The Accept header does not allow application/json, the only format this endpoint returns");
		return super.handleHttpMediaTypeNotAcceptable(ex, headers, status, request);
	}

	/** One VALIDATION_FAILED problem for any source of field errors, with the fields in a stable order. */
	private ResponseEntity<Object> validationFailed(List<InvalidField> invalidFields) {
		List<InvalidField> errors = invalidFields.stream()
			.sorted(Comparator.comparing(InvalidField::field).thenComparing(InvalidField::message))
			.toList();
		String detail = errors.stream()
			.map(error -> error.field() + " " + error.message())
			.collect(Collectors.joining("; ", "Request has invalid fields: ", ""));
		ProblemDetail body = problemDetail(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", detail);
		body.setProperty("errors", errors);
		return ResponseEntity.badRequest().body(body);
	}

	/** What a value of {@code type} must look like; never Jackson's or Spring's own message. */
	private static String expectedFormat(Class<?> type) {
		if (type == Instant.class) {
			return "must be an ISO-8601 timestamp with offset, e.g. 2099-01-05T09:00:00Z";
		}
		if (type == LocalDate.class) {
			return "must be a date in ISO format, e.g. 2099-01-05";
		}
		if (type == Long.class || type == long.class || type == Integer.class || type == int.class) {
			return "must be a whole number";
		}
		return "has an invalid value";
	}

	/** The request path with a booking reference replaced by {@code {reference}}, so it is never echoed. */
	private static String maskedPath(WebRequest request) {
		String path = ((ServletWebRequest) request).getRequest().getRequestURI();
		return REFERENCE_SEGMENT.matcher(path).replaceFirst("$1{reference}");
	}

	private ProblemDetail problemDetail(HttpStatusCode status, String code, String detail) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
		problem.setProperty("code", code);
		addTraceId(problem);
		return problem;
	}

	private void addTraceId(ProblemDetail problem) {
		Span span = tracer.currentSpan();
		if (span != null) {
			problem.setProperty("traceId", span.context().traceId());
		}
	}

	/** One entry of the {@code errors} array of a VALIDATION_FAILED problem. */
	public record InvalidField(String field, String message) {
	}

}

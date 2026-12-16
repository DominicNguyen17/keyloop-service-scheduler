package com.keyloop.scheduler.common;

import lombok.Getter;
import org.springframework.http.HttpStatus;

/** An expected failure that maps to an HTTP status, a stable {@code code} and a human-readable message. */
@Getter
public class ApiException extends RuntimeException {

	private final HttpStatus status;

	private final String code;

	public ApiException(HttpStatus status, String code, String message) {
		super(message);
		this.status = status;
		this.code = code;
	}

}

package com.keyloop.scheduler.common;

import org.springframework.http.HttpStatus;

/** A request that conflicts with existing bookings (409). */
public class ConflictException extends ApiException {

	public ConflictException(String code, String message) {
		super(HttpStatus.CONFLICT, code, message);
	}

}

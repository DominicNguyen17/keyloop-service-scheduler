package com.keyloop.scheduler.common;

import org.springframework.http.HttpStatus;

public class NotFoundException extends ApiException {

	/** {@code resource} is the human name, e.g. "Service type". */
	public NotFoundException(String resource, long id) {
		super(HttpStatus.NOT_FOUND, "NOT_FOUND", resource + " with id " + id + " does not exist");
	}

}

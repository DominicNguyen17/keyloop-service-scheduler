package com.keyloop.scheduler.common;

import java.util.Map;

import lombok.Getter;

/**
 * Field errors found by the service rather than by Bean Validation, e.g. a phone number that needs the dealership's
 * country to be checked. Answered with the same 400 {@code VALIDATION_FAILED} problem.
 */
@Getter
public class InvalidFieldsException extends RuntimeException {

	/** Field path, e.g. {@code customer.phone}, to its message. */
	private final Map<String, String> messages;

	/** The exception message names the fields only, never the submitted values. */
	public InvalidFieldsException(Map<String, String> messages) {
		super("Invalid fields: " + messages.keySet());
		this.messages = Map.copyOf(messages);
	}

}

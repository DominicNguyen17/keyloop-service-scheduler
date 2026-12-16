package com.keyloop.scheduler.common;

import org.springframework.http.HttpStatus;

/** A well-formed request that breaks a business rule (422). */
public class BusinessRuleException extends ApiException {

	public BusinessRuleException(String code, String message) {
		super(HttpStatus.UNPROCESSABLE_CONTENT, code, message);
	}

}

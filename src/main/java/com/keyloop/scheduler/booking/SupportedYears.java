package com.keyloop.scheduler.booking;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.time.Instant;
import java.time.LocalDate;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;

/**
 * The date or instant lies in the years 0001-9999, so date arithmetic and PostgreSQL can handle it. Null is valid.
 * <p>
 * An {@link Instant} is checked only against the upper bound: every instant before year 1 is in the past, so a
 * booking for one keeps its 422 {@code START_IN_PAST}.
 */
@Target({ ElementType.FIELD, ElementType.PARAMETER })
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = { SupportedYears.DateValidator.class, SupportedYears.InstantValidator.class })
public @interface SupportedYears {

	String message() default "must be between 0001-01-01 and 9999-12-31";

	Class<?>[] groups() default {};

	Class<? extends Payload>[] payload() default {};

	/** The message for an {@link Instant}. */
	String INSTANT_MESSAGE = "must be between 0001-01-01T00:00:00Z and 9999-12-31T23:59:59Z";

	class DateValidator implements ConstraintValidator<SupportedYears, LocalDate> {

		private static final LocalDate MIN = LocalDate.of(1, 1, 1);

		private static final LocalDate MAX = LocalDate.of(9999, 12, 31);

		@Override
		public boolean isValid(LocalDate value, ConstraintValidatorContext context) {
			return value == null || (!value.isBefore(MIN) && !value.isAfter(MAX));
		}

	}

	class InstantValidator implements ConstraintValidator<SupportedYears, Instant> {

		private static final Instant MAX = Instant.parse("9999-12-31T23:59:59Z");

		@Override
		public boolean isValid(Instant value, ConstraintValidatorContext context) {
			return value == null || !value.isAfter(MAX);
		}

	}

}

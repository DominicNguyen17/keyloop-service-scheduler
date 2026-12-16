package com.keyloop.scheduler.booking;

import java.time.Instant;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.junit.jupiter.params.provider.Arguments.arguments;

class IntervalTest {

	/** The reference interval every case is compared against: [10:00, 11:00). */
	private static final Interval BASE = utc("10:00", "11:00");

	static Interval utc(String start, String end) {
		return new Interval(Instant.parse("2026-06-15T" + start + ":00Z"), Instant.parse("2026-06-15T" + end + ":00Z"));
	}

	static Stream<Arguments> overlappingShapes() {
		return Stream.of(
				arguments("overlaps start", utc("09:30", "10:30")),
				arguments("overlaps end", utc("10:30", "11:30")),
				arguments("contains", utc("09:00", "12:00")),
				arguments("contained", utc("10:15", "10:45")),
				arguments("identical", utc("10:00", "11:00")));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("overlappingShapes")
	void overlapShapesOverlapInBothDirections(String shape, Interval other) {
		assertThat(BASE.overlaps(other)).isTrue();
		assertThat(other.overlaps(BASE)).isTrue();
	}

	@ParameterizedTest(name = "[{0}, {1}) does not overlap [10:00, 11:00)")
	@CsvSource({
			"09:00, 10:00", // back-to-back before
			"11:00, 12:00", // back-to-back after
			"08:00, 09:00", // gap before
			"12:00, 13:00", // gap after
	})
	void backToBackAndDisjointIntervalsDoNotOverlapInEitherDirection(String start, String end) {
		Interval other = utc(start, end);

		assertThat(BASE.overlaps(other)).isFalse();
		assertThat(other.overlaps(BASE)).isFalse();
	}

	@Test
	void rejectsEmptyInterval() {
		Instant t = Instant.parse("2026-06-15T10:00:00Z");

		assertThatIllegalArgumentException().isThrownBy(() -> new Interval(t, t));
	}

	@Test
	void rejectsEndBeforeStart() {
		assertThatIllegalArgumentException().isThrownBy(
				() -> new Interval(Instant.parse("2026-06-15T11:00:00Z"), Instant.parse("2026-06-15T10:00:00Z")));
	}

	@Test
	void rejectsNullStart() {
		assertThatIllegalArgumentException().isThrownBy(
				() -> new Interval(null, Instant.parse("2026-06-15T10:00:00Z")));
	}

	@Test
	void rejectsNullEnd() {
		assertThatIllegalArgumentException().isThrownBy(
				() -> new Interval(Instant.parse("2026-06-15T10:00:00Z"), null));
	}
}

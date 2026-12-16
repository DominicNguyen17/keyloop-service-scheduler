package com.keyloop.scheduler.booking;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class OpeningHoursTest {

	private static final ZoneId LONDON = ZoneId.of("Europe/London");
	private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");
	private static final OpeningHours LONDON_HOURS = new OpeningHours(LONDON, LocalTime.of(8, 0), LocalTime.of(18, 0));

	private static Instant local(String localDateTime, ZoneId zone) {
		return LocalDateTime.parse(localDateTime).atZone(zone).toInstant();
	}

	@ParameterizedTest(name = "{0}: [{1}, {2}) -> {3}")
	@CsvSource({
			"fully inside,          2026-06-15T09:00, 2026-06-15T11:00, true",
			"exactly open to close, 2026-06-15T08:00, 2026-06-15T18:00, true",
			"starts before open,    2026-06-15T07:45, 2026-06-15T08:45, false",
			"ends after close,      2026-06-15T17:30, 2026-06-15T18:30, false",
			// 17:00 >= opensAt and 09:00 <= closesAt, so only the same-day rule rejects it
			"crosses local midnight, 2026-06-15T17:00, 2026-06-16T09:00, false",
	})
	void checksIntervalAgainstLocalOpeningHours(String scenario, String start, String end, boolean expected) {
		Interval interval = new Interval(local(start, LONDON), local(end, LONDON));

		assertThat(LONDON_HOURS.contains(interval)).isEqualTo(expected);
	}

	@Test
	void usesSummerTimeOffsetAfterTheClocksGoForward() {
		// 2026-03-30 is BST (UTC+1): 07:30Z-08:30Z is 08:30-09:30 local
		Interval interval = new Interval(Instant.parse("2026-03-30T07:30:00Z"), Instant.parse("2026-03-30T08:30:00Z"));

		assertThat(LONDON_HOURS.contains(interval)).isTrue();
	}

	@Test
	void usesWinterTimeOffsetBeforeTheClocksGoForward() {
		// 2026-03-27 is GMT (UTC+0): 07:30Z-08:30Z is 07:30-08:30 local, before opening
		Interval interval = new Interval(Instant.parse("2026-03-27T07:30:00Z"), Instant.parse("2026-03-27T08:30:00Z"));

		assertThat(LONDON_HOURS.contains(interval)).isFalse();
	}

	@Test
	void interpretsTheSameInstantInTheDealershipZone() {
		// 06:30Z-07:30Z in June: London 07:30-08:30 (closed), Berlin 08:30-09:30 (open)
		Interval interval = new Interval(Instant.parse("2026-06-15T06:30:00Z"), Instant.parse("2026-06-15T07:30:00Z"));
		OpeningHours berlinHours = new OpeningHours(BERLIN, LocalTime.of(8, 0), LocalTime.of(18, 0));

		assertThat(LONDON_HOURS.contains(interval)).isFalse();
		assertThat(berlinHours.contains(interval)).isTrue();
	}
}

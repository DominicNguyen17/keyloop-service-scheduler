package com.keyloop.scheduler.booking;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

class ResourceAllocatorTest {

	/** Requested interval for every allocate() case: [10:00Z, 11:00Z). */
	private static final Interval REQUESTED = utc("10:00", "11:00");
	private static final List<Long> TECHS = List.of(3L, 1L, 2L);
	private static final List<Long> BAYS = List.of(12L, 10L, 11L);

	private static Interval utc(String start, String end) {
		return new Interval(Instant.parse("2026-06-15T" + start + ":00Z"), Instant.parse("2026-06-15T" + end + ":00Z"));
	}

	private static Optional<Allocation> allocate(Collection<Long> techs, Collection<Long> bays, BookedSlot... bookings) {
		return ResourceAllocator.allocate(REQUESTED, techs, bays, List.of(bookings));
	}

	@Nested
	class Allocate {

		@Test
		void picksLowestTechnicianAndLowestBayWhenNothingIsBooked() {
			assertThat(allocate(TECHS, BAYS)).contains(new Allocation(1L, 10L));
		}

		static Stream<Arguments> overlappingBookings() {
			return Stream.of(
					arguments("overlaps start", utc("09:30", "10:30")),
					arguments("overlaps end", utc("10:30", "11:30")),
					arguments("contains", utc("09:00", "12:00")),
					arguments("contained", utc("10:15", "10:45")),
					arguments("identical", utc("10:00", "11:00")));
		}

		@ParameterizedTest(name = "{0}")
		@MethodSource("overlappingBookings")
		void skipsLowestTechnicianWhenItHasAnOverlappingBooking(String shape, Interval busy) {
			// bay 99 is not a candidate, so only technician 1 is blocked
			assertThat(allocate(TECHS, BAYS, new BookedSlot(1L, 99L, busy))).contains(new Allocation(2L, 10L));
		}

		@ParameterizedTest(name = "{0}")
		@MethodSource("overlappingBookings")
		void skipsLowestBayWhenItHasAnOverlappingBooking(String shape, Interval busy) {
			// technician 99 is not a candidate, so only bay 10 is blocked
			assertThat(allocate(TECHS, BAYS, new BookedSlot(99L, 10L, busy))).contains(new Allocation(1L, 11L));
		}

		@Test
		void blocksBothTechnicianAndBayOfTheSameBooking() {
			assertThat(allocate(TECHS, BAYS, new BookedSlot(1L, 10L, REQUESTED))).contains(new Allocation(2L, 11L));
		}

		@ParameterizedTest(name = "booking [{0}, {1}) does not block [10:00, 11:00)")
		@CsvSource({"09:00, 10:00", "11:00, 12:00"})
		void backToBackBookingOnSameTechnicianAndBayDoesNotBlock(String start, String end) {
			assertThat(allocate(TECHS, BAYS, new BookedSlot(1L, 10L, utc(start, end)))).contains(new Allocation(1L, 10L));
		}

		@Test
		void bookingOfTechnicianDoesNotBlockBayWithTheSameId() {
			// technician and bay ids come from separate sequences, so technician 10 and bay 10 can both exist
			Optional<Allocation> result = allocate(List.of(10L, 11L), List.of(10L, 11L),
					new BookedSlot(10L, 99L, REQUESTED));

			assertThat(result).contains(new Allocation(11L, 10L));
		}

		@Test
		void returnsEmptyWhenTechnicianIsFreeButEveryBayIsBusy() {
			Optional<Allocation> result = allocate(List.of(1L, 2L), List.of(10L, 11L),
					new BookedSlot(98L, 10L, REQUESTED),
					new BookedSlot(99L, 11L, REQUESTED));

			assertThat(result).isEmpty();
		}

		@Test
		void returnsEmptyWhenBayIsFreeButEveryQualifiedTechnicianIsBusy() {
			Optional<Allocation> result = allocate(List.of(1L, 2L), List.of(10L, 11L),
					new BookedSlot(1L, 90L, REQUESTED),
					new BookedSlot(2L, 91L, REQUESTED));

			assertThat(result).isEmpty();
		}

		@Test
		void returnsEmptyWhenThereAreNoQualifiedTechnicians() {
			assertThat(allocate(List.of(), BAYS)).isEmpty();
		}

		@Test
		void returnsEmptyWhenThereAreNoBays() {
			assertThat(allocate(TECHS, List.of())).isEmpty();
		}

		@Test
		void neverPicksAFreeTechnicianThatIsNotInTheQualifiedList() {
			// technician 1 is free (its only booking is earlier) but not qualified; 2 is busy
			Optional<Allocation> result = allocate(List.of(3L, 2L), BAYS,
					new BookedSlot(1L, 90L, utc("08:00", "09:00")),
					new BookedSlot(2L, 91L, REQUESTED));

			assertThat(result).contains(new Allocation(3L, 10L));
		}

		@Test
		void returnsEmptyRatherThanAnUnqualifiedFreeTechnician() {
			Optional<Allocation> result = allocate(List.of(2L), BAYS,
					new BookedSlot(1L, 90L, utc("08:00", "09:00")),
					new BookedSlot(2L, 91L, REQUESTED));

			assertThat(result).isEmpty();
		}
	}

	@Nested
	class FreeSlots {

		private static final ZoneId LONDON = ZoneId.of("Europe/London");
		private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");
		private static final LocalDate DAY = LocalDate.of(2026, 6, 15);
		private static final OpeningHours LONDON_HOURS = new OpeningHours(LONDON, LocalTime.of(8, 0), LocalTime.of(18, 0));
		private static final Duration ONE_HOUR = Duration.ofMinutes(60);
		private static final Instant LONG_AGO = Instant.parse("2026-01-01T00:00:00Z");

		private static Instant london(String time) {
			return LocalDateTime.of(DAY, LocalTime.parse(time)).atZone(LONDON).toInstant();
		}

		private static List<LocalTime> localStarts(List<Interval> slots) {
			return slots.stream().map(s -> s.start().atZone(LONDON).toLocalTime()).toList();
		}

		private static List<Interval> londonSlots(Duration duration, Instant notBefore, List<Long> techs,
												  BookedSlot... bookings) {
			return ResourceAllocator.freeSlots(DAY, LONDON_HOURS, duration, notBefore, techs, List.of(10L),
					List.of(bookings));
		}

		@Test
		void coversTheWholeDayInFifteenMinuteStepsWhenNothingIsBooked() {
			List<Interval> slots = londonSlots(ONE_HOUR, LONG_AGO, List.of(1L));

			assertThat(slots).hasSize(37);
			assertThat(slots.get(0)).isEqualTo(new Interval(london("08:00"), london("09:00")));
			assertThat(slots.get(36)).isEqualTo(new Interval(london("17:00"), london("18:00")));
		}

		@ParameterizedTest(name = "{0} min service -> last start {1}, {2} slots")
		@CsvSource({"60, 17:00, 37", "90, 16:30, 35", "600, 08:00, 1"})
		void lastSlotEndsAtClosingTime(long minutes, String lastStart, int count) {
			List<Interval> slots = londonSlots(Duration.ofMinutes(minutes), LONG_AGO, List.of(1L));

			assertThat(slots).hasSize(count);
			assertThat(localStarts(slots)).last().isEqualTo(LocalTime.parse(lastStart));
		}

		@Test
		void returnsNothingWhenServiceIsLongerThanOpeningHours() {
			assertThat(londonSlots(Duration.ofMinutes(601), LONG_AGO, List.of(1L))).isEmpty();
		}

		@Test
		void excludesStartsThatOverlapABookingOfTheOnlyTechnician() {
			BookedSlot booking = new BookedSlot(1L, 90L, new Interval(london("10:00"), london("11:00")));

			List<LocalTime> starts = localStarts(londonSlots(ONE_HOUR, LONG_AGO, List.of(1L), booking));

			assertThat(starts).hasSize(30)
					.contains(LocalTime.of(9, 0), LocalTime.of(11, 0))
					.doesNotContain(LocalTime.of(9, 15), LocalTime.of(9, 30), LocalTime.of(9, 45),
							LocalTime.of(10, 0), LocalTime.of(10, 15), LocalTime.of(10, 30), LocalTime.of(10, 45));
		}

		@ParameterizedTest(name = "notBefore {0} -> first start {1}")
		@CsvSource({"13:05, 13:15, 16", "13:00, 13:00, 17"})
		void dropsStartsBeforeNotBefore(String notBefore, String firstStart, int count) {
			List<LocalTime> starts = localStarts(londonSlots(ONE_HOUR, london(notBefore), List.of(1L)));

			assertThat(starts).hasSize(count).first().isEqualTo(LocalTime.parse(firstStart));
		}

		@Test
		void returnsNothingWhenThereAreNoTechnicians() {
			assertThat(londonSlots(ONE_HOUR, LONG_AGO, List.of())).isEmpty();
		}

		@Test
		void returnsEveryFifteenMinuteStartInChronologicalOrder() {
			OpeningHours twoHours = new OpeningHours(LONDON, LocalTime.of(8, 0), LocalTime.of(10, 0));

			List<Interval> slots = ResourceAllocator.freeSlots(DAY, twoHours, ONE_HOUR, LONG_AGO,
					List.of(1L), List.of(10L), List.of());

			assertThat(localStarts(slots)).containsExactly(LocalTime.of(8, 0), LocalTime.of(8, 15),
					LocalTime.of(8, 30), LocalTime.of(8, 45), LocalTime.of(9, 0));
		}

		@ParameterizedTest(name = "{0}: first slot starts {1}")
		@CsvSource({"2026-03-29, 2026-03-29T07:00:00Z", "2026-10-25, 2026-10-25T08:00:00Z"})
		void usesTheLocalOffsetOnDaysTheClocksChange(LocalDate day, Instant firstStart) {
			// London clocks go forward on 29 Mar 2026 (08:00 BST = 07:00Z) and back on 25 Oct 2026 (08:00 GMT = 08:00Z)
			List<Interval> slots = ResourceAllocator.freeSlots(day, LONDON_HOURS, ONE_HOUR, LONG_AGO,
					List.of(1L), List.of(10L), List.of());

			assertThat(slots).hasSize(37);
			assertThat(slots.get(0)).isEqualTo(new Interval(firstStart, firstStart.plus(ONE_HOUR)));
		}

		@Test
		void computesSlotsInTheDealershipZone() {
			OpeningHours berlinHours = new OpeningHours(BERLIN, LocalTime.of(8, 0), LocalTime.of(18, 0));

			List<Interval> slots = ResourceAllocator.freeSlots(DAY, berlinHours, ONE_HOUR, LONG_AGO,
					List.of(1L), List.of(10L), List.of());

			// 08:00 in Berlin (CEST, UTC+2) is 06:00Z
			assertThat(slots).first().isEqualTo(
					new Interval(Instant.parse("2026-06-15T06:00:00Z"), Instant.parse("2026-06-15T07:00:00Z")));
		}
	}
}

package com.keyloop.scheduler.booking;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.ToLongFunction;

/**
 * Pure booking decision logic. A resource is free when none of its bookings overlaps the requested
 * half-open interval; among free candidates the lowest id wins.
 */
public final class ResourceAllocator {

	/** Candidate start times are generated every 15 minutes from opening time (design §5). */
	static final Duration SLOT_STEP = Duration.ofMinutes(15);

	private ResourceAllocator() {
	}

	/** Lowest-id free qualified technician and lowest-id free bay, or empty if either is missing. */
	public static Optional<Allocation> allocate(Interval requested, Collection<Long> qualifiedTechnicianIds,
			Collection<Long> bayIds, Collection<BookedSlot> bookings) {
		OptionalLong technician = lowestFree(requested, qualifiedTechnicianIds, bookings, BookedSlot::technicianId);
		OptionalLong bay = lowestFree(requested, bayIds, bookings, BookedSlot::bayId);
		if (technician.isEmpty() || bay.isEmpty()) {
			return Optional.empty();
		}
		return Optional.of(new Allocation(technician.getAsLong(), bay.getAsLong()));
	}

	/**
	 * Bookable intervals of {@code duration} on {@code date}, starting at {@code opensAt} every {@link #SLOT_STEP},
	 * inside opening hours, not before {@code notBefore}, in chronological order.
	 */
	public static List<Interval> freeSlots(LocalDate date, OpeningHours hours, Duration duration, Instant notBefore,
			Collection<Long> qualifiedTechnicianIds, Collection<Long> bayIds, Collection<BookedSlot> bookings) {
		Instant open = date.atTime(hours.opensAt()).atZone(hours.zone()).toInstant();
		Instant close = date.atTime(hours.closesAt()).atZone(hours.zone()).toInstant();
		List<Interval> slots = new ArrayList<>();
		// ponytail: O(slots x candidates x bookings) scan, fine at dealership scale; index bookings by resource if a day ever holds thousands of bookings
		for (Instant start = open; start.isBefore(close); start = start.plus(SLOT_STEP)) {
			Interval slot = new Interval(start, start.plus(duration));
			if (hours.contains(slot) && !start.isBefore(notBefore)
					&& allocate(slot, qualifiedTechnicianIds, bayIds, bookings).isPresent()) {
				slots.add(slot);
			}
		}
		return slots;
	}

	private static OptionalLong lowestFree(Interval requested, Collection<Long> candidateIds,
			Collection<BookedSlot> bookings, ToLongFunction<BookedSlot> resourceId) {
		return candidateIds.stream()
				.mapToLong(Long::longValue)
				.filter(id -> bookings.stream()
						.noneMatch(b -> resourceId.applyAsLong(b) == id && b.interval().overlaps(requested)))
				.min();
	}

}

package com.keyloop.scheduler.booking;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

/** Overlap predicates are half-open, {@code start < :end AND end > :start}, like {@link Interval#overlaps}. */
public interface AppointmentRepository extends JpaRepository<Appointment, Long> {

	/** The appointment booked with the reference whose SHA-256 is {@code hash}, with what the confirmation shows. */
	@EntityGraph(attributePaths = { "dealership", "vehicle", "serviceType" })
	Optional<Appointment> findByBookingReferenceHash(byte[] hash);

	/**
	 * Row lock on the appointment only ({@code FOR NO KEY UPDATE}): serialises concurrent cancels of one booking.
	 * No entity graph, so the lock can never extend to a joined row; associations load lazily, unlocked.
	 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select a from Appointment a where a.bookingReferenceHash = :hash")
	Optional<Appointment> findByBookingReferenceHashForUpdate(byte[] hash);

	/** Appointments of every status at the dealership starting in {@code [from, to)}, by start time then id. */
	@EntityGraph(attributePaths = { "serviceType", "technician", "serviceBay" })
	@Query("""
			select a from Appointment a
			where a.dealership.id = :dealershipId and a.startTime >= :from and a.startTime < :to
			order by a.startTime, a.id
			""")
	List<Appointment> findStartingBetween(long dealershipId, Instant from, Instant to);

	/** CONFIRMED appointments at the dealership that overlap {@code [start, end)}, as allocator input. */
	@Query("""
			select new com.keyloop.scheduler.booking.BookedSlot(a.technician.id, a.serviceBay.id, a.startTime, a.endTime)
			from Appointment a
			where a.dealership.id = :dealershipId
			  and a.status = com.keyloop.scheduler.booking.AppointmentStatus.CONFIRMED
			  and a.startTime < :end and a.endTime > :start
			""")
	List<BookedSlot> findConfirmedSlotsOverlapping(long dealershipId, Instant start, Instant end);

	/** True if the vehicle has a CONFIRMED appointment overlapping {@code [start, end)} at any dealership. */
	@Query("""
			select count(a) > 0 from Appointment a
			where a.vehicle.id = :vehicleId
			  and a.status = com.keyloop.scheduler.booking.AppointmentStatus.CONFIRMED
			  and a.startTime < :end and a.endTime > :start
			""")
	boolean existsConfirmedForVehicleOverlapping(long vehicleId, Instant start, Instant end);

}

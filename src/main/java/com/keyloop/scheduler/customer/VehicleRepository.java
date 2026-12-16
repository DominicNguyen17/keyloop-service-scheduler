package com.keyloop.scheduler.customer;

import java.util.Optional;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface VehicleRepository extends JpaRepository<Vehicle, Long> {

	/**
	 * Creates the vehicle unless its plate, or its VIN, is already registered; an existing vehicle is never updated.
	 * No conflict target, so a VIN clash is skipped too: the caller tells the two apart by reading the plate.
	 */
	@Modifying
	@Query(nativeQuery = true, value = """
			INSERT INTO vehicle (customer_id, registration, vin, make, model)
			VALUES (:customerId, :registration, CAST(:vin AS varchar), :make, :model)
			ON CONFLICT DO NOTHING
			""")
	void insertIfNew(long customerId, String registration, String vin, String make, String model);

	/** Row lock ({@code FOR NO KEY UPDATE} on PostgreSQL): serialises bookings of one vehicle across dealerships. */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select v from Vehicle v where v.registration = :registration")
	Optional<Vehicle> findByRegistrationForUpdate(String registration);

}

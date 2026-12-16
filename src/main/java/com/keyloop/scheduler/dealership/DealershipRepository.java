package com.keyloop.scheduler.dealership;

import java.util.Optional;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface DealershipRepository extends JpaRepository<Dealership, Long> {

	/** Row lock ({@code FOR NO KEY UPDATE} on PostgreSQL): serialises bookings at one dealership until the transaction ends. */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select d from Dealership d where d.id = :id")
	Optional<Dealership> findByIdForUpdate(long id);

}

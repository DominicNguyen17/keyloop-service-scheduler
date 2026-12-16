package com.keyloop.scheduler.dealership;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface ServiceBayRepository extends JpaRepository<ServiceBay, Long> {

	@Query("select b.id from ServiceBay b where b.dealership.id = :dealershipId and b.active")
	List<Long> findActiveIds(long dealershipId);

}

package com.keyloop.scheduler.dealership;

import java.util.List;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface TechnicianRepository extends JpaRepository<Technician, Long> {

	/** Ids of the active technicians at the dealership who hold the service type as a skill. */
	@Query("""
			select t.id from Technician t join t.skills s
			where t.dealership.id = :dealershipId and t.active and s.id = :serviceTypeId
			""")
	List<Long> findQualifiedActiveIds(long dealershipId, long serviceTypeId);

	/** Every technician, active or not, with skills fetched in the same query. */
	@EntityGraph(attributePaths = "skills")
	List<Technician> findAllWithSkillsByOrderById();

}

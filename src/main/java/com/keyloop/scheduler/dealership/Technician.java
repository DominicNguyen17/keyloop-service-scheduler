package com.keyloop.scheduler.dealership;

import java.util.Set;

import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.ManyToOne;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Getter
@Setter
@NoArgsConstructor
public class Technician {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	private Dealership dealership;

	private String name;

	private boolean active;

	/** Service types this technician is qualified for. */
	@ManyToMany(fetch = FetchType.LAZY)
	@JoinTable(name = "technician_skill",
			joinColumns = @JoinColumn(name = "technician_id"),
			inverseJoinColumns = @JoinColumn(name = "service_type_id"))
	private Set<ServiceType> skills;

}

package com.keyloop.scheduler.booking;

import java.time.Instant;

import com.keyloop.scheduler.customer.Customer;
import com.keyloop.scheduler.customer.Vehicle;
import com.keyloop.scheduler.dealership.Dealership;
import com.keyloop.scheduler.dealership.ServiceBay;
import com.keyloop.scheduler.dealership.ServiceType;
import com.keyloop.scheduler.dealership.Technician;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;

/**
 * A booked time slot {@code [startTime, endTime)} for one vehicle, technician and bay.
 * Overlaps between CONFIRMED appointments are rejected by the database's exclusion constraints.
 */
@Entity
@Getter
@Setter
@NoArgsConstructor
public class Appointment {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	@Setter(AccessLevel.NONE)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	private Dealership dealership;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	private Customer customer;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	private Vehicle vehicle;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	private ServiceType serviceType;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	private Technician technician;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	private ServiceBay serviceBay;

	/** SHA-256 of the booking reference; the reference itself is never stored. */
	private byte[] bookingReferenceHash;

	private Instant startTime;

	private Instant endTime;

	@Enumerated(EnumType.STRING)
	private AppointmentStatus status;

	@Version
	@Setter(AccessLevel.NONE) // only Hibernate may change it, or optimistic locking breaks
	private Integer version;

	@CreationTimestamp
	@Column(updatable = false)
	@Setter(AccessLevel.NONE)
	private Instant createdAt;

}

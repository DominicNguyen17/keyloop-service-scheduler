package com.keyloop.scheduler.dealership;

import java.time.LocalTime;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** A dealership with daily opening hours, interpreted in its own IANA {@code timeZone}. */
@Entity
@Getter
@Setter
@NoArgsConstructor
public class Dealership {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	private String name;

	private String timeZone;

	private LocalTime opensAt;

	private LocalTime closesAt;

}

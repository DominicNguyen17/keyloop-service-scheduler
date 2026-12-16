package com.keyloop.scheduler.dealership;

import java.time.LocalTime;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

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

	/** ISO 3166-1 alpha-2, a {@code char(2)} column; national phone numbers are read in this country. */
	@JdbcTypeCode(SqlTypes.CHAR)
	private String countryCode;

	private LocalTime opensAt;

	private LocalTime closesAt;

}

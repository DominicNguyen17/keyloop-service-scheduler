package com.keyloop.scheduler.customer;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface CustomerRepository extends JpaRepository<Customer, Long> {

	/**
	 * Creates the customer unless one with this phone exists; an existing customer is never updated. If another
	 * transaction has inserted the same phone and not committed, this waits for it, then does nothing.
	 */
	@Modifying
	@Query(nativeQuery = true, value = """
			INSERT INTO customer (name, phone, email) VALUES (:name, :phone, CAST(:email AS varchar))
			ON CONFLICT (phone) DO NOTHING
			""")
	void insertIfPhoneIsNew(String name, String phone, String email);

	Optional<Customer> findByPhone(String phone);

}

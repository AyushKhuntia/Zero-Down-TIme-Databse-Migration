package com.zdt.green.domain;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * Read side for customers, through JPA. Writes go through CustomerResolver
 * instead, because inserting a customer has to be safe when two requests invent
 * the same customer at the same moment.
 */
public interface CustomerRepository extends JpaRepository<Customer, Long> {

    Optional<Customer> findByNameIgnoreCase(String name);

    List<Customer> findTop100ByOrderByIdDesc();
}

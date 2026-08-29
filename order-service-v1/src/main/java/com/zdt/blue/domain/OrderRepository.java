package com.zdt.blue.domain;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface OrderRepository extends JpaRepository<Order, Long> {

    Page<Order> findAllByOrderByIdDesc(Pageable pageable);

    /**
     * The cost of the v1 design in one query: the only way to count customers is
     * to count distinct strings, and "Ayush" and "ayush " are two customers.
     *
     * <p>Native rather than JPQL on purpose. "Order" is an awkward name in HQL,
     * and a bootstrap-time query parse failure would take BLUE down - which is
     * the one thing this project must never do.
     */
    @Query(value = "select count(distinct lower(customer_name)) from orders", nativeQuery = true)
    long countDistinctCustomerNames();
}

package com.zdt.green.order;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * One order row as v2 sees it: both representations of the customer, side by
 * side, either of which may be absent depending on where the migration is.
 *
 * @param legacyCustomerName   orders.customer_name, or null after the contract migration
 * @param customerId           orders.customer_id, or null before expand / before backfill
 * @param resolvedCustomerName customers.name reached through the join, or null
 */
public record OrderRecord(
        long id,
        String legacyCustomerName,
        Long customerId,
        String resolvedCustomerName,
        BigDecimal amount,
        String status,
        LocalDateTime createdAt
) {
}

package com.zdt.green.web;

import com.zdt.green.migration.ReadSource;
import com.zdt.green.order.OrderRecord;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * The order as v2 reports it, with the migration deliberately visible: the name it
 * chose to show, both raw representations, and which one it read from.
 *
 * <p>{@code nameReadFrom} is the field that makes the demo legible. During the
 * migration, two rows in the same response can honestly report different sources -
 * a new order reads through customers, a not-yet-backfilled one falls back to the
 * legacy column - and neither read fails. That fallback is the reason reads stay up
 * while the data is half-migrated.
 */
public record OrderResponse(
        long id,
        String customerName,
        Long customerId,
        String legacyCustomerName,
        String resolvedCustomerName,
        BigDecimal amount,
        String status,
        LocalDateTime createdAt,
        String servedBy,
        String nameReadFrom,
        boolean backfillPending
) {

    public static OrderResponse of(OrderRecord record, ReadSource readSource) {
        String name;
        String source;

        if (readSource == ReadSource.NEW) {
            if (record.resolvedCustomerName() != null) {
                name = record.resolvedCustomerName();
                source = "customers.name";
            } else {
                name = record.legacyCustomerName();
                source = "orders.customer_name (fallback: not backfilled yet)";
            }
        } else {
            if (record.legacyCustomerName() != null) {
                name = record.legacyCustomerName();
                source = "orders.customer_name";
            } else {
                name = record.resolvedCustomerName();
                source = "customers.name (fallback: legacy column is gone)";
            }
        }

        return new OrderResponse(
                record.id(),
                name,
                record.customerId(),
                record.legacyCustomerName(),
                record.resolvedCustomerName(),
                record.amount(),
                record.status(),
                record.createdAt(),
                "GREEN v2",
                source,
                record.customerId() == null);
    }
}

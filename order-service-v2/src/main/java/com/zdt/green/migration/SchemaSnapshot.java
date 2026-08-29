package com.zdt.green.migration;

import java.time.Instant;
import java.util.List;

/**
 * The shape of the orders table as it actually is right now, not as the code
 * hopes it is. Every write and read in v2 branches on this.
 */
public record SchemaSnapshot(
        boolean customerNameColumn,
        boolean customerNameNullable,
        boolean customerIdColumn,
        boolean customerIdNullable,
        boolean customerForeignKey,
        List<String> orderColumns,
        String schemaVersion,
        String inspectedAt,
        String error
) {

    public static SchemaSnapshot unknown(String error) {
        return new SchemaSnapshot(false, false, false, false, false,
                List.of(), "unknown", Instant.now().toString(), error);
    }

    /** True once the expand migration has run and the contract one has not. */
    public boolean bothRepresentationsPresent() {
        return customerNameColumn && customerIdColumn;
    }
}

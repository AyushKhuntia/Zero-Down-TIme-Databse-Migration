package com.zdt.green.migration;

/**
 * Which representation a read prefers. Writes always populate both while
 * dual-write is on; only reads have a preference, and flipping it is the moment
 * the new column becomes the source of truth.
 */
public enum ReadSource {

    /** Take the name from orders.customer_name. Correct even for un-backfilled rows. */
    LEGACY,

    /** Take the name from customers.name via the customer_id join. */
    NEW
}

-- ============================================================================
-- V4 - CONTRACT. Remove the old shape.
--
-- This is the only destructive migration in the project and the only one that
-- can cause an outage if it is run early, because it breaks any deployed code
-- that still reads or writes customer_name. Preconditions, all of them:
--
--   1. BLUE v1 is stopped. It selects customer_name on every read.
--   2. GREEN's dual-write is OFF and it has stopped writing the column.
--   3. Verification passed and V3 made customer_id NOT NULL.
--   4. You have a backup, because this is where the data actually leaves.
--
-- Rollback is not a DROP in reverse: the values are gone. The recovery path is
-- to re-add the column and rebuild it from customers via the join, which is
-- possible precisely because the migration did not lose information - it only
-- stopped duplicating it.
-- ============================================================================

DROP INDEX IF EXISTS ix_orders_customer_name_lower;

-- No longer needed: after V3 there are no rows with a NULL customer_id.
DROP INDEX IF EXISTS ix_orders_backfill_pending;

ALTER TABLE orders
    DROP COLUMN customer_name;

-- Final shape:
--   orders     (id, customer_id -> customers.id, amount, status, created_at)
--   customers  (id, name, email, created_at)
-- One name, one row, one place to change it.

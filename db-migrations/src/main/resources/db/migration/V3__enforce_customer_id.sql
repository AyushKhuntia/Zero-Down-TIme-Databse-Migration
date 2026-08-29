-- ============================================================================
-- V3 - ENFORCE. Turn the new column into the real source of truth.
--
-- DO NOT RUN THIS UNTIL VERIFICATION PASSES. Every statement here asserts that
-- the backfill finished; on incomplete data the migration fails and rolls back,
-- which is exactly what you want it to do.
--
-- It also does one easy-to-miss thing: it drops NOT NULL from customer_name.
-- Until that happens you cannot switch dual-write off, because an INSERT that
-- omits customer_name would violate the constraint. The column has to become
-- optional before it can become unused, and unused before it can be dropped.
-- ============================================================================

-- --- 1. Foreign key, without a blocking full-table scan -------------------
-- NOT VALID means "enforce this for new and changed rows, don't check history
-- yet". It takes a brief lock. VALIDATE then checks the existing rows under
-- SHARE UPDATE EXCLUSIVE, which readers and writers do not block on.
ALTER TABLE orders
    ADD CONSTRAINT fk_orders_customer
    FOREIGN KEY (customer_id) REFERENCES customers (id)
    NOT VALID;

ALTER TABLE orders
    VALIDATE CONSTRAINT fk_orders_customer;

-- --- 2. NOT NULL, without an ACCESS EXCLUSIVE full-table scan -------------
-- A plain SET NOT NULL scans the whole table while holding ACCESS EXCLUSIVE,
-- which is a write outage proportional to table size. Since PostgreSQL 12 you
-- can borrow the proof from a validated CHECK constraint instead: validate the
-- CHECK cheaply, and SET NOT NULL then completes without re-reading the table.
ALTER TABLE orders
    ADD CONSTRAINT ck_orders_customer_id_present
    CHECK (customer_id IS NOT NULL)
    NOT VALID;

ALTER TABLE orders
    VALIDATE CONSTRAINT ck_orders_customer_id_present;

ALTER TABLE orders
    ALTER COLUMN customer_id SET NOT NULL;

-- The CHECK has done its job and would now be a duplicate of the NOT NULL.
ALTER TABLE orders
    DROP CONSTRAINT ck_orders_customer_id_present;

-- --- 3. Release the legacy column -----------------------------------------
-- This is the statement that unlocks "stop dual-writing".
ALTER TABLE orders
    ALTER COLUMN customer_name DROP NOT NULL;

-- --- 4. Index for the new read path ---------------------------------------
-- Reads used to filter on lower(customer_name). From now on they join on
-- customer_id, so that access path gets the covering index.
CREATE INDEX ix_orders_customer_id_id ON orders (customer_id, id DESC);

-- ============================================================================
-- V2 - EXPAND. Add the new shape next to the old one.
--
-- Three rules make this migration safe to run while BLUE v1 is serving traffic:
--
--   1. It only ADDS. Nothing is renamed, nothing is dropped, no type changes.
--   2. The new column is NULLABLE and has no DEFAULT, so PostgreSQL rewrites no
--      rows and holds ACCESS EXCLUSIVE for microseconds, not minutes.
--   3. There is no foreign key yet. A FK here would have to be validated
--      against 100% NULL data and would fail the moment the first real row
--      arrived, because customers is still empty.
--
-- After this runs, BLUE v1 keeps working untouched. It never mentions
-- customer_id in any INSERT or SELECT, so an extra column is invisible to it.
-- This is the whole reason expand-contract works: additive schema changes are
-- backwards compatible.
-- ============================================================================

ALTER TABLE orders
    ADD COLUMN IF NOT EXISTS customer_id BIGINT;

-- Builds the index without CONCURRENTLY to avoid Flyway deadlock.
-- This holds an ACCESS EXCLUSIVE lock briefly, which is safe for small tables.
CREATE INDEX IF NOT EXISTS ix_orders_customer_id ON orders (customer_id);

-- A partial index over exactly the rows the backfill still has to touch. It
-- shrinks as the backfill progresses, so the last batch is as fast as the
-- first, instead of scanning an ever-growing pile of already-migrated rows.
CREATE INDEX IF NOT EXISTS ix_orders_backfill_pending ON orders (id) WHERE customer_id IS NULL;

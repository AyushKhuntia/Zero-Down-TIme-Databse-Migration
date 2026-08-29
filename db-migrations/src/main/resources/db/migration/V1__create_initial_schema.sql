-- ============================================================================
-- V1 - BASELINE. The schema as it was originally designed.
--
-- orders keeps the customer's name as free text on every single row. It works,
-- it ships, and it is wrong: the same customer is spelled out thousands of
-- times, there is nowhere to put an email, and a rename means an UPDATE across
-- the whole table. Everything after this migration is the story of fixing it
-- without ever taking the application down.
-- ============================================================================

CREATE TABLE customers (
    id         BIGSERIAL     PRIMARY KEY,
    name       VARCHAR(200)  NOT NULL,
    email      VARCHAR(200),
    created_at TIMESTAMP     NOT NULL DEFAULT now()
);

-- Names are matched case-insensitively, so the uniqueness rule has to be too.
-- This index is also what makes the backfill's "insert if absent" safe under
-- concurrency: ON CONFLICT DO NOTHING has something to conflict with.
CREATE UNIQUE INDEX ux_customers_name_lower ON customers (lower(name));

CREATE TABLE orders (
    id            BIGSERIAL      PRIMARY KEY,
    customer_name VARCHAR(200)   NOT NULL,
    amount        NUMERIC(12, 2) NOT NULL,
    status        VARCHAR(30)    NOT NULL DEFAULT 'NEW',
    created_at    TIMESTAMP      NOT NULL DEFAULT now()
);

CREATE INDEX ix_orders_customer_name_lower ON orders (lower(customer_name));
CREATE INDEX ix_orders_id_desc             ON orders (id DESC);

-- ===========================================================================
-- Legacy data. The kind you actually inherit.
--
-- Every row carries the customer's name as free text, spelled however it was
-- typed that day. Nobody normalised anything, because at the time nobody
-- needed to. That is the whole premise of the migration.
--
-- Run through scripts/seed-orders.ps1, or directly:
--   psql -v count=100000 -f scripts/seed-orders.sql
-- ===========================================================================

\set ON_ERROR_STOP on
\timing on

-- Deliberately messy: the same person appears in several casings, so the
-- backfill has to collapse them via lower(name) rather than exact match.
insert into orders (customer_name, amount, status, created_at)
select
    pool.names[1 + floor(random() * array_length(pool.names, 1))::int],
    round((100 + random() * 4900)::numeric, 2),
    (array['NEW', 'PAID', 'PAID', 'SHIPPED', 'SHIPPED', 'CANCELLED'])[1 + floor(random() * 6)::int],
    now() - ((random() * 400) || ' days')::interval
from generate_series(1, :count) as g
cross join (
    select array[
        'Ayush Sharma',  'ayush sharma',  'AYUSH SHARMA',
        'Rahul Verma',   'rahul verma',
        'Amit Patel',    'AMIT PATEL',
        'Priya Nair',    'priya nair',
        'Sneha Iyer',
        'Vikram Singh',  'vikram singh',
        'Neha Gupta',
        'Arjun Reddy',   'ARJUN REDDY',
        'Kavya Menon',
        'Rohit Joshi',   'rohit joshi',
        'Ananya Bose',
        'Karthik Rao',
        'Divya Pillai',
        'Manish Khanna',
        'Ritu Desai',
        'Suresh Kumar',  'suresh kumar',
        'Farah Ansari',
        'Nikhil Chawla',
        'Meera Krishnan',
        'Tanvi Shah',
        'Imran Qureshi',
        'Lakshmi Narayanan',
        'Deepak Malhotra',
        'Pooja Bhatt',
        'Sanjay Mehta',
        'Aisha Kapoor',
        'Gaurav Sethi',
        'Shruti Kulkarni',
        'Varun Dubey',
        'Naveen Chandra',
        'Isha Trivedi',
        'Rakesh Bansal',
        'Swati Pandey',
        'Harsh Vardhan',
        'Nandini Raghavan',
        'Zoya Siddiqui',
        'Kabir Anand'
    ] as names
) as pool;

-- What you now have: a lot of orders, and no customers table worth the name.
select
    (select count(*) from orders)                                as orders,
    (select count(distinct lower(customer_name)) from orders)    as distinct_names,
    (select count(*) from customers)                             as customers_rows;

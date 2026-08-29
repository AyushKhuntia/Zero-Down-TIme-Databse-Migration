# ===========================================================================
# Look at the database yourself. Trust nothing the dashboard tells you.
#
#   .\scripts\db.ps1                       open an interactive psql session
#   .\scripts\db.ps1 -Query "select 1"     run one statement
#   .\scripts\db.ps1 -Shape                the shape of orders + flyway history
#   .\scripts\db.ps1 -Progress             migration progress, straight from SQL
# ===========================================================================
[CmdletBinding()]
param(
    [string]$Query,
    [switch]$Shape,
    [switch]$Progress,
    [switch]$Local,
    [string]$DbHost = 'localhost',
    [int]$DbPort = 5432
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Push-Location $root

$SHAPE_SQL = @'
\echo
\echo === public.orders ===
select column_name, data_type, is_nullable, coalesce(column_default, '') as default_value
from information_schema.columns
where table_schema = 'public' and table_name = 'orders'
order by ordinal_position;

\echo === constraints on orders ===
select conname, contype, convalidated, pg_get_constraintdef(oid) as definition
from pg_constraint
where conrelid = 'public.orders'::regclass
order by conname;

\echo === applied migrations ===
select version, description, success, installed_on, execution_time as ms
from flyway_schema_history
order by installed_rank;
'@

$PROGRESS_SQL = @'
-- Works at every phase. Before V2 there is no customer_id column at all, and
-- naming it would be a hard error rather than a zero, so ask first.
select exists (
    select 1 from information_schema.columns
    where table_schema = 'public' and table_name = 'orders' and column_name = 'customer_id'
) as expanded
\gset

\if :expanded

\echo
\echo === migration progress, counted in the database ===
select
    count(*)                                                     as total_orders,
    count(customer_id)                                           as with_customer_id,
    count(*) - count(customer_id)                                as still_name_only,
    round(100.0 * count(customer_id) / greatest(count(*), 1), 2) as percent_migrated
from orders;

\echo === customers extracted ===
select count(*) as customers from customers;

\echo === orders whose customer_id points at nothing (must be 0) ===
select count(*) as orphans
from orders o
where o.customer_id is not null
  and not exists (select 1 from customers c where c.id = o.customer_id);

\else

\echo
\echo === not expanded yet: orders.customer_id does not exist ===
\echo === apply the expand migration first:  .\scripts\migrate.ps1 -Target 2 ===
select
    count(*)                                  as total_orders,
    count(distinct lower(customer_name))      as distinct_customer_names,
    (select count(*) from customers)          as customers
from orders;

\endif
'@

function Invoke-Psql {
    param([string[]]$Arguments, [string]$Stdin)
    if ($Local) {
        $env:PGPASSWORD = 'zdt_secret'
        if ($Stdin) { $Stdin | & psql -h $DbHost -p $DbPort -U zdt -d zdt_migration @Arguments }
        else { & psql -h $DbHost -p $DbPort -U zdt -d zdt_migration @Arguments }
    } else {
        if ($Stdin) { $Stdin | docker compose exec -T postgres psql -U zdt -d zdt_migration @Arguments }
        else { docker compose exec -it postgres psql -U zdt -d zdt_migration @Arguments }
    }
}

try {
    if ($Shape)      { Invoke-Psql -Arguments @('-f', '-') -Stdin $SHAPE_SQL }
    elseif ($Progress) { Invoke-Psql -Arguments @('-f', '-') -Stdin $PROGRESS_SQL }
    elseif ($Query)  { Invoke-Psql -Arguments @('-c', $Query) }
    else {
        Write-Host ''
        Write-Host '  Opening psql. Useful things to try:' -ForegroundColor Cyan
        Write-Host '    \d orders' -ForegroundColor DarkGray
        Write-Host '    select count(*), count(customer_id) from orders;' -ForegroundColor DarkGray
        Write-Host '    select * from flyway_schema_history;' -ForegroundColor DarkGray
        Write-Host '    \q' -ForegroundColor DarkGray
        Write-Host ''
        Invoke-Psql
    }
} finally {
    Remove-Item Env:PGPASSWORD -ErrorAction SilentlyContinue
    Pop-Location
}

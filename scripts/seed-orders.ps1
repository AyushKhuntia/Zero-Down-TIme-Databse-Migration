# ===========================================================================
# Give the migration something real to chew on.
#
#   .\scripts\seed-orders.ps1                  100,000 orders (the default)
#   .\scripts\seed-orders.ps1 -Count 1000000   if you want the backfill to take
#                                              long enough to watch properly
#   .\scripts\seed-orders.ps1 -Local           against a Postgres you started
#
# A backfill over 20 rows proves nothing. Over 100,000 it takes long enough
# that new orders genuinely arrive mid-flight, which is exactly the situation
# dual-write exists to handle.
# ===========================================================================
[CmdletBinding()]
param(
    [int]$Count = 100000,
    [switch]$Local,
    [string]$DbHost = 'localhost',
    [int]$DbPort = 5432
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$sqlFile = Join-Path $PSScriptRoot 'seed-orders.sql'
Push-Location $root

try {
    Write-Host ''
    Write-Host "  Seeding $($Count.ToString('N0')) legacy orders" -ForegroundColor Cyan
    Write-Host '  free-text customer_name, mixed casing, no customer_id' -ForegroundColor DarkGray
    Write-Host ''

    $started = Get-Date

    if ($Local) {
        $env:PGPASSWORD = 'zdt_secret'
        & psql -h $DbHost -p $DbPort -U zdt -d zdt_migration -v count=$Count -f $sqlFile
    } else {
        Get-Content -Raw $sqlFile |
            docker compose exec -T postgres psql -U zdt -d zdt_migration -v count=$Count -f -
    }

    if ($LASTEXITCODE -ne 0) {
        Write-Host ''
        Write-Host '  Seeding failed.' -ForegroundColor Red
        Write-Host '  If the error mentions customer_id violating not-null, the schema is already' -ForegroundColor Yellow
        Write-Host '  at V3. Seed before you enforce, or reset with .\scripts\reset-demo.ps1.' -ForegroundColor Yellow
        exit 1
    }

    $elapsed = [Math]::Round(((Get-Date) - $started).TotalSeconds, 1)
    Write-Host ''
    Write-Host "  Done in ${elapsed}s." -ForegroundColor Green
    Write-Host '  Those distinct names are the customers table you do not have yet.' -ForegroundColor DarkGray
    Write-Host ''
} finally {
    Remove-Item Env:PGPASSWORD -ErrorAction SilentlyContinue
    Pop-Location
}

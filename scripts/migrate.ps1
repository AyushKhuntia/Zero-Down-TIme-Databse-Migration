# ===========================================================================
# Apply schema versions - one deliberate step at a time.
#
#   .\scripts\migrate.ps1 -Target 2    expand: add orders.customer_id
#   .\scripts\migrate.ps1 -Target 3    enforce: FK + NOT NULL, free customer_name
#   .\scripts\migrate.ps1 -Target 4    contract: drop orders.customer_name
#   .\scripts\migrate.ps1 -Info        show what is applied and what is pending
#
# Nothing in this project migrates on application startup. Flyway changes the
# DATABASE; deploying a new jar changes the APPLICATION. Keeping those two as
# separate commands is precisely what lets two application versions run against
# one database at the same time.
#
# Add -Local to run against a Postgres you started yourself, using the Flyway
# Maven plugin instead of the Flyway container.
# ===========================================================================
[CmdletBinding()]
param(
    [ValidateRange(1, 4)]
    [int]$Target,

    [switch]$Info,
    [switch]$Local
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Push-Location $root

$descriptions = @{
    1 = 'V1 baseline - orders.customer_name, empty customers table'
    2 = 'V2 EXPAND - add nullable orders.customer_id (+ indexes). Additive, so Blue is unaffected.'
    3 = 'V3 ENFORCE - validate FK, make customer_id NOT NULL, drop NOT NULL from customer_name.'
    4 = 'V4 CONTRACT - drop orders.customer_name. Irreversible.'
}

function Show-Schema {
    Write-Host ''
    Write-Host '  orders, right now:' -ForegroundColor White
    if ($Local) {
        Write-Host '    (run .\scripts\db.ps1 to inspect a local Postgres)' -ForegroundColor DarkGray
        return
    }
    docker compose exec -T postgres psql -U zdt -d zdt_migration -c `
        "select column_name, data_type, is_nullable from information_schema.columns where table_schema='public' and table_name='orders' order by ordinal_position"
    docker compose exec -T postgres psql -U zdt -d zdt_migration -c `
        "select version, description, success, installed_on from flyway_schema_history order by installed_rank"
}

try {
    if ($Info -or -not $PSBoundParameters.ContainsKey('Target')) {
        if ($Local) {
            mvn -q -pl db-migrations flyway:info
        } else {
            docker compose run --rm flyway `
                -url=jdbc:postgresql://postgres:5432/zdt_migration?prepareThreshold=0 `
                -user=zdt -password=zdt_secret -connectRetries=30 info
        }
        Show-Schema
        Write-Host ''
        Write-Host '  Apply the next version with:  .\scripts\migrate.ps1 -Target 2' -ForegroundColor DarkGray
        Write-Host ''
        exit 0
    }

    Write-Host ''
    Write-Host "  Migrating to V$Target" -ForegroundColor Cyan
    Write-Host "  $($descriptions[$Target])" -ForegroundColor White
    Write-Host ''

    # V4 is the only genuinely dangerous one, so it asks.
    if ($Target -eq 4) {
        Write-Host '  Before dropping orders.customer_name, all of this must be true:' -ForegroundColor Yellow
        Write-Host '    - BLUE v1 is stopped (it reads that column on every request)' -ForegroundColor Yellow
        Write-Host '    - dual-write is OFF on GREEN' -ForegroundColor Yellow
        Write-Host '    - verification passed and traffic is already on GREEN' -ForegroundColor Yellow
        Write-Host '    - you have a backup' -ForegroundColor Yellow
        Write-Host ''
        $answer = Read-Host '  Type DROP to continue'
        if ($answer -ne 'DROP') { Write-Host '  Cancelled.' -ForegroundColor DarkGray; exit 0 }
        Write-Host ''
    }

    $started = Get-Date

    if ($Local) {
        mvn -pl db-migrations flyway:migrate "-Dflyway.target=$Target"
    } else {
        docker compose run --rm flyway `
            -url=jdbc:postgresql://postgres:5432/zdt_migration?prepareThreshold=0 `
            -user=zdt -password=zdt_secret -connectRetries=30 -cleanDisabled=false `
            "-target=$Target" migrate
    }
    if ($LASTEXITCODE -ne 0) {
        Write-Host ''
        Write-Host '  Migration failed. The schema is unchanged.' -ForegroundColor Red
        exit 1
    }

    $elapsed = [int]((Get-Date) - $started).TotalMilliseconds
    Write-Host ''
    Write-Host "  Applied in ${elapsed}ms." -ForegroundColor Green
    Show-Schema

    Write-Host ''
    Write-Host '  Now go and look at two things:' -ForegroundColor White
    Write-Host '    - the traffic monitor: the failure count did not move' -ForegroundColor DarkGray
    Write-Host '    - the dashboard schema strip: the column list changed under a running app' -ForegroundColor DarkGray
    Write-Host ''
} finally {
    Pop-Location
}

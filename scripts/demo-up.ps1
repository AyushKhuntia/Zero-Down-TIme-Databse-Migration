# ===========================================================================
# Bring up the starting position: Postgres on V1, BLUE serving, Nginx routing.
#
#   .\scripts\demo-up.ps1
#   .\scripts\demo-up.ps1 -Rebuild        force a fresh image build
#
# GREEN is deliberately NOT started here. Deploying it later, while Blue is
# already taking traffic, is phase 02 of the demo.
# ===========================================================================
[CmdletBinding()]
param([switch]$Rebuild)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Push-Location $root

function Step($n, $text) { Write-Host "`n[$n] $text" -ForegroundColor Cyan }
function Ok($text)   { Write-Host "    $text" -ForegroundColor Green }
function Info($text) { Write-Host "    $text" -ForegroundColor DarkGray }

try {
    Write-Host ''
    Write-Host '  Zero-downtime migration demo - starting position' -ForegroundColor White
    Write-Host '  one database, BLUE v1 only, schema at V1' -ForegroundColor DarkGray

    Step 1 'Checking Docker...'
    docker version --format '{{.Server.Version}}' | Out-Null
    if ($LASTEXITCODE -ne 0) {
        Write-Host '    Docker is not running. Start Docker Desktop and try again.' -ForegroundColor Red
        exit 1
    }
    Ok 'docker is up'

    Step 2 'Building and starting postgres, Flyway V1, BLUE and Nginx...'
    Info 'first run pulls images and compiles both modules - a few minutes'
    if ($Rebuild) { docker compose build --no-cache }
    docker compose up -d --build
    if ($LASTEXITCODE -ne 0) { Write-Host '    Compose failed.' -ForegroundColor Red; exit 1 }
    Ok 'containers started'

    Step 3 'Waiting for BLUE to answer on :8081...'
    $deadline = (Get-Date).AddSeconds(180)
    $blue = $null
    while ((Get-Date) -lt $deadline) {
        try {
            $blue = Invoke-RestMethod -Uri 'http://localhost:8081/api/version' -TimeoutSec 3
            break
        } catch {
            Start-Sleep -Seconds 3
            Write-Host '.' -NoNewline -ForegroundColor DarkGray
        }
    }
    Write-Host ''
    if (-not $blue) {
        Write-Host '    BLUE never came up. Logs:' -ForegroundColor Red
        docker compose logs --tail 40 blue
        exit 1
    }
    Ok "$($blue.color) v$($blue.version) is serving"

    Step 4 'Checking the router...'
    try {
        $router = Invoke-RestMethod -Uri 'http://localhost/router/active' -TimeoutSec 5
        Ok "nginx :80 -> $($router.activeTarget)"
    } catch {
        Write-Host "    nginx did not answer: $($_.Exception.Message)" -ForegroundColor Yellow
    }

    Step 5 'Schema state'
    $version = (docker compose exec -T postgres psql -U zdt -d zdt_migration -tAc `
        "select coalesce(max(version), 'none') from flyway_schema_history where success" | Out-String).Trim()
    $columns = (docker compose exec -T postgres psql -U zdt -d zdt_migration -tAc `
        "select string_agg(column_name, ', ' order by ordinal_position) from information_schema.columns where table_schema = 'public' and table_name = 'orders'" | Out-String).Trim()
    Info "flyway version: $version"
    Info "orders columns: $columns"

    Write-Host ''
    Write-Host '  Ready.' -ForegroundColor Green
    Write-Host ''
    Write-Host '  Dashboard        http://localhost/' -ForegroundColor White
    Write-Host '  Active traffic   http://localhost/api/orders'
    Write-Host '  BLUE direct      http://localhost:8081/api/version'
    Write-Host ''
    Write-Host '  Next, in three separate terminals:' -ForegroundColor White
    Write-Host '    1. node scripts\traffic-monitor.js          leave it running' -ForegroundColor DarkGray
    Write-Host '    2. .\scripts\seed-orders.ps1 -Count 100000  give the backfill something to do' -ForegroundColor DarkGray
    Write-Host '    3. .\scripts\migrate.ps1 -Target 2          phase 01: expand' -ForegroundColor DarkGray
    Write-Host ''
} finally {
    Pop-Location
}

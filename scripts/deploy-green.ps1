# ===========================================================================
# Phase 02: deploy GREEN v2 next to a running BLUE.
#
#   .\scripts\deploy-green.ps1
#
# The important thing about this script is what it does NOT do: it never stops,
# restarts or touches BLUE. Two application versions end up running against the
# same database at the same time, which is only possible because V2 is additive
# and neither version migrates on startup.
# ===========================================================================
[CmdletBinding()]
param([switch]$Rebuild)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Push-Location $root

try {
    Write-Host ''
    Write-Host '  Deploying GREEN v2 alongside BLUE v1' -ForegroundColor Cyan
    Write-Host ''

    # Blue's uptime before and after is the proof that it was left alone.
    $blueBefore = $null
    try { $blueBefore = Invoke-RestMethod -Uri 'http://localhost:8081/api/version' -TimeoutSec 3 } catch { }
    if ($blueBefore) {
        Write-Host "    BLUE has been up for $([int]$blueBefore.uptimeSeconds)s" -ForegroundColor DarkGray
    } else {
        Write-Host '    BLUE is not answering on :8081 - start it first with .\scripts\demo-up.ps1' -ForegroundColor Yellow
    }

    # Green needs the expanded schema to be interesting, though it is written to
    # tolerate not having it. Warn rather than block: seeing it cope is useful.
    $columns = (docker compose exec -T postgres psql -U zdt -d zdt_migration -tAc `
        "select count(*) from information_schema.columns where table_schema='public' and table_name='orders' and column_name='customer_id'" | Out-String).Trim()
    if ($columns -ne '1') {
        Write-Host ''
        Write-Host '    orders.customer_id does not exist yet.' -ForegroundColor Yellow
        Write-Host '    GREEN will start and run fine, but it has nothing new to write to.' -ForegroundColor Yellow
        Write-Host '    Apply the expand migration first:  .\scripts\migrate.ps1 -Target 2' -ForegroundColor Yellow
        Write-Host ''
    }

    Write-Host '    Building and starting the green container...' -ForegroundColor Cyan
    if ($Rebuild) { docker compose --profile green build --no-cache green }
    docker compose --profile green up -d --build green
    if ($LASTEXITCODE -ne 0) { Write-Host '    Compose failed.' -ForegroundColor Red; exit 1 }

    Write-Host '    Waiting for GREEN on :8082' -NoNewline -ForegroundColor Cyan
    $deadline = (Get-Date).AddSeconds(180)
    $green = $null
    while ((Get-Date) -lt $deadline) {
        try { $green = Invoke-RestMethod -Uri 'http://localhost:8082/api/version' -TimeoutSec 3; break }
        catch { Start-Sleep -Seconds 3; Write-Host '.' -NoNewline -ForegroundColor DarkGray }
    }
    Write-Host ''
    if (-not $green) {
        Write-Host '    GREEN never came up. Logs:' -ForegroundColor Red
        docker compose logs --tail 40 green
        exit 1
    }

    Write-Host ''
    Write-Host "    $($green.color) v$($green.version) is up" -ForegroundColor Green
    Write-Host "      dual write   $($green.dualWrite)" -ForegroundColor DarkGray
    Write-Host "      read source  $($green.readSource)" -ForegroundColor DarkGray
    Write-Host "      schema seen  $($green.schemaVersion)" -ForegroundColor DarkGray

    $blueAfter = $null
    try { $blueAfter = Invoke-RestMethod -Uri 'http://localhost:8081/api/version' -TimeoutSec 3 } catch { }
    if ($blueAfter -and $blueBefore) {
        Write-Host ''
        Write-Host "    BLUE uptime went $([int]$blueBefore.uptimeSeconds)s -> $([int]$blueAfter.uptimeSeconds)s" -ForegroundColor Green
        Write-Host '    It never restarted, and it is still the deployment taking traffic.' -ForegroundColor DarkGray
    }

    try {
        $router = Invoke-RestMethod -Uri 'http://localhost/router/active' -TimeoutSec 5
        Write-Host ''
        Write-Host "    nginx :80 still -> $($router.activeTarget)" -ForegroundColor Magenta
    } catch { }

    Write-Host ''
    Write-Host '    Exercise GREEN directly, without giving it production traffic:' -ForegroundColor White
    Write-Host '      http://localhost:8082/api/orders' -ForegroundColor DarkGray
    Write-Host '      http://localhost/green/api/admin/verify' -ForegroundColor DarkGray
    Write-Host ''
    Write-Host '    Next: phase 04, the backfill. Press "Start backfill" on the dashboard, or:' -ForegroundColor White
    Write-Host '      Invoke-RestMethod -Method Post "http://localhost:8082/api/admin/backfill/start?batchSize=1000"' -ForegroundColor DarkGray
    Write-Host ''
} finally {
    Pop-Location
}

# ===========================================================================
# THE CUTOVER.
#
#   .\scripts\switch-traffic.ps1 -To green    move production traffic to GREEN
#   .\scripts\switch-traffic.ps1 -To blue     roll back to BLUE
#   .\scripts\switch-traffic.ps1              just report where traffic goes
#
# Three steps, and the middle one is the important one:
#   1. rewrite nginx/active-target.inc  (one line)
#   2. nginx -t                         validate BEFORE applying
#   3. nginx -s reload                  graceful, not a restart
#
# A reload keeps the listening socket open. The master process spawns new
# workers with the new config and lets the old workers drain the requests they
# are already holding. Nothing in flight is dropped - which is why the traffic
# monitor shows zero failures across the switch. `docker compose restart nginx`
# would close the socket and cost you the whole demo.
# ===========================================================================
[CmdletBinding()]
param(
    [ValidateSet('blue', 'green')]
    [string]$To,

    [switch]$Force,

    # Set this when Nginx runs on the host instead of in Docker.
    [switch]$Local
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot

if ($Local) {
    $includeFile = Join-Path $root 'nginx\active-target.local.inc'
    $blueTarget  = '127.0.0.1:8081'
    $greenTarget = '127.0.0.1:8082'
} else {
    $includeFile = Join-Path $root 'nginx\active-target.inc'
    $blueTarget  = 'blue:8081'
    $greenTarget = 'green:8082'
}

function Get-CurrentTarget {
    if (-not (Test-Path $includeFile)) { return $null }
    $line = Select-String -Path $includeFile -Pattern '^\s*set\s+\$active_target\s+"([^"]+)"' |
            Select-Object -First 1
    if ($line) { return $line.Matches[0].Groups[1].Value }
    return $null
}

function Write-Step($text) { Write-Host "  $text" -ForegroundColor Cyan }
function Write-Ok($text)   { Write-Host "  $text" -ForegroundColor Green }
function Write-Warn($text) { Write-Host "  $text" -ForegroundColor Yellow }

$current = Get-CurrentTarget
$currentLabel = if ($current -eq $blueTarget) { 'BLUE v1' }
                elseif ($current -eq $greenTarget) { 'GREEN v2' }
                else { "unknown ($current)" }

# --- report-only mode ------------------------------------------------------
if (-not $To) {
    Write-Host ''
    Write-Host 'Production traffic on http://localhost/api/ currently goes to:' -ForegroundColor White
    Write-Host "  $currentLabel  ->  $current" -ForegroundColor Magenta
    Write-Host ''
    Write-Host 'To move it:  .\scripts\switch-traffic.ps1 -To green'
    Write-Host ''
    exit 0
}

$desired = if ($To -eq 'green') { $greenTarget } else { $blueTarget }
$desiredLabel = if ($To -eq 'green') { 'GREEN v2' } else { 'BLUE v1' }

if ($current -eq $desired) {
    Write-Warn "Traffic is already on $desiredLabel. Nothing to do."
    exit 0
}

Write-Host ''
Write-Host "  $currentLabel  ->  $desiredLabel" -ForegroundColor White
Write-Host ''

# --- the safety gate -------------------------------------------------------
# Moving traffic to GREEN is safe BEFORE the backfill, and this is the subtle
# heart of the whole pattern. GREEN still READS the legacy customer_name column -
# which every row already has - and writes BOTH columns. So it can take traffic
# immediately, and doing so is what makes dual-write meaningful: from this moment
# every new order gets a customer_id, the set of NULL rows can only shrink, and
# BLUE stays a valid rollback target because customer_name is still being written.
#
# Therefore this does NOT wait for the backfill. It only confirms GREEN is in a
# safe-to-serve configuration. The gate that waits for verification lives on the
# read-source flip to NEW (POST /api/admin/flags), because reading the new column
# while rows are unmigrated is the actually-dangerous switch - not this one.
if ($To -eq 'green' -and -not $Force) {
    Write-Step 'Checking GREEN is safe to serve...'
    try {
        $green = Invoke-RestMethod -Uri 'http://localhost:8082/api/version' -TimeoutSec 10
    } catch {
        Write-Host ''
        Write-Host "  Could not reach GREEN on :8082 - $($_.Exception.Message)" -ForegroundColor Red
        Write-Host '  Deploy it first:  .\scripts\deploy-green.ps1' -ForegroundColor Yellow
        Write-Host ''
        exit 1
    }

    if (-not $green.dualWrite) {
        Write-Host ''
        Write-Host '  REFUSING to switch: dual-write is OFF on GREEN.' -ForegroundColor Red
        Write-Host '  With dual-write off, GREEN stops writing orders.customer_name, so BLUE would' -ForegroundColor Red
        Write-Host '  no longer be a valid rollback target. Turn dual-write on before cutting over.' -ForegroundColor Red
        Write-Host ''
        Write-Host '  (In the contract phase, once BLUE is retired on purpose, use -Force.)' -ForegroundColor DarkGray
        Write-Host ''
        exit 1
    }

    if ($green.readSource -eq 'LEGACY') {
        Write-Ok 'GREEN is up, dual-writing, and reading the legacy column - safe to serve now.'
        Write-Host '  Reads keep coming from orders.customer_name until you flip GREEN to NEW after' -ForegroundColor DarkGray
        Write-Host '  verification. Cutting traffic over now does NOT require the backfill to be done.' -ForegroundColor DarkGray
    } else {
        Write-Ok 'GREEN is up, dual-writing, and already reading NEW (verification passed earlier).'
    }
}

# --- 1. rewrite the one line ----------------------------------------------
Write-Step "Rewriting $(Split-Path -Leaf $includeFile) -> $desired"

$content = Get-Content -Path $includeFile -Raw
$updated = [regex]::Replace(
    $content,
    '(?m)^\s*set\s+\$active_target\s+"[^"]*"\s*;\s*$',
    ('set $active_target "{0}";' -f $desired))

if ($updated -eq $content) {
    Write-Host '  Could not find the set $active_target line to rewrite.' -ForegroundColor Red
    exit 1
}
Set-Content -Path $includeFile -Value $updated -NoNewline -Encoding ASCII
Write-Ok 'file written'

# --- 2 & 3. validate, then reload ------------------------------------------
if ($Local) {
    Write-Step 'Validating host Nginx config...'
    & nginx -t
    if ($LASTEXITCODE -ne 0) {
        Write-Host '  Config invalid - NOT reloading. Rolling the file back.' -ForegroundColor Red
        Set-Content -Path $includeFile -Value $content -NoNewline -Encoding ASCII
        exit 1
    }
    Write-Ok 'config valid'

    Write-Step 'Reloading (graceful)...'
    & nginx -s reload
    if ($LASTEXITCODE -ne 0) { Write-Host '  Reload failed.' -ForegroundColor Red; exit 1 }
} else {
    Push-Location $root
    try {
        Write-Step 'Validating config inside the nginx container...'
        docker compose exec -T nginx nginx -t
        if ($LASTEXITCODE -ne 0) {
            Write-Host '  Config invalid - NOT reloading. Rolling the file back.' -ForegroundColor Red
            Set-Content -Path $includeFile -Value $content -NoNewline -Encoding ASCII
            exit 1
        }
        Write-Ok 'config valid'

        Write-Step 'Reloading (graceful, no dropped connections)...'
        docker compose exec -T nginx nginx -s reload
        if ($LASTEXITCODE -ne 0) { Write-Host '  Reload failed.' -ForegroundColor Red; exit 1 }
    } finally {
        Pop-Location
    }
}
Write-Ok 'reloaded'

# --- prove it -------------------------------------------------------------
Start-Sleep -Milliseconds 400
Write-Host ''
try {
    $router = Invoke-RestMethod -Uri 'http://localhost/router/active' -TimeoutSec 5
    Write-Host "  Nginx reports active target: $($router.activeTarget)" -ForegroundColor Magenta
} catch {
    Write-Warn "Could not read /router/active: $($_.Exception.Message)"
}
try {
    $served = Invoke-RestMethod -Uri 'http://localhost/api/version' -TimeoutSec 5
    Write-Host "  http://localhost/api/ is now served by: $($served.color) v$($served.version)" -ForegroundColor Magenta
    Write-Host "  that process has been up for $([int]$served.uptimeSeconds)s - it was not restarted" -ForegroundColor DarkGray
} catch {
    Write-Warn "Could not read /api/version: $($_.Exception.Message)"
}

Write-Host ''
Write-Ok "Traffic is on $desiredLabel."
if ($To -eq 'green') {
    Write-Host '  BLUE is still running on :8081. Leave it there - it is the rollback path.' -ForegroundColor DarkGray
    Write-Host '  Roll back any time with:  .\scripts\switch-traffic.ps1 -To blue' -ForegroundColor DarkGray
}
Write-Host ''

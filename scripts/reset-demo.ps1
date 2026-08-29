# ===========================================================================
# Back to the starting position, so you can rehearse the demo again.
#
#   .\scripts\reset-demo.ps1              wipe the data, reapply V1, restart BLUE
#   .\scripts\reset-demo.ps1 -Full        also remove images and the volume
#
# Deletes the database volume, so it is destructive by design.
# ===========================================================================
[CmdletBinding()]
param([switch]$Full, [switch]$Yes)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Push-Location $root

try {
    Write-Host ''
    Write-Host '  This deletes every order, every customer, and the schema history.' -ForegroundColor Yellow
    if (-not $Yes) {
        $answer = Read-Host '  Type RESET to continue'
        if ($answer -ne 'RESET') { Write-Host '  Cancelled.' -ForegroundColor DarkGray; exit 0 }
    }

    Write-Host ''
    Write-Host '  [1] Stopping everything and removing the database volume...' -ForegroundColor Cyan
    docker compose --profile green down -v

    # Put the router back on BLUE, or the next run starts halfway through.
    Write-Host '  [2] Pointing Nginx back at BLUE...' -ForegroundColor Cyan
    $inc = Join-Path $root 'nginx\active-target.inc'
    $content = Get-Content -Path $inc -Raw
    $reset = [regex]::Replace($content,
        '(?m)^\s*set\s+\$active_target\s+"[^"]*"\s*;\s*$',
        'set $active_target "blue:8081";')
    Set-Content -Path $inc -Value $reset -NoNewline -Encoding ASCII

    $localInc = Join-Path $root 'nginx\active-target.local.inc'
    if (Test-Path $localInc) {
        $localContent = Get-Content -Path $localInc -Raw
        $localReset = [regex]::Replace($localContent,
            '(?m)^\s*set\s+\$active_target\s+"[^"]*"\s*;\s*$',
            'set $active_target "127.0.0.1:8081";')
        Set-Content -Path $localInc -Value $localReset -NoNewline -Encoding ASCII
    }

    if ($Full) {
        Write-Host '  [3] Removing built images...' -ForegroundColor Cyan
        docker image rm zdt/order-service-v1:1.0.0 zdt/order-service-v2:2.0.0 2>$null | Out-Null
    }

    Write-Host '  [4] Starting the starting position again...' -ForegroundColor Cyan
    docker compose up -d --build
    if ($LASTEXITCODE -ne 0) { Write-Host '  Compose failed.' -ForegroundColor Red; exit 1 }

    Write-Host '  [5] Waiting for BLUE' -NoNewline -ForegroundColor Cyan
    $deadline = (Get-Date).AddSeconds(180)
    $blue = $null
    while ((Get-Date) -lt $deadline) {
        try { $blue = Invoke-RestMethod -Uri 'http://localhost:8081/api/version' -TimeoutSec 3; break }
        catch { Start-Sleep -Seconds 3; Write-Host '.' -NoNewline -ForegroundColor DarkGray }
    }
    Write-Host ''

    if ($blue) {
        Write-Host ''
        Write-Host '  Reset. Schema is at V1, BLUE is serving, GREEN does not exist.' -ForegroundColor Green
        Write-Host '  Reseed with:  .\scripts\seed-orders.ps1 -Count 100000' -ForegroundColor DarkGray
        Write-Host ''
    } else {
        Write-Host '  BLUE did not come back up. Check: docker compose logs blue' -ForegroundColor Red
    }
} finally {
    Pop-Location
}

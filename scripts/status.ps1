# ===========================================================================
# The whole state of the migration, in one screen of text.
#
#   .\scripts\status.ps1
#   .\scripts\status.ps1 -Watch      refresh every 2 seconds
#
# The dashboard is nicer to look at, but this is what you want in a terminal
# next to the traffic monitor while you narrate a demo.
# ===========================================================================
[CmdletBinding()]
param([switch]$Watch)

$ErrorActionPreference = 'Continue'
$ProgressPreference = 'SilentlyContinue'

function Try-Get($url, $timeout = 3) {
    try { return Invoke-RestMethod -Uri $url -TimeoutSec $timeout } catch { return $null }
}

function Line($label, $value, $color = 'White') {
    Write-Host ("  {0,-22}" -f $label) -NoNewline -ForegroundColor DarkGray
    Write-Host $value -ForegroundColor $color
}

function Show-Status {
    $router  = Try-Get 'http://localhost/router/active'
    $blue    = Try-Get 'http://localhost:8081/api/version'
    $green   = Try-Get 'http://localhost:8082/api/version'
    $monitor = Try-Get 'http://localhost:9000/stats' 2

    Write-Host ''
    Write-Host '  ZERO-DOWNTIME MIGRATION STATUS' -ForegroundColor Cyan
    Write-Host ('  ' + ('-' * 62)) -ForegroundColor DarkGray

    # --- deployments -------------------------------------------------------
    if ($router) {
        # Compare against the target nginx reports, not the word "green": in local
        # mode both targets are loopback ports and neither contains the word.
        $onGreen = $router.activeTarget -eq $router.greenTarget
        Line 'nginx :80 routes to' $router.activeTarget $(if ($onGreen) { 'Green' } else { 'Blue' })
    } else {
        Line 'nginx :80' 'not reachable' 'Yellow'
    }

    if ($blue)  { Line 'BLUE  v1 :8081' "up, $([int]$blue.uptimeSeconds)s uptime" 'Green' }
    else        { Line 'BLUE  v1 :8081' 'down' 'DarkGray' }

    if ($green) { Line 'GREEN v2 :8082' "up, $([int]$green.uptimeSeconds)s uptime" 'Green' }
    else        { Line 'GREEN v2 :8082' 'not deployed yet' 'DarkGray' }

    if (-not $green) {
        Write-Host ''
        Write-Host '  Deploy GREEN to see the schema and migration state:' -ForegroundColor DarkGray
        Write-Host '    .\scripts\deploy-green.ps1' -ForegroundColor DarkGray
        Write-Host ''
        return
    }

    # --- schema ------------------------------------------------------------
    Write-Host ''
    Write-Host '  SCHEMA' -ForegroundColor Cyan
    $schema = Try-Get 'http://localhost:8082/api/admin/schema' 5
    if ($schema) {
        Line 'flyway version' $schema.schemaVersion
        Line 'orders columns' ($schema.orderColumns -join ', ')
        Line 'customer_name' $(
            if (-not $schema.customerNameColumn) { 'DROPPED' }
            elseif ($schema.customerNameNullable) { 'present, nullable (safe to drop)' }
            else { 'present, NOT NULL (still required)' })
        Line 'customer_id' $(
            if (-not $schema.customerIdColumn) { 'does not exist - run migrate.ps1 -Target 2' }
            elseif ($schema.customerIdNullable) { 'present, nullable' }
            else { 'present, NOT NULL' })
        Line 'foreign key' $(if ($schema.customerForeignKey) { 'enforced' } else { 'not yet' })
    }

    # --- flags -------------------------------------------------------------
    Write-Host ''
    Write-Host '  WRITE PATH' -ForegroundColor Cyan
    Line 'dual write' $(if ($green.dualWrite) { 'ON - writing both columns' } else { 'OFF - customer_id only' })
    Line 'reads names from' $(if ($green.readSource -eq 'NEW') { 'customers.name' } else { 'orders.customer_name' })

    # --- data --------------------------------------------------------------
    Write-Host ''
    Write-Host '  DATA' -ForegroundColor Cyan
    $stats = Try-Get 'http://localhost:8082/api/stats' 8
    if ($stats) {
        Line 'total orders' $stats.totalOrders.ToString('N0')
        Line 'with customer_id' $stats.ordersWithCustomerId.ToString('N0') 'Green'
        $remainingColor = if ($stats.ordersWithoutCustomerId -eq 0) { 'Green' } else { 'Yellow' }
        Line 'still name-only' $stats.ordersWithoutCustomerId.ToString('N0') $remainingColor
        Line 'customers extracted' $stats.customers.ToString('N0')
        Line 'migrated' ("{0}%" -f $stats.percentMigrated)
    }

    # --- backfill ----------------------------------------------------------
    $backfill = Try-Get 'http://localhost:8082/api/admin/backfill/status' 5
    if ($backfill -and $backfill.state -ne 'IDLE') {
        Write-Host ''
        Write-Host '  BACKFILL' -ForegroundColor Cyan
        Line 'state' $backfill.state
        Line 'progress' ("{0:N2}%  {1} updated, {2} remaining" -f `
            $backfill.percentComplete, $backfill.processed.ToString('N0'), $backfill.remaining.ToString('N0'))
        Line 'batches' ("{0} x {1}" -f $backfill.batches, $backfill.batchSize)
        if ($backfill.rowsPerSecond) { Line 'rate' ("{0:N0} rows/s" -f $backfill.rowsPerSecond) }
        if ($null -ne $backfill.etaSeconds) { Line 'eta' "$($backfill.etaSeconds)s" }
    }

    # --- traffic -----------------------------------------------------------
    if ($monitor) {
        Write-Host ''
        Write-Host '  TRAFFIC (since the monitor started)' -ForegroundColor Cyan
        Line 'requests sent' $monitor.sent.ToString('N0')
        Line 'failed' $monitor.failed.ToString('N0') $(if ($monitor.failed -eq 0) { 'Green' } else { 'Red' })
        Line 'total outage' "$($monitor.outageMs) ms" $(if ($monitor.outageMs -eq 0) { 'Green' } else { 'Red' })
        Line 'p95 latency' "$($monitor.latencyP95Ms) ms"
        $served = ($monitor.byDeployment.PSObject.Properties | ForEach-Object { "$($_.Name)=$($_.Value)" }) -join '  '
        if ($served) { Line 'served by' $served }
    }

    # --- the gate ----------------------------------------------------------
    Write-Host ''
    Write-Host '  CUTOVER GATE' -ForegroundColor Cyan
    $verify = Try-Get 'http://localhost:8082/api/admin/verify' 20
    if ($verify) {
        Line 'verdict' $(if ($verify.safeToCutOver) { 'SAFE TO CUT OVER' } else { 'DO NOT CUT OVER' }) `
            $(if ($verify.safeToCutOver) { 'Green' } else { 'Red' })
        Line 'summary' $verify.summary
        foreach ($check in $verify.gatingChecks) {
            $color = switch ($check.status) { 'PASS' { 'Green' } 'FAIL' { 'Red' } default { 'DarkGray' } }
            Write-Host ("    [{0,-7}] {1}" -f $check.status, $check.name) -ForegroundColor $color
        }
    }

    # --- next --------------------------------------------------------------
    $phase = Try-Get 'http://localhost:8082/api/admin/phase' 5
    if ($phase) {
        Write-Host ''
        Write-Host '  NEXT' -ForegroundColor Cyan
        Line 'phase' "$($phase.code) - $($phase.title)"
        Line 'do this' $phase.nextAction 'White'
    }
    Write-Host ''
}

if ($Watch) {
    while ($true) { Clear-Host; Show-Status; Start-Sleep -Seconds 2 }
} else {
    Show-Status
}

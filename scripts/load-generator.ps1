# ===========================================================================
# Load generator - PowerShell fallback for machines without Node.
#
#   .\scripts\load-generator.ps1
#   .\scripts\load-generator.ps1 -Rps 20 -DurationSeconds 600
#
# Does the same job as scripts/traffic-monitor.js (which is better - it also
# exposes counters to the dashboard on :9000). Use this one only if `node -v`
# fails on your machine.
#
# Leave it running for the entire demo. Ctrl+C prints the final report.
# ===========================================================================
[CmdletBinding()]
param(
    [string]$BaseUrl = 'http://localhost',
    [int]$Rps = 5,
    [int]$DurationSeconds = 3600
)

$ErrorActionPreference = 'Continue'
$ProgressPreference = 'SilentlyContinue'

$names = @(
    'Ayush Sharma', 'Rahul Verma', 'Amit Patel', 'Priya Nair', 'Sneha Iyer',
    'Vikram Singh', 'Neha Gupta', 'Arjun Reddy', 'Kavya Menon', 'Rohit Joshi',
    'Ananya Bose', 'Karthik Rao', 'Divya Pillai', 'Manish Khanna', 'Ritu Desai'
)

$sent = 0; $ok = 0; $failed = 0
$byDeployment = @{}
$failures = New-Object System.Collections.ArrayList
$latencies = New-Object System.Collections.ArrayList
$lastDeployment = $null
$switchNotes = New-Object System.Collections.ArrayList

$delayMs = [Math]::Max(1, [int](1000 / $Rps))
$startedAt = Get-Date
$endAt = $startedAt.AddSeconds($DurationSeconds)

Write-Host ''
Write-Host "Load generator -> $BaseUrl/api/orders at ~$Rps req/s" -ForegroundColor Cyan
Write-Host 'Leave this running for the whole demo. Ctrl+C for the final report.' -ForegroundColor DarkGray
Write-Host ''

try {
    while ((Get-Date) -lt $endAt) {
        $isWrite = ($sent % 3) -ne 2
        $sent++
        $sw = [System.Diagnostics.Stopwatch]::StartNew()

        try {
            if ($isWrite) {
                $body = @{
                    customerName = $names[(Get-Random -Maximum $names.Count)]
                    amount       = [Math]::Round((Get-Random -Minimum 100 -Maximum 5000) + 0.99, 2)
                } | ConvertTo-Json -Compress

                $response = Invoke-RestMethod -Method Post -Uri "$BaseUrl/api/orders" `
                    -ContentType 'application/json' -Body $body -TimeoutSec 5
            } else {
                $response = Invoke-RestMethod -Method Get -Uri "$BaseUrl/api/orders?limit=5" -TimeoutSec 5
            }

            $sw.Stop()
            [void]$latencies.Add($sw.ElapsedMilliseconds)
            $ok++

            $first = if ($response -is [array]) { $response[0] } else { $response }
            $deployment = if ($first -and $first.servedBy) { $first.servedBy } else { $null }

            if ($deployment) {
                if (-not $byDeployment.ContainsKey($deployment)) { $byDeployment[$deployment] = 0 }
                $byDeployment[$deployment]++

                if ($lastDeployment -and $deployment -ne $lastDeployment) {
                    $note = "$lastDeployment -> $deployment at request $sent ($failed failed so far)"
                    [void]$switchNotes.Add($note)
                    Write-Host ''
                    Write-Host "  >> traffic moved: $note" -ForegroundColor Magenta
                    Write-Host ''
                }
                $lastDeployment = $deployment
            }
        } catch {
            $sw.Stop()
            $failed++
            $reason = "$(Get-Date -Format o)  $($_.Exception.Message)"
            [void]$failures.Add($reason)
            if ($failures.Count -gt 20) { $failures.RemoveAt(0) }
        }

        if ($sent % $Rps -eq 0) {
            $p95 = if ($latencies.Count -gt 0) {
                $sorted = $latencies | Sort-Object
                $sorted[[Math]::Min($sorted.Count - 1, [int]($sorted.Count * 0.95))]
            } else { 0 }
            $flag = if ($failed -eq 0) { 'no failures' } else { "$failed FAILED" }
            $serving = if ($lastDeployment) { $lastDeployment } else { 'unknown' }
            Write-Host ("`r  sent {0,6}  ok {1,6}  {2,-14}  p95 {3,4}ms  serving {4,-10}" `
                -f $sent, $ok, $flag, $p95, $serving) -NoNewline
        }

        Start-Sleep -Milliseconds $delayMs
    }
} finally {
    $seconds = [Math]::Max(1, [int]((Get-Date) - $startedAt).TotalSeconds)
    $availability = [Math]::Round(($ok / [Math]::Max(1, $sent)) * 100, 3)
    $p50 = 0; $p95 = 0
    if ($latencies.Count -gt 0) {
        $sorted = $latencies | Sort-Object
        $p50 = $sorted[[int]($sorted.Count * 0.5)]
        $p95 = $sorted[[Math]::Min($sorted.Count - 1, [int]($sorted.Count * 0.95))]
    }

    Write-Host ''
    Write-Host ''
    Write-Host '=====================  ZERO-DOWNTIME REPORT  =====================' -ForegroundColor Cyan
    Write-Host ("  duration            {0}s" -f $seconds)
    Write-Host ("  requests sent       {0}" -f $sent)
    Write-Host ("  succeeded           {0}" -f $ok)
    $color = if ($failed -eq 0) { 'Green' } else { 'Red' }
    Write-Host ("  failed              {0}" -f $failed) -ForegroundColor $color
    Write-Host ("  availability        {0}%" -f $availability) -ForegroundColor $color
    Write-Host ("  latency p50 / p95   {0}ms / {1}ms" -f $p50, $p95)
    Write-Host ("  served by           {0}" -f (($byDeployment.GetEnumerator() |
        ForEach-Object { "$($_.Key)=$($_.Value)" }) -join ', '))
    if ($switchNotes.Count -gt 0) {
        Write-Host '  traffic switches'
        $switchNotes | ForEach-Object { Write-Host "     $_" }
    }
    if ($failures.Count -gt 0) {
        Write-Host '  most recent failures'
        $failures | Select-Object -Last 5 | ForEach-Object { Write-Host "     $_" -ForegroundColor Red }
    }
    Write-Host '==================================================================' -ForegroundColor Cyan
    Write-Host ''
}

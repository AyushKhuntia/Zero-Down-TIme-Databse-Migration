$ErrorActionPreference = 'Stop'

Write-Host "Starting end-to-end test..."

Write-Host "1. Resetting environment..."
.\scripts\reset-demo.ps1 -Yes

Write-Host "2. Starting environment..."
.\scripts\demo-up.ps1

Write-Host "3. Starting traffic monitor..."
$TrafficProcess = Start-Process node -ArgumentList "scripts\traffic-monitor.js", "--rps", "20" -PassThru -NoNewWindow

Write-Host "4. Seeding 100,000 orders..."
.\scripts\seed-orders.ps1 -Count 100000

Write-Host "5. Running Target 2 (Expand)..."
.\scripts\migrate.ps1 -Target 2

Write-Host "6. Deploying GREEN..."
.\scripts\deploy-green.ps1

Write-Host "7. Switching traffic to GREEN..."
.\scripts\switch-traffic.ps1 -To green

Write-Host "8. Starting backfill..."
Invoke-RestMethod -Method Post -Uri "http://localhost:8082/api/admin/backfill/start?batchSize=1000&throttleMs=5" | Out-Null

Write-Host "Waiting for backfill to finish..."
while ($true) {
    $verify = Invoke-RestMethod http://localhost:8082/api/admin/verify
    if ($verify.overall -eq 'SUCCESS') {
        Write-Host "Backfill complete!"
        break
    }
    Write-Host "Still waiting... ($($verify.ordersWithCustomerId) / $($verify.totalOrders))"
    Start-Sleep -Seconds 3
}

Write-Host "9. Flipping reads to NEW..."
Invoke-RestMethod -Method Post -Uri http://localhost:8082/api/admin/flags -ContentType application/json -Body '{"readSource":"NEW"}' | Out-Null

Write-Host "10. Stopping BLUE..."
docker compose stop blue

Write-Host "11. Running Target 3 (Enforce)..."
.\scripts\migrate.ps1 -Target 3

Write-Host "12. Disabling dual write..."
Invoke-RestMethod -Method Post -Uri http://localhost:8082/api/admin/flags -ContentType application/json -Body '{"dualWriteEnabled":false}' | Out-Null

Write-Host "13. Running Target 4 (Contract)..."
Write-Output "DROP" | .\scripts\migrate.ps1 -Target 4

Write-Host "14. Stopping traffic monitor to get report..."
Stop-Process -Id $TrafficProcess.Id

Write-Host "Test complete!"

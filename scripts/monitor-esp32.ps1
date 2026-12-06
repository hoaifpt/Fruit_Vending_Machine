# Continuously reconnect to the ESP32 serial monitor.
# Usage: powershell -ExecutionPolicy Bypass -File scripts\monitor-esp32.ps1 -Port COM3
param(
    [string]$Port = 'COM3',
    [int]$Baud = 115200,
    [int]$RetryMilliseconds = 500
)

$pio = Join-Path $env:USERPROFILE '.platformio\penv\Scripts\pio.exe'
if (-not (Test-Path -LiteralPath $pio)) {
    Write-Error "PlatformIO executable not found: $pio"
    exit 1
}

Write-Host "Monitoring $Port at $Baud baud. Press Ctrl+C to stop." -ForegroundColor Green
while ($true) {
    & $pio device monitor -p $Port -b $Baud
    if ($LASTEXITCODE -ne 0) {
        Write-Warning "Serial monitor exited with code $LASTEXITCODE; retrying..."
    }
    Start-Sleep -Milliseconds $RetryMilliseconds
}

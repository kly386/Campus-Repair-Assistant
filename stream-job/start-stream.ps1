# Start the Flink stream job in background (keeps running after terminal closes)
# Usage: right-click "Run with PowerShell", or  .\start-stream.ps1
$ErrorActionPreference = 'Stop'
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $here

$jar = Get-ChildItem -Path (Join-Path $here 'target') -Filter 'stream-job-*.jar' -ErrorAction SilentlyContinue |
    Where-Object { $_.Name -notlike 'original-*' } | Select-Object -First 1
if (-not $jar) {
    Write-Host 'jar not found, building...'
    & mvn -q -DskipTests package
    $jar = Get-ChildItem -Path (Join-Path $here 'target') -Filter 'stream-job-*.jar' |
        Where-Object { $_.Name -notlike 'original-*' } | Select-Object -First 1
}

$pidFile = Join-Path $here 'stream.pid'
if (Test-Path $pidFile) {
    $oldPid = [int](Get-Content $pidFile)
    if (Get-Process -Id $oldPid -ErrorAction SilentlyContinue) {
        Write-Host "Stream job already running (PID=$oldPid). Run .\stop-stream.ps1 first to restart."
        return
    }
}

$logDir = Join-Path $here 'logs'
New-Item -ItemType Directory -Force -Path $logDir | Out-Null
$outLog = Join-Path $logDir 'stream.log'
$errLog = Join-Path $logDir 'stream.err.log'

$proc = Start-Process -FilePath 'java' -ArgumentList "-jar `"$($jar.FullName)`" --source=generator --window-seconds=10 --timeout-minutes=1" -RedirectStandardOutput $outLog -RedirectStandardError $errLog -WindowStyle Hidden -PassThru

$proc.Id | Set-Content $pidFile
Write-Host "Stream job started in background (PID=$($proc.Id))"
Write-Host "Log: $outLog"
Write-Host "Open http://localhost:5173/stream to see live data."

# Stop the background Flink stream job AND the Kafka container.
# Usage: .\stop-real-stream.ps1
$ErrorActionPreference = 'Stop'
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$root = Split-Path -Parent $here

# Make sure the docker CLI is on PATH (see start-real-stream.ps1).
$dockerBin = 'C:\Program Files\Docker\Docker\resources\bin'
if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
    if (Test-Path (Join-Path $dockerBin 'docker.exe')) {
        $env:Path = "$dockerBin;$env:Path"
    }
}

# 1) stop Flink
$pidFile = Join-Path $here 'stream.pid'
if (Test-Path $pidFile) {
    $p = [int](Get-Content $pidFile)
    if (Get-Process -Id $p -ErrorAction SilentlyContinue) {
        Stop-Process -Id $p -Force
        Write-Host "Stream job stopped (PID=$p)"
    } else {
        Write-Host "Process not found (PID=$p)"
    }
    Remove-Item $pidFile -Force
} else {
    Write-Host 'stream.pid not found, stream job is not running in background'
}

# 2) stop Kafka
Write-Host 'Stopping Kafka ...'
$composeFile = Join-Path $root 'docker-compose.yml'
docker compose -f $composeFile --profile stream stop kafka
Write-Host 'Kafka stopped.'

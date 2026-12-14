# Start Kafka + Flink stream job (real data chain) in background.
# Usage: right-click "Run with PowerShell", or  .\start-real-stream.ps1
# What it does:
#   1) starts Kafka via docker compose --profile stream up -d kafka
#   2) builds the jar if missing
#   3) starts Flink in kafka mode (consumes campus-order-event + campus-track-event)
# Remember: also set STREAM_ENABLED=true when starting the backend, otherwise
#           the backend won't publish any event to Kafka.
# For evaluation-event Kafka chain, also set EVALUATION_MQ_ENABLED=true
# when starting the backend (default false keeps synchronous fallback).
$ErrorActionPreference = 'Stop'
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$root = Split-Path -Parent $here
Set-Location $here

# Make sure the docker CLI is on PATH. Docker Desktop sometimes fails to
# refresh PATH, so the `docker` command is not recognized even when it is installed.
$dockerBin = 'C:\Program Files\Docker\Docker\resources\bin'
if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
    if (Test-Path (Join-Path $dockerBin 'docker.exe')) {
        $env:Path = "$dockerBin;$env:Path"
        Write-Host "Added $dockerBin to PATH"
    } else {
        Write-Host 'docker.exe not found. Please install Docker Desktop first.'
        return
    }
}

Write-Host '=== [1/3] Starting Kafka ... ==='
$composeFile = Join-Path $root 'docker-compose.yml'
docker compose -f $composeFile --profile stream up -d kafka
if ($LASTEXITCODE -ne 0) {
    Write-Host 'Failed to start Kafka. Is Docker Desktop running?'
    return
}
Write-Host 'Kafka is up on localhost:9092'

# Create the two topics up-front (idempotent). Flink's Kafka source fails at
# startup if the topic does not exist yet, even with auto-create enabled.
Write-Host 'Creating topics (if not exist) ...'
Start-Sleep -Seconds 8
$kafkaBin = '/opt/bitnami/kafka/bin/kafka-topics.sh'
docker exec campus-repair-kafka sh -c "$kafkaBin --bootstrap-server localhost:9092 --create --if-not-exists --topic campus-order-event --partitions 1 --replication-factor 1" | Out-Null
# 埋点 topic 使用 3 分区：同一 userId 仍固定进同一分区（保序），多分区用于并发消费与堆积治理
docker exec campus-repair-kafka sh -c "$kafkaBin --bootstrap-server localhost:9092 --create --if-not-exists --topic campus-track-event --partitions 3 --replication-factor 1" | Out-Null
# 评价事件 topic（key=orderId）与死信队列（重试耗尽后归档）
docker exec campus-repair-kafka sh -c "$kafkaBin --bootstrap-server localhost:9092 --create --if-not-exists --topic campus-evaluation-event --partitions 3 --replication-factor 1" | Out-Null
docker exec campus-repair-kafka sh -c "$kafkaBin --bootstrap-server localhost:9092 --create --if-not-exists --topic campus-evaluation-event-DLQ --partitions 1 --replication-factor 1" | Out-Null
Write-Host 'Topics ready: campus-order-event, campus-track-event, campus-evaluation-event, campus-evaluation-event-DLQ'

Write-Host '=== [2/3] Preparing jar ... ==='
$jar = Get-ChildItem -Path (Join-Path $here 'target') -Filter 'stream-job-*.jar' -ErrorAction SilentlyContinue |
    Where-Object { $_.Name -notlike 'original-*' } | Select-Object -First 1
if (-not $jar) {
    Write-Host 'jar not found, building...'
    & mvn -q -DskipTests package
    $jar = Get-ChildItem -Path (Join-Path $here 'target') -Filter 'stream-job-*.jar' |
        Where-Object { $_.Name -notlike 'original-*' } | Select-Object -First 1
}

Write-Host '=== [3/3] Starting Flink (kafka mode) ... ==='
$pidFile = Join-Path $here 'stream.pid'
if (Test-Path $pidFile) {
    $oldPid = [int](Get-Content $pidFile)
    if (Get-Process -Id $oldPid -ErrorAction SilentlyContinue) {
        Write-Host "Stream job already running (PID=$oldPid). Run .\stop-real-stream.ps1 first to restart."
        return
    }
}

$logDir = Join-Path $here 'logs'
New-Item -ItemType Directory -Force -Path $logDir | Out-Null
$outLog = Join-Path $logDir 'stream.log'
$errLog = Join-Path $logDir 'stream.err.log'

# wait a moment for Kafka to be fully ready before Flink connects
Start-Sleep -Seconds 5

$proc = Start-Process -FilePath 'java' -ArgumentList "-jar `"$($jar.FullName)`" --source=kafka --kafka-bootstrap=localhost:9092 --window-seconds=10 --timeout-minutes=30" -RedirectStandardOutput $outLog -RedirectStandardError $errLog -WindowStyle Hidden -PassThru

$proc.Id | Set-Content $pidFile
Write-Host "Stream job started in kafka mode (PID=$($proc.Id))"
Write-Host "Log: $outLog"
Write-Host 'Done. Now restart the backend with STREAM_ENABLED=true to publish real events.'

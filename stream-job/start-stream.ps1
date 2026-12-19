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

# 本机默认连接 docker compose 的 mysql-master（13306），可用环境变量覆盖
$dbHost = if ($env:DB_HOST) { $env:DB_HOST } else { '127.0.0.1' }
$dbPort = if ($env:DB_PORT) { $env:DB_PORT } else { '13306' }
$env:JDBC_URL = if ($env:JDBC_URL) { $env:JDBC_URL } else {
    "jdbc:mysql://${dbHost}:${dbPort}/campus_repair?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true"
}
$env:DB_USERNAME = if ($env:DB_USERNAME) { $env:DB_USERNAME } else { 'root' }
$env:DB_PASSWORD = if ($env:DB_PASSWORD) { $env:DB_PASSWORD } else { 'ChangeMe_123' }

# PATH 里的 java 可能是无效的 Oracle 存根，优先使用 JAVA_HOME
$javaExe = if ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME 'bin\java.exe'))) {
    Join-Path $env:JAVA_HOME 'bin\java.exe'
} else {
    'java'
}

$proc = Start-Process -FilePath $javaExe -ArgumentList "-jar `"$($jar.FullName)`" --source=generator --window-seconds=10 --timeout-minutes=1" -RedirectStandardOutput $outLog -RedirectStandardError $errLog -WindowStyle Hidden -PassThru

$proc.Id | Set-Content $pidFile
Write-Host "Stream job started in background (PID=$($proc.Id))"
Write-Host "JDBC: $env:JDBC_URL"
Write-Host "Log: $outLog"
Write-Host "Open http://localhost:5173/stream to see live data."

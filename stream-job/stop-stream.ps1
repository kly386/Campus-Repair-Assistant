# Stop the background Flink stream job
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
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

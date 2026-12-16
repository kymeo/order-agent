#!/usr/bin/env pwsh
$ErrorActionPreference = 'SilentlyContinue'

$repoRoot = Split-Path -Parent $PSScriptRoot
Set-Location $repoRoot

$dockerCmd = Get-Command docker -ErrorAction SilentlyContinue
if ($dockerCmd) {
    docker compose down
}

$pgData = Join-Path $repoRoot '.local-runtime\pgdata'
if (Test-Path (Join-Path $pgData 'postmaster.pid')) {
    & pg_ctl -D $pgData stop -m fast | Out-Null
    Write-Host '[infra] Stopped local PostgreSQL'
}

Get-Process -Name 'redis-server' -ErrorAction SilentlyContinue | Stop-Process -Force
Write-Host '[infra] Stopped local Redis (if running)'

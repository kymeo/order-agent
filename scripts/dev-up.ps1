#!/usr/bin/env pwsh
$ErrorActionPreference = 'Stop'

$repoRoot = Split-Path -Parent $PSScriptRoot
Set-Location $repoRoot

# Load .env into current process if present (never committed)
$envFile = Join-Path $repoRoot '.env'
if (Test-Path $envFile) {
    Get-Content $envFile | ForEach-Object {
        $line = $_.Trim()
        if ($line -and -not $line.StartsWith('#') -and $line.Contains('=')) {
            $idx = $line.IndexOf('=')
            $k = $line.Substring(0, $idx).Trim()
            $v = $line.Substring($idx + 1).Trim()
            if (-not [Environment]::GetEnvironmentVariable($k)) {
                [Environment]::SetEnvironmentVariable($k, $v, 'Process')
            }
        }
    }
}

$pgPort = if ($env:POSTGRES_PORT) { $env:POSTGRES_PORT } else { '5432' }
$pgDb = if ($env:POSTGRES_DB) { $env:POSTGRES_DB } else { 'order_agent' }
$pgUser = if ($env:POSTGRES_USER) { $env:POSTGRES_USER } else { 'order_agent' }
$pgPass = if ($env:POSTGRES_PASSWORD) { $env:POSTGRES_PASSWORD } else { 'order_agent_dev' }
$redisPort = if ($env:REDIS_PORT) { $env:REDIS_PORT } else { '6379' }

function Test-TcpPort([int]$port) {
    try {
        $client = New-Object System.Net.Sockets.TcpClient
        $ar = $client.BeginConnect('127.0.0.1', $port, $null, $null)
        $ok = $ar.AsyncWaitHandle.WaitOne(400)
        if ($ok) { $client.EndConnect($ar) }
        $client.Close()
        return $ok
    } catch { return $false }
}

$dockerCmd = Get-Command docker -ErrorAction SilentlyContinue
if ($dockerCmd) {
    Write-Host '[infra] Starting PostgreSQL (pgvector) & Redis via docker compose...'
    docker compose up -d
} else {
    Write-Host '[infra] Docker unavailable; checking native local PostgreSQL & Redis...'
    $runtimeDir = Join-Path $repoRoot '.local-runtime'
    New-Item -ItemType Directory -Force -Path $runtimeDir | Out-Null

    if (-not (Test-TcpPort ([int]$pgPort))) {
        $pgData = Join-Path $runtimeDir 'pgdata'
        $pgLog = Join-Path $runtimeDir 'postgres.log'
        if (-not (Test-Path (Join-Path $pgData 'PG_VERSION'))) {
            Write-Host "[infra] Initializing local PostgreSQL cluster at .local-runtime/pgdata..."
            & initdb -D $pgData -U postgres -E UTF8 --no-locale | Out-Null
            Add-Content -Path (Join-Path $pgData 'postgresql.conf') -Value "`nport = $pgPort`nlisten_addresses = '127.0.0.1'"
        }
        # Detached launch: piping pg_ctl output makes the shell hang (postgres inherits the pipe handle on Windows)
        Start-Process -FilePath 'pg_ctl' -ArgumentList @('-D', $pgData, '-l', $pgLog, 'start') -WindowStyle Hidden
        $deadline = (Get-Date).AddSeconds(30)
        while (-not (Test-TcpPort ([int]$pgPort)) -and (Get-Date) -lt $deadline) { Start-Sleep -Milliseconds 500 }
        if (-not (Test-TcpPort ([int]$pgPort))) { throw "PostgreSQL failed to start; see $pgLog" }
        $env:PGPASSWORD = $pgPass
        $roleExists = "$(& psql -h 127.0.0.1 -p $pgPort -U postgres -tAc "SELECT 1 FROM pg_roles WHERE rolname='$pgUser'")".Trim()
        if ($roleExists -ne '1') {
            & psql -h 127.0.0.1 -p $pgPort -U postgres -c "CREATE ROLE $pgUser WITH LOGIN SUPERUSER PASSWORD '$pgPass';" | Out-Null
        }
        $dbExists = "$(& psql -h 127.0.0.1 -p $pgPort -U postgres -tAc "SELECT 1 FROM pg_database WHERE datname='$pgDb'")".Trim()
        if ($dbExists -ne '1') {
            & psql -h 127.0.0.1 -p $pgPort -U postgres -c "CREATE DATABASE $pgDb OWNER $pgUser;" | Out-Null
        }
        & psql -h 127.0.0.1 -p $pgPort -U $pgUser -d $pgDb -c 'CREATE EXTENSION IF NOT EXISTS vector;' | Out-Null
        $testDb = "${pgDb}_test"
        $testExists = "$(& psql -h 127.0.0.1 -p $pgPort -U postgres -tAc "SELECT 1 FROM pg_database WHERE datname='$testDb'")".Trim()
        if ($testExists -ne '1') {
            & psql -h 127.0.0.1 -p $pgPort -U postgres -c "CREATE DATABASE $testDb OWNER $pgUser;" | Out-Null
        }
        & psql -h 127.0.0.1 -p $pgPort -U $pgUser -d $testDb -c 'CREATE EXTENSION IF NOT EXISTS vector;' | Out-Null
        Write-Host "[infra] PostgreSQL + pgvector ready on 127.0.0.1:$pgPort/$pgDb"
    } else {
        Write-Host "[infra] PostgreSQL already listening on 127.0.0.1:$pgPort"
    }

    if (-not (Test-TcpPort ([int]$redisPort))) {
        $redisDir = Join-Path $runtimeDir 'redisdata'
        New-Item -ItemType Directory -Force -Path $redisDir | Out-Null
        $redisLog = Join-Path $runtimeDir 'redis.log'
        # No stdout redirect: redirected handles get inherited and keep the caller's pipe open forever
        Start-Process -FilePath 'redis-server' -ArgumentList @('--port', $redisPort, '--dir', "`"$redisDir`"", '--logfile', "`"$redisLog`"", '--save', '""') -WindowStyle Hidden
        Start-Sleep -Seconds 1
        Write-Host "[infra] Redis started on 127.0.0.1:$redisPort"
    } else {
        Write-Host "[infra] Redis already listening on 127.0.0.1:$redisPort"
    }
}

Write-Host '[infra] Ready. Start services with:'
Write-Host '  1) mvn -pl order-mcp-server spring-boot:run'
Write-Host '  2) mvn -pl order-agent-app spring-boot:run'

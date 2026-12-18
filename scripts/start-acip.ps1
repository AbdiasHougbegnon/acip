<#
.SYNOPSIS
  Démarre ACIP en arrière-plan : base (Docker), backend, worker IA. L'interface se lance à part (npm start).
.DESCRIPTION
  Attend que Docker Desktop soit prêt (il doit être lancé par l'utilisateur ou au démarrage de Windows), puis que
  la base réponde, puis qu'Ollama réponde. Les journaux vont dans data\logs. Les tâches en attente reprennent seules :
  la file est en base, rien n'est perdu quand le portable était éteint.
#>
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$logs = Join-Path $root 'data\logs'
New-Item -ItemType Directory -Force $logs | Out-Null

function Wait-Until([scriptblock]$Test, [string]$What, [int]$Seconds = 600) {
  $deadline = (Get-Date).AddSeconds($Seconds)
  while ((Get-Date) -lt $deadline) {
    try { if (& $Test) { Write-Output "$What : prêt"; return } } catch { }
    Start-Sleep -Seconds 5
  }
  throw "$What : pas prêt après $Seconds s"
}

Wait-Until { docker info --format '{{.ServerVersion}}' 2>$null; $LASTEXITCODE -eq 0 } 'Docker'
Push-Location $root
docker compose up -d postgres | Out-Null
Pop-Location
Wait-Until { (docker inspect -f '{{.State.Health.Status}}' acip-postgres) -eq 'healthy' } 'Base de données'
Wait-Until { (Invoke-RestMethod -TimeoutSec 5 http://127.0.0.1:11434/api/version).version } 'Ollama'

$backend = Join-Path $root 'backend'
Start-Process -WindowStyle Hidden -WorkingDirectory $backend -FilePath 'cmd.exe' `
  -ArgumentList '/c', "mvnw.cmd -q spring-boot:run > `"$logs\backend.log`" 2>&1"
Wait-Until { (Invoke-RestMethod -TimeoutSec 5 http://127.0.0.1:8080/actuator/health).status -eq 'UP' } 'Backend'

$worker = Join-Path $root 'ai-engine'
Start-Process -WindowStyle Hidden -WorkingDirectory $worker -FilePath 'cmd.exe' `
  -ArgumentList '/c', "set MEMORY_MARGIN_GB=0.5&& uv run acip-worker > `"$logs\worker.log`" 2>&1"
Write-Output 'Worker IA lancé. Interface : cd frontend; npm start, puis http://127.0.0.1:5173'

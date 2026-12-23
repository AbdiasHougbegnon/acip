<#
.SYNOPSIS
  Démarre ACIP en arrière-plan : base (Docker), tunnel vers la VM (si configuré), backend, worker IA. L'interface se lance à part (npm start).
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

$vars = @{}
Get-Content (Join-Path $root '.env') | Where-Object { $_ -match '^\s*([A-Z0-9_]+)\s*=\s*(.*)$' } | ForEach-Object { $vars[$Matches[1]] = $Matches[2].Trim() }
$ollama = if ($vars['OLLAMA_URL']) { $vars['OLLAMA_URL'].TrimEnd('/') } else { 'http://127.0.0.1:11434' }
$testOllama = { (Invoke-RestMethod -TimeoutSec 5 "$ollama/api/version").version }
if ($vars['OLLAMA_SSH_TARGET']) {
  # Ollama sur une VM : le tunnel est surveillé à part. VPN pas encore connecté ? ACIP démarre quand même, le worker
  # attend la VM et reprend la file dès que le tunnel s'ouvre.
  Start-Process -WindowStyle Hidden -FilePath 'powershell.exe' `
    -ArgumentList "-NoProfile -ExecutionPolicy Bypass -File `"$PSScriptRoot\tunnel-vm.ps1`""
  try { Wait-Until $testOllama 'Ollama (VM)' 60 }
  catch { Write-Output 'Ollama (VM) : pas encore joignable. Connecte le VPN ; le tunnel se rouvrira seul (data\logs\tunnel.log).' }
}
else {
  Wait-Until $testOllama 'Ollama'
}

$backend = Join-Path $root 'backend'
Start-Process -WindowStyle Hidden -WorkingDirectory $backend -FilePath 'cmd.exe' `
  -ArgumentList '/c', "mvnw.cmd -q spring-boot:run > `"$logs\backend.log`" 2>&1"
Wait-Until { (Invoke-RestMethod -TimeoutSec 5 http://127.0.0.1:8080/actuator/health).status -eq 'UP' } 'Backend'

$worker = Join-Path $root 'ai-engine'
Start-Process -WindowStyle Hidden -WorkingDirectory $worker -FilePath 'cmd.exe' `
  -ArgumentList '/c', "set MEMORY_MARGIN_GB=0.5&& uv run acip-worker > `"$logs\worker.log`" 2>&1"
Write-Output 'Worker IA lancé. Interface : cd frontend; npm start, puis http://127.0.0.1:5173'

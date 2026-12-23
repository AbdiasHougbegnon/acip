<#
.SYNOPSIS
  Garde ouvert le tunnel SSH vers l'Ollama de la VM, et le rouvre seul quand il tombe (VPN coupé, veille du PC).
.DESCRIPTION
  Réglages lus dans .env : OLLAMA_SSH_TARGET (utilisateur@adresse), OLLAMA_SSH_KEY (clé privée) et le port local de
  OLLAMA_URL. Lancé en arrière-plan par start-acip.ps1 ; une seule instance par port. Journal : data\logs\tunnel.log.
  La clé doit déjà être autorisée sur la VM : aucun mot de passe n'est demandé ni enregistré.
#>
param([int]$LocalPort = 0, [int]$RetrySeconds = 10)
$ErrorActionPreference = 'Continue'
$root = Split-Path -Parent $PSScriptRoot
$logs = Join-Path $root 'data\logs'
New-Item -ItemType Directory -Force $logs | Out-Null
$log = Join-Path $logs 'tunnel.log'

$vars = @{}
Get-Content (Join-Path $root '.env') | Where-Object { $_ -match '^\s*([A-Z0-9_]+)\s*=\s*(.*)$' } | ForEach-Object { $vars[$Matches[1]] = $Matches[2].Trim() }
$target = $vars['OLLAMA_SSH_TARGET']
$key = [Environment]::ExpandEnvironmentVariables([string]$vars['OLLAMA_SSH_KEY'])
if (-not $target -or -not $key) { throw 'OLLAMA_SSH_TARGET et OLLAMA_SSH_KEY doivent être renseignés dans .env' }
if (-not (Test-Path $key)) { throw "Clé SSH introuvable : $key" }
if ($LocalPort -eq 0) { $LocalPort = ([uri]$vars['OLLAMA_URL']).Port }

$mutex = New-Object System.Threading.Mutex($false, "Local\acip-tunnel-$LocalPort")
try { $first = $mutex.WaitOne(0) } catch [System.Threading.AbandonedMutexException] { $first = $true }
if (-not $first) { Write-Output "Tunnel déjà surveillé sur le port $LocalPort"; return }

$script:last = ''
# N'écrit que les changements d'état : pas une ligne toutes les 10 secondes quand le VPN est coupé.
function Write-State([string]$Message) {
  if ($Message -eq $script:last) { return }
  $script:last = $Message
  Add-Content -Path $log -Encoding UTF8 -Value "$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss') [$LocalPort] $Message"
}

Write-State "Surveillance du tunnel vers la VM démarrée"
while ($true) {
  if (Get-NetTCPConnection -LocalPort $LocalPort -State Listen -ErrorAction SilentlyContinue) {
    Write-State 'Port déjà ouvert par un autre tunnel : en attente'
  }
  else {
    $started = Get-Date
    $out = & ssh.exe -i $key -o BatchMode=yes -o IdentitiesOnly=yes -o ExitOnForwardFailure=yes -o ConnectTimeout=15 `
      -o ServerAliveInterval=15 -o ServerAliveCountMax=3 -N -L "127.0.0.1:${LocalPort}:127.0.0.1:11434" $target 2>&1
    $reason = "$($out | Select-Object -Last 1)".Trim()
    # Une connexion a tenu puis est tombée : à journaliser même si la raison est la même que la fois précédente.
    if (((Get-Date) - $started).TotalSeconds -gt 60) { $script:last = '' }
    Write-State "Tunnel fermé, nouvel essai toutes les $RetrySeconds s ($reason)"
  }
  Start-Sleep -Seconds $RetrySeconds
}

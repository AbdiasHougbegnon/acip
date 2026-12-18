<#
.SYNOPSIS
  Sauvegarde de la base ACIP (pg_dump compressé) dans data\backups, en gardant les 14 plus récentes.
.DESCRIPTION
  Lit le nom de la base et l'utilisateur dans .env. Le dump est fait dans le conteneur acip-postgres puis copié
  hors de Docker : il survit à la suppression du volume. Les fichiers téléversés (data\files) sont copiés à côté.
  Restauration : voir docs\exploitation.md.
#>
param([int]$Keep = 14)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$envFile = Join-Path $root '.env'
$vars = @{}
if (Test-Path $envFile) {
  Get-Content $envFile | Where-Object { $_ -match '^\s*([A-Z0-9_]+)\s*=\s*(.*)$' } | ForEach-Object { $vars[$Matches[1]] = $Matches[2].Trim() }
}
$db = if ($vars['ACIP_DB_NAME']) { $vars['ACIP_DB_NAME'] } else { 'acip_dev' }
$user = if ($vars['ACIP_DB_USER']) { $vars['ACIP_DB_USER'] } else { 'acip' }
$dir = Join-Path $root 'data\backups'
New-Item -ItemType Directory -Force $dir | Out-Null
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$file = Join-Path $dir "acip-$stamp.dump"
docker exec acip-postgres pg_dump -U $user -d $db -Fc -f /tmp/acip.dump
if ($LASTEXITCODE -ne 0) { throw "pg_dump a échoué (code $LASTEXITCODE). Docker et la base sont-ils démarrés ?" }
docker cp acip-postgres:/tmp/acip.dump $file | Out-Null
docker exec acip-postgres rm -f /tmp/acip.dump | Out-Null
$files = Join-Path $root 'data\files'
if (Test-Path $files) { Compress-Archive -Path (Join-Path $files '*') -DestinationPath (Join-Path $dir "files-$stamp.zip") -Force }
Get-ChildItem $dir -Filter 'acip-*.dump' | Sort-Object LastWriteTime -Descending | Select-Object -Skip $Keep | Remove-Item -Force
Get-ChildItem $dir -Filter 'files-*.zip' | Sort-Object LastWriteTime -Descending | Select-Object -Skip $Keep | Remove-Item -Force
Write-Output "Sauvegarde : $file"

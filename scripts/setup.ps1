# Prépare l'environnement local : crée .env avec des secrets aléatoires s'il n'existe pas.
# Usage : depuis la racine du dépôt, .\scripts\setup.ps1
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$envFile = Join-Path $root '.env'

function New-Secret([int]$bytes = 24) {
    $buffer = New-Object byte[] $bytes
    [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($buffer)
    return ([Convert]::ToBase64String($buffer) -replace '[+/=]', '')
}

if (Test-Path $envFile) {
    Write-Host ".env existe déjà : rien n'est modifié."
} else {
    $content = Get-Content (Join-Path $root '.env.example') -Raw -Encoding UTF8
    $content = $content -replace 'ACIP_DB_PASSWORD=change-me', "ACIP_DB_PASSWORD=$(New-Secret)"
    $content = $content -replace 'ACIP_WORKER_TOKEN=change-me', "ACIP_WORKER_TOKEN=$(New-Secret 32)"
    [System.IO.File]::WriteAllText($envFile, $content, (New-Object System.Text.UTF8Encoding $false))
    Write-Host ".env créé avec un mot de passe de base et un jeton worker aléatoires."
}

<#
.SYNOPSIS
  Lance ACIP à l'ouverture de session Windows (tâche planifiée « ACIP »), et une sauvegarde chaque jour à 13 h.
.DESCRIPTION
  À lancer une fois, dans PowerShell, par l'utilisateur. Rien n'est installé sans lui. Pour retirer :
  Unregister-ScheduledTask -TaskName 'ACIP','ACIP sauvegarde' -Confirm:$false
  Docker Desktop doit être réglé pour démarrer avec Windows (Paramètres > General > Start Docker Desktop when you sign in).
#>
$ErrorActionPreference = 'Stop'
$here = $PSScriptRoot
$start = New-ScheduledTaskAction -Execute 'powershell.exe' -Argument "-NoProfile -ExecutionPolicy Bypass -File `"$here\start-acip.ps1`""
Register-ScheduledTask -TaskName 'ACIP' -Action $start -Trigger (New-ScheduledTaskTrigger -AtLogOn -User $env:USERNAME) `
  -Settings (New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -ExecutionTimeLimit 0) -Force | Out-Null
$backup = New-ScheduledTaskAction -Execute 'powershell.exe' -Argument "-NoProfile -ExecutionPolicy Bypass -File `"$here\backup.ps1`""
Register-ScheduledTask -TaskName 'ACIP sauvegarde' -Action $backup -Trigger (New-ScheduledTaskTrigger -Daily -At 13:00) `
  -Settings (New-ScheduledTaskSettingsSet -StartWhenAvailable -AllowStartIfOnBatteries) -Force | Out-Null
Write-Output "Tâches « ACIP » (ouverture de session) et « ACIP sauvegarde » (13 h) enregistrées."

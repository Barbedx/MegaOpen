<#
install-usb-heal.ps1 - one-time, run by the OWNER from an elevated PowerShell (UAC).
Registers scheduled tasks, SYSTEM, highest privileges, manual trigger only,
each running C:\ProgramData\mo-usb-heal\usb-heal.ps1 and nothing else:
  MO-UsbHeal          devices Windows shows in error
  MO-UsbHealForce     -Force: every VID_303A board, then the hub above it
  MO-UsbHealForceCtl  -Force -Controller: then the hubs, root hub, controller
                      ONLY with -WithController: it drops the keyboard and
                      everything else on the controller, so it exists only
                      when the owner installs it by name. Without the switch
                      a task left by an earlier install is removed.
Running it again updates the script and the tasks.
That copy is writable by administrators only (the repo copy is user-writable,
so the task must never run it). The console user may start the task
(schtasks /run /tn <name>) without UAC, and read the log.
Remove it with uninstall-usb-heal.ps1.
#>
param([switch]$WithController)
$ErrorActionPreference = 'Stop'
$id = [Security.Principal.WindowsIdentity]::GetCurrent()
if (-not (New-Object Security.Principal.WindowsPrincipal($id)).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    throw 'Run this from an elevated (Administrator) PowerShell.'
}
$Dir  = Join-Path $env:ProgramData 'mo-usb-heal'
$Dest = Join-Path $Dir 'usb-heal.ps1'
$Src  = Join-Path $PSScriptRoot 'usb-heal.ps1'
if (-not (Test-Path $Src)) { throw "missing $Src" }

# the user who may start the task: whoever is at the console
$cu = (Get-CimInstance Win32_ComputerSystem).UserName
if (-not $cu) { $cu = $id.Name }
$userSid = (New-Object Security.Principal.NTAccount($cu)).Translate([Security.Principal.SecurityIdentifier]).Value

New-Item -ItemType Directory -Path $Dir -Force | Out-Null
& icacls.exe $Dir /inheritance:r /grant:r '*S-1-5-18:(OI)(CI)F' '*S-1-5-32-544:(OI)(CI)F' '*S-1-5-32-545:(OI)(CI)RX' | Out-Null
Copy-Item $Src $Dest -Force
if (-not (Test-Path (Join-Path $Dir 'log.txt'))) { New-Item -ItemType File -Path (Join-Path $Dir 'log.txt') | Out-Null }

$principal = New-ScheduledTaskPrincipal -UserId 'S-1-5-18' -LogonType ServiceAccount -RunLevel Highest
$settings  = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -MultipleInstances IgnoreNew -ExecutionTimeLimit (New-TimeSpan -Minutes 2)
# who may start them: SYSTEM, administrators, and the console user (read + execute only)
$sddl = "D:(A;;FA;;;SY)(A;;FA;;;BA)(A;;FRFX;;;$userSid)"
$svc = New-Object -ComObject 'Schedule.Service'; $svc.Connect()
$Tasks = [ordered]@{ 'MO-UsbHeal' = ''; 'MO-UsbHealForce' = ' -Force' }
if ($WithController) { $Tasks['MO-UsbHealForceCtl'] = ' -Force -Controller' }
elseif (Get-ScheduledTask -TaskName 'MO-UsbHealForceCtl' -ErrorAction SilentlyContinue) {
    Unregister-ScheduledTask -TaskName 'MO-UsbHealForceCtl' -Confirm:$false
    Write-Host 'Removed MO-UsbHealForceCtl (install with -WithController to keep it).'
}
foreach ($t in $Tasks.Keys) {
    $action = New-ScheduledTaskAction -Execute 'powershell.exe' -Argument "-NoProfile -NonInteractive -ExecutionPolicy Bypass -File `"$Dest`"$($Tasks[$t])"
    Register-ScheduledTask -TaskName $t -Action $action -Principal $principal -Settings $settings -Force | Out-Null
    $svc.GetFolder('\').GetTask($t).SetSecurityDescriptor($sddl, 0)
    Write-Host "Installed task $t (SYSTEM, highest, manual trigger)$($Tasks[$t])"
}

$hash = (Get-FileHash $Dest -Algorithm SHA256).Hash
Write-Host "May start them: $cu"
Write-Host "Script: $Dest  sha256 $hash"
Write-Host "Test (no UAC):  schtasks /run /tn MO-UsbHealForce ; then read $Dir\log.txt"

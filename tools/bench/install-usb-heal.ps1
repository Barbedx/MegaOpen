<#
install-usb-heal.ps1 - one-time, run by the OWNER from an elevated PowerShell (UAC).
Registers the scheduled task MO-UsbHeal: SYSTEM, highest privileges, manual
trigger only, runs C:\ProgramData\mo-usb-heal\usb-heal.ps1 and nothing else.
That copy is writable by administrators only (the repo copy is user-writable,
so the task must never run it). The console user may start the task
(schtasks /run /tn MO-UsbHeal) without UAC, and read the log.
Remove it with uninstall-usb-heal.ps1.
#>
$ErrorActionPreference = 'Stop'
$id = [Security.Principal.WindowsIdentity]::GetCurrent()
if (-not (New-Object Security.Principal.WindowsPrincipal($id)).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    throw 'Run this from an elevated (Administrator) PowerShell.'
}
$TaskName = 'MO-UsbHeal'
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

$action    = New-ScheduledTaskAction -Execute 'powershell.exe' -Argument "-NoProfile -NonInteractive -ExecutionPolicy Bypass -File `"$Dest`""
$principal = New-ScheduledTaskPrincipal -UserId 'S-1-5-18' -LogonType ServiceAccount -RunLevel Highest
$settings  = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -MultipleInstances IgnoreNew -ExecutionTimeLimit (New-TimeSpan -Minutes 2)
Register-ScheduledTask -TaskName $TaskName -Action $action -Principal $principal -Settings $settings -Force | Out-Null

# who may start it: SYSTEM, administrators, and the console user (read + execute only)
$sddl = "D:(A;;FA;;;SY)(A;;FA;;;BA)(A;;FRFX;;;$userSid)"
$svc = New-Object -ComObject 'Schedule.Service'; $svc.Connect()
$svc.GetFolder('\').GetTask($TaskName).SetSecurityDescriptor($sddl, 0)

$hash = (Get-FileHash $Dest -Algorithm SHA256).Hash
Write-Host "Installed task $TaskName (SYSTEM, highest, manual trigger). May start it: $cu"
Write-Host "Script: $Dest  sha256 $hash"
Write-Host "Test (no UAC):  schtasks /run /tn $TaskName ; then read $Dir\log.txt"

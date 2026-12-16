<# uninstall-usb-heal.ps1 - run from an elevated PowerShell: removes the tasks MO-UsbHeal, MO-UsbHealForce, MO-UsbHealForceCtl and C:\ProgramData\mo-usb-heal. #>
$ErrorActionPreference = 'Stop'
$id = [Security.Principal.WindowsIdentity]::GetCurrent()
if (-not (New-Object Security.Principal.WindowsPrincipal($id)).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    throw 'Run this from an elevated (Administrator) PowerShell.'
}
foreach ($t in 'MO-UsbHeal', 'MO-UsbHealForce', 'MO-UsbHealForceCtl') { Unregister-ScheduledTask -TaskName $t -Confirm:$false -ErrorAction SilentlyContinue }
$Dir = Join-Path $env:ProgramData 'mo-usb-heal'
if (Test-Path $Dir) { Remove-Item $Dir -Recurse -Force }
Write-Host 'Removed the MO-UsbHeal tasks and their folder.'

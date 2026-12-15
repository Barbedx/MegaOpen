<# uninstall-usb-heal.ps1 - run from an elevated PowerShell: removes the task MO-UsbHeal and C:\ProgramData\mo-usb-heal. #>
$ErrorActionPreference = 'Stop'
$id = [Security.Principal.WindowsIdentity]::GetCurrent()
if (-not (New-Object Security.Principal.WindowsPrincipal($id)).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    throw 'Run this from an elevated (Administrator) PowerShell.'
}
Unregister-ScheduledTask -TaskName 'MO-UsbHeal' -Confirm:$false -ErrorAction SilentlyContinue
$Dir = Join-Path $env:ProgramData 'mo-usb-heal'
if (Test-Path $Dir) { Remove-Item $Dir -Recurse -Force }
Write-Host 'Removed MO-UsbHeal and its folder.'

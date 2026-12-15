<#
usb-heal.ps1 - restart the bench's hung USB devices. Takes no arguments.

Run by the scheduled task MO-UsbHeal (SYSTEM, highest privileges) from
C:\ProgramData\mo-usb-heal\usb-heal.ps1. It does ONE thing: for a USB PnP
device that is present and in error, and only if it is on the white list below,
it runs `pnputil /restart-device`; if it is still in error it restarts the
device's parent, but only when that parent is a white-listed device or an
external hub (never a root hub / controller: that would drop the keyboard).

White list (an ID outside it is never touched):
  USB\VID_303A&*              Espressif (the T-2CAN's ESP32-S3: mo-4580, mo-8428)
  USB\VID_1A86&PID_7523\*     CH340 USB-serial
  USB\VID_0000&PID_0001|2\*   "Unknown USB Device (...Failed)", only with that name

Log: C:\ProgramData\mo-usb-heal\log.txt (readable by every user).
-WhatIf: list what it would restart on the console; no restart, no log file.
#>
param([switch]$WhatIf)

$ErrorActionPreference = 'Continue'
$LogDir  = Join-Path $env:ProgramData 'mo-usb-heal'
$LogFile = Join-Path $LogDir 'log.txt'
$Run     = Get-Date -Format 'yyyyMMdd-HHmmss'

function Log([string]$m) {
    $line = '{0} [{1}] {2}' -f (Get-Date -Format 'yyyy-MM-dd HH:mm:ss'), $Run, $m
    if ($WhatIf) { Write-Host $line; return }
    try {
        if ((Test-Path $LogFile) -and (Get-Item $LogFile).Length -gt 200KB) {
            Move-Item $LogFile "$LogFile.old" -Force
        }
        Add-Content -Path $LogFile -Value $line -Encoding UTF8
    } catch { Write-Host $line }
}

$DevicePatterns = @(
    '^USB\\VID_303A&PID_[0-9A-F]{4}',
    '^USB\\VID_1A86&PID_7523\\'
)
function Test-White($d) {
    foreach ($p in $DevicePatterns) { if ($d.InstanceId -match $p) { return $true } }
    if ($d.InstanceId -match '^USB\\VID_0000&PID_000[12]\\' -and $d.FriendlyName -like 'Unknown USB Device*') { return $true }
    return $false
}
function Test-Bad($d) {
    # present and in error; a device the user disabled on purpose is not ours
    return ($d.Status -ne 'OK' -and "$($d.Problem)" -ne 'CM_PROB_DISABLED')
}
function Get-Parent($id) {
    $p = (Get-PnpDeviceProperty -InstanceId $id -KeyName 'DEVPKEY_Device_Parent' -ErrorAction SilentlyContinue).Data
    if (-not $p) { return $null }
    return Get-PnpDevice -InstanceId $p -ErrorAction SilentlyContinue
}
function Test-Hub($d) {
    return ($d.InstanceId -like 'USB\VID_*' -and $d.InstanceId -notlike 'USB\ROOT_HUB*' -and $d.FriendlyName -match 'Hub')
}
$StateFile = Join-Path $LogDir 'disabled.txt'   # devices THIS script disabled and has not re-enabled yet
function Get-State { if (Test-Path $StateFile) { @(Get-Content $StateFile | Where-Object { $_ -match '^USB\\' }) } else { @() } }
function Add-State([string]$id) { if ((Get-State) -notcontains $id) { Add-Content -Path $StateFile -Value $id -Encoding UTF8 } }
function Remove-State([string]$id) {
    $keep = @(Get-State | Where-Object { $_ -ne $id })
    if ($keep.Count) { Set-Content -Path $StateFile -Value $keep -Encoding UTF8 } else { Remove-Item $StateFile -Force -ErrorAction SilentlyContinue }
}
function Enable-Retry([string]$id) {
    for ($i = 1; $i -le 5; $i++) {
        $o = & pnputil.exe /enable-device "$id" 2>&1 | Out-String
        $rc = $LASTEXITCODE
        Log ("pnputil /enable-device {0} try {1} -> rc={2} {3}" -f $id, $i, $rc, ($o -replace '\s+', ' ').Trim())
        if ($rc -eq 0) { return $true }
        Start-Sleep -Seconds 1
    }
    return $false
}
function Restart-One([string]$id) {
    if ($WhatIf) { Log "would run: pnputil /restart-device `"$id`""; return $true }
    $out = & pnputil.exe /restart-device "$id" 2>&1 | Out-String
    $rc = $LASTEXITCODE
    Log ("pnputil /restart-device {0} -> rc={1} {2}" -f $id, $rc, ($out -replace '\s+', ' ').Trim())
    if ($rc -eq 0) { return $true }
    # fall back to disable + enable; the id is written down BEFORE the disable,
    # so a crash between the two still leaves a record for the next run
    Add-State $id
    $null = & pnputil.exe /disable-device "$id" 2>&1 | Out-String; $r1 = $LASTEXITCODE
    Log ("fallback: disable rc={0}" -f $r1)
    Start-Sleep -Milliseconds 800
    if (Enable-Retry $id) { Remove-State $id; return $true }
    Log "LEFT DISABLED: $id (the next run will try to enable it again)"
    return $false
}
function Resume-Disabled {
    # only what this script disabled itself (disabled.txt); a device the user disabled is never in it
    foreach ($id in (Get-State)) {
        if ($WhatIf) { Log "would enable (left disabled by an earlier run): $id"; continue }
        Log "left disabled by an earlier run, enabling: $id"
        if (Enable-Retry $id) { Remove-State $id; Log "enabled again: $id" } else { Log "LEFT DISABLED: $id (still)" }
    }
}

$mutex = New-Object System.Threading.Mutex($false, 'Global\MO-UsbHeal')
if (-not $mutex.WaitOne(0)) { Log 'another run is active, exit'; exit 0 }
try {
    if (-not $WhatIf -and -not (Test-Path $LogDir)) { New-Item -ItemType Directory -Path $LogDir -Force | Out-Null }
    Log ("start{0}" -f $(if ($WhatIf) { ' (WhatIf)' } else { '' }))
    Resume-Disabled

    $usb = @(Get-PnpDevice -PresentOnly -ErrorAction SilentlyContinue | Where-Object { $_.InstanceId -like 'USB\*' })
    $bad = @($usb | Where-Object { Test-Bad $_ })
    $targets = @($bad | Where-Object { Test-White $_ })
    foreach ($d in $bad) {
        if ($targets -notcontains $d) { Log ("in error but NOT on the white list, left alone: {0} [{1}] {2}" -f $d.FriendlyName, $d.Problem, $d.InstanceId) }
    }
    if ($targets.Count -eq 0) { Log 'nothing to heal'; Log 'end'; exit 0 }
    if ($targets.Count -gt 6) { Log ("{0} targets, more than 6: refusing" -f $targets.Count); Log 'end'; exit 1 }

    foreach ($d in $targets) {
        Log ("found: {0} [{1}] {2}" -f $d.FriendlyName, $d.Problem, $d.InstanceId)
        $null = Restart-One $d.InstanceId
        if ($WhatIf) {
            $par = Get-Parent $d.InstanceId
            if ($par) {
                $ok = (Test-White $par) -or (Test-Hub $par)
                Log ("if still in error it would restart the parent: {0} {1} (allowed: {2})" -f $par.FriendlyName, $par.InstanceId, $ok)
            }
            continue
        }
        Start-Sleep -Seconds 3
        $now = Get-PnpDevice -InstanceId $d.InstanceId -ErrorAction SilentlyContinue
        if ($now -and $now.Status -eq 'OK') { Log "healed: $($d.InstanceId)"; continue }
        $par = Get-Parent $d.InstanceId
        if (-not $par) { Log "still bad, no parent found: $($d.InstanceId)"; continue }
        if ((Test-White $par) -or (Test-Hub $par)) {
            Log ("still bad, restarting the parent: {0} {1}" -f $par.FriendlyName, $par.InstanceId)
            $null = Restart-One $par.InstanceId
            Start-Sleep -Seconds 3
            $now = Get-PnpDevice -InstanceId $d.InstanceId -ErrorAction SilentlyContinue
            if ($now -and $now.Status -eq 'OK') { Log "healed after the parent: $($d.InstanceId)" }
            else { Log "STILL BAD after the parent: $($d.InstanceId) (unplug / replug the cable)" }
        } else {
            Log ("still bad; the parent {0} is a root hub / not on the list: not touched. Replug the cable." -f $par.InstanceId)
        }
    }
    Log 'end'
} finally {
    $mutex.ReleaseMutex()
}

<#
usb-heal.ps1 - restart the bench's hung USB devices.

  (no switch)        what follows: only devices Windows shows in error.
  -Force             task MO-UsbHealForce: the board may look "OK" to Windows
                     and still be dead (2026-12-16, #428: EP0 answering STALL
                     to every request after enumeration). Restarts EVERY
                     present VID_303A device (and "Unknown USB Device"), then
                     the nearest external hub above it (0BDA:5409 on the
                     bench), whatever their status. Never a root hub.
  -Force -Controller task MO-UsbHealForceCtl: the same, then every external
                     hub up the chain, the root hub and the USB controller
                     above the board: everything on that controller (keyboard
                     too) drops for a few seconds. The last step, when the
                     two above did not bring the board back. Only with the
                     owner's word (it takes the keyboard and everything else
                     on that controller); an agent never starts it alone.
  With no board present at all (it fell off), -Force uses the chain recorded
  the last time one was seen (chain.txt).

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
param([switch]$WhatIf, [switch]$Force, [switch]$Controller)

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
function Restart-One([string]$id, [switch]$NoFallback) {
    if ($WhatIf) { Log "would run: pnputil /restart-device `"$id`""; return $true }
    $out = & pnputil.exe /restart-device "$id" 2>&1 | Out-String
    $rc = $LASTEXITCODE
    Log ("pnputil /restart-device {0} -> rc={1} {2}" -f $id, $rc, ($out -replace '\s+', ' ').Trim())
    if ($rc -eq 0) { return $true }
    if ($NoFallback) { return $false }   # a hub or controller is never disabled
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

$ChainFile = Join-Path $LogDir 'chain.txt'   # the last board's parents, nearest first (-Force with no board present)
function Test-Board($d) {
    if ($d.InstanceId -match '^USB\\VID_303A&PID_[0-9A-F]{4}\\') { return $true }   # the device, not its &MI_ interfaces
    return ($d.InstanceId -match '^USB\\VID_0000&PID_000[12]\\' -and $d.FriendlyName -like 'Unknown USB Device*')
}
function Get-Chain($id) {
    # parents up to and including the controller above the root hub
    $out = @(); $cur = $id
    for ($i = 0; $i -lt 8; $i++) {
        $p = Get-Parent $cur
        if (-not $p) { break }
        $out += $p.InstanceId
        if ($p.InstanceId -like 'USB\ROOT_HUB*') { $c = Get-Parent $p.InstanceId; if ($c) { $out += $c.InstanceId }; break }
        $cur = $p.InstanceId
    }
    return $out
}
function Invoke-Force {
    $boards = @(Get-PnpDevice -PresentOnly -ErrorAction SilentlyContinue | Where-Object { Test-Board $_ })
    $chain = @()
    if ($boards.Count) {
        $chain = @(Get-Chain $boards[0].InstanceId)
        if (-not $WhatIf -and $chain.Count) { Set-Content -Path $ChainFile -Value $chain -Encoding UTF8 }
    } elseif (Test-Path $ChainFile) {
        $chain = @(Get-Content $ChainFile | Where-Object { $_ -match '^(USB|PCI)\\' })
        Log ("no board present; the chain seen last: {0}" -f ($chain -join ' <- '))
    } else { Log 'no board present and no chain recorded: nothing to do'; return }
    if ($boards.Count -gt 6) { Log ("{0} boards, more than 6: refusing" -f $boards.Count); return }
    foreach ($d in $boards) {
        Log ("force: {0} [{1}] {2}" -f $d.FriendlyName, $d.Status, $d.InstanceId)
        $null = Restart-One $d.InstanceId
    }
    if ($boards.Count) { Start-Sleep -Seconds 3 }
    $hubs = @($chain | Where-Object { $_ -like 'USB\VID_*' -and $_ -notlike 'USB\ROOT_HUB*' } | ForEach-Object {
        Get-PnpDevice -InstanceId $_ -ErrorAction SilentlyContinue } | Where-Object { $_ -and (Test-Hub $_) })
    if (-not $hubs.Count) { Log 'no external hub above the board'; } else {
        $take = if ($Controller) { $hubs } else { @($hubs[0]) }
        foreach ($h in $take) {
            Log ("force: the hub {0} {1}" -f $h.FriendlyName, $h.InstanceId)
            $null = Restart-One $h.InstanceId -NoFallback
            Start-Sleep -Seconds 3
        }
    }
    if ($Controller) {
        foreach ($id in @($chain | Where-Object { $_ -like 'USB\ROOT_HUB*' -or $_ -like 'PCI\*' })) {
            $dev = Get-PnpDevice -InstanceId $id -ErrorAction SilentlyContinue
            if (-not $dev -or ($id -like 'PCI\*' -and $dev.Class -ne 'USB')) { Log ("not a USB controller, left alone: {0}" -f $id); continue }
            Log ("force: {0} [{1}]" -f $id, $dev.Class)
            $null = Restart-One $id -NoFallback
            Start-Sleep -Seconds 4
        }
    }
    $now = @(Get-PnpDevice -PresentOnly -ErrorAction SilentlyContinue | Where-Object { Test-Board $_ })
    Log ("after: {0}" -f $(if ($now.Count) { ($now | ForEach-Object { "$($_.InstanceId) [$($_.Status)]" }) -join ', ' } else { 'no board present' }))
}

$mutex = New-Object System.Threading.Mutex($false, 'Global\MO-UsbHeal')
if (-not $mutex.WaitOne(0)) { Log 'another run is active, exit'; exit 0 }
try {
    if (-not $WhatIf -and -not (Test-Path $LogDir)) { New-Item -ItemType Directory -Path $LogDir -Force | Out-Null }
    Log ("start{0}{1}" -f $(if ($Force) { ' -Force' + $(if ($Controller) { ' -Controller' } else { '' }) } else { '' }), $(if ($WhatIf) { ' (WhatIf)' } else { '' }))
    Resume-Disabled
    if ($Force) { Invoke-Force; Log 'end'; exit 0 }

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

# tools/bench — the bench PC's USB heal

**For agents:** the board vanished from USB, or Windows says «Device Descriptor
Request Failed» / error 43 → `schtasks /run /tn MO-UsbHeal`, wait 5 s, read
`C:\ProgramData\mo-usb-heal\log.txt` (last lines: `found` / `healed` /
`STILL BAD` / `nothing to heal`). No UAC, no admin. Still bad → replug the cable.

What it is: a scheduled task (SYSTEM, highest privileges, manual trigger) that
runs one script and nothing else. `usb-heal.ps1` takes no arguments; it
`pnputil /restart-device`s present USB devices in error, only from a white
list (Espressif `VID_303A`, CH340 `1A86:7523`, «Unknown USB Device (…Failed)»),
and if that does not help, their parent when it is a white-listed device or an
external hub. Never a root hub / controller, never a device the user disabled.
If a fallback disable/enable leaves a device disabled (log: `LEFT DISABLED`), its id
is kept in `C:\ProgramData\mo-usb-heal\disabled.txt` and the next run enables it;
only ids the script itself wrote there, never a device disabled by hand.

Cautions:

1. Restarting an external hub resets, for a moment, everything on it. Do not
   plug the keyboard or mouse into the hub the bench boards use.
2. The right to start the task goes to the console user at install time
   (the install prints the name); another user cannot run it without admin.

Owner only, once, from an elevated PowerShell (the install copies the script
to `C:\ProgramData\mo-usb-heal\`, writable by administrators only, and the
task runs that copy, never the repo's):

    install-usb-heal.ps1      # register
    uninstall-usb-heal.ps1    # remove

Dry run without admin: `powershell -File tools/bench/usb-heal.ps1 -WhatIf`
(lists what it would restart; console only, no log file).

## flashgate.py: the flash waits for a quiet USB link (#456)

`py -3 tools/bench/flashgate.py` on the bench board with this branch's image
(about a minute and a half; the car's board is refused). Traffic on the link all
the while; `GOOD` when: the settings are saved within the limit and are there
after a restart, `[bb] dumped` waited 10 s at most and its CRC holds, `[usbbus]`
counts `flashWaits` / `forced` / `waitMax`, no `[sup] late` line, no halted pipe.
With no CAN on the bench the dump is one page.

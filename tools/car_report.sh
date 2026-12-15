#!/usr/bin/env bash
# Everything the board can tell about itself, in one folder and one archive,
# from a PC with the board on its USB (MegaOpen 2.0: no WiFi, the board's HTTP
# rides the USB link; tools/usb_link.py). GETs only. In the car the same comes
# through Companion: the board's log and CAN rings go to GitHub
# (Налаштування › Хмара); this is for the bench, or the board carried to a PC.
#
#   tools/car_report.sh [out-dir]
#
# Writes <dir or .>/car-report-<UTC time>/ and the same as .tar.gz beside it:
#   status.json health.json settings.json map-live.json diag.json obd.json
#   logs.jsonl (the RAM log ring, one page a line) lastwords.txt (the run
#   before's last words) summary.txt
# Needs Python with pyusb and libusb-package (usb_link.py's docstring), bash,
# grep, sed, tar. Close Companion's hold on the board first (unplug it from
# the head unit): one app at a time on the link.
set -u
export MSYS_NO_PATHCONV=1   # Git Bash: /api/... stays a path

HERE="$(cd "$(dirname "$0")" && pwd)"
PY="${PYTHON:-python}"
OUT="${1:-.}"
STAMP="$(date -u +%Y%m%d-%H%M%SZ)"
D="$OUT/car-report-$STAMP"
mkdir -p "$D" || exit 1

echo "car_report: USB -> $D"
if ! "$PY" "$HERE/usb_link.py" save "$D" \
        /api/status=status.json /api/health=health.json /api/settings=settings.json \
        "/api/map?live=1=map-live.json" /api/diag=diag.json /api/obd=obd.json \
        /api/logs=logs.jsonl > "$D/requests.txt" 2>&1; then
    echo "car_report: no board on USB (see $D/requests.txt)" >&2
    exit 2
fi

# ---- summary.txt ------------------------------------------------------------
field() { grep -o "\"$1\":\"[^\"]*\"" "$D/$2" 2>/dev/null | head -1 | cut -d'"' -f4; }
num()   { grep -o "\"$1\":[0-9-]*" "$D/$2" 2>/dev/null | head -1 | cut -d: -f2; }
chain() {   # id -> "state code"
    local o
    o=$(grep -o "{\"id\":\"$1\",\"state\":\"[^\"]*\",\"code\":\"[^\"]*\"" "$D/health.json" 2>/dev/null | head -1)
    [ -n "$o" ] && printf '%s %s' "$(printf '%s' "$o" | cut -d'"' -f8)" "$(printf '%s' "$o" | cut -d'"' -f12)" || printf -- '-'
}
up=$(num uptimeMs status.json)
upt="-"
[ -n "$up" ] && upt=$(printf '%dh %02dm %02ds' $((up / 3600000)) $((up / 60000 % 60)) $((up / 1000 % 60)))
hmin=$(grep -o '\[hb\][^"]*min=[0-9]*' "$D/logs.jsonl" 2>/dev/null | grep -o 'min=[0-9]*' | cut -d= -f2 | sort -n | head -1)
cnt()  { grep -o "\"l\":\"$1\"" "$D/logs.jsonl" 2>/dev/null | wc -l | tr -d ' '; }
failed=$(grep -v " 200 " "$D/requests.txt" | grep "^/api" || true)

{
    echo "MegaOpen car report, $STAMP UTC, over USB"
    echo
    echo "fw        $(field fw status.json)  build $(field build status.json)  boot $(num boots status.json)"
    echo "uptime    $upt"
    echo "heap      now $(num heap status.json) B, lowest [hb] min ${hmin:--} B"
    echo
    echo "health (state code)"
    for c in panel media clock keys hu knobs lights app; do
        printf '  %-7s %s\n' "$c" "$(chain "$c")"
    done
    echo
    echo "log lines  ERR $(cnt ERR)  WRN $(cnt WRN)   (the RAM ring)"
    echo "last words $(wc -c < "$D/lastwords.txt" 2>/dev/null | tr -d ' ') bytes"
    echo
    if [ -n "$failed" ]; then echo "failed requests:"; printf '%s\n' "$failed"; else echo "every request answered"; fi
} > "$D/summary.txt"

# --force-local: a Windows path with "C:" is otherwise read as a remote host.
TF=""; tar --help 2>/dev/null | grep -q force-local && TF="--force-local"
tar $TF -czf "$D.tar.gz" -C "$OUT" "car-report-$STAMP" && echo "car_report: $D.tar.gz"
cat "$D/summary.txt"

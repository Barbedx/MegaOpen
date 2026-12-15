"""The partition tables keep nvs where the car's data is, and the first
flash never touches it.

    py -3 tools/check_partitions.py

For every partitions*.csv in the repo: one nvs at exactly 0x9000+0x5000
(the odometers, the service counter and every setting live there and must
survive a USB flash of a new table), no overlaps, inside the flash. For the
2.0 table (partitions_16mb.csv) also: factory (recovery) and ota_0 present,
no ota_1, the blackbox slots, and the first flash's parts as
tools/factory_bin.py lays them out (bootloader 0x0 + table 0x8000, then
otadata onwards) write and erase nothing in nvs. The sizes of the images
are the slots' (the worst case), so no build is needed.
"""
import glob
import importlib.util
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
spec = importlib.util.spec_from_file_location("factory_bin", os.path.join(ROOT, "tools", "factory_bin.py"))
fb = importlib.util.module_from_spec(spec)
spec.loader.exec_module(fb)

FLASH = {"partitions_ota.csv": 4 << 20, "partitions_16mb.csv": 16 << 20}
TABLE_2_0 = "partitions_16mb.csv"
BOOTLOADER = (0x0, 0x8000)     # the ESP32-S3 bootloader's room, up to the table
TABLE = (0x8000, 0x1000)


def main():
    problems = []
    for path in sorted(glob.glob(os.path.join(ROOT, "partitions*.csv"))):
        name = os.path.basename(path)
        rows = fb.parse_table(path)
        parts = []
        if name == TABLE_2_0:
            otadata = fb.find(rows, "data", "ota")
            factory = fb.find(rows, "app", "factory")
            ota0 = fb.find(rows, "app", "ota_0")
            if not (otadata and factory and ota0):
                problems.append("%s: needs otadata, factory (recovery) and ota_0" % name)
                continue
            if fb.find(rows, "app", "ota_1"):
                problems.append("%s: one main slot (decision 1): no ota_1" % name)
            bb = [r for r in rows if r["name"] == "blackbox"]
            if not bb or bb[0]["size"] < 2 * (4 << 20):
                problems.append("%s: the blackbox needs 2 x 4 MB (decision 6a)" % name)
            parts = [(BOOTLOADER[0], BOOTLOADER[1], "bootloader"), (TABLE[0], TABLE[1], "partition table"),
                     (otadata["offset"], ota0["offset"] + ota0["size"] - otadata["offset"],
                      "otadata + recovery + main")]
        problems += ["%s: %s" % (name, p) for p in fb.check_layout(rows, parts)]
        end = max(r["offset"] + r["size"] for r in rows)
        if name in FLASH and end > FLASH[name]:
            problems.append("%s: ends at 0x%x, past the %d MB flash" % (name, end, FLASH[name] >> 20))
    if problems:
        print("check_partitions: %d problem(s)" % len(problems))
        for p in problems:
            print("  " + p)
        return 1
    print("check_partitions: ok")
    return 0


if __name__ == "__main__":
    sys.exit(main())

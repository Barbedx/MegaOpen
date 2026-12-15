# Overlays the renders of tools/blender_scan_compare.py: python tools/scan_overlay.py <prefix>
# Where scan and model both show: grey; only the scan: red; only the model: cyan.
import sys
from PIL import Image, ImageChops

prefix = sys.argv[1]
for v in ("side", "front", "rear34", "top"):
    s = Image.open(f"{prefix}_scan_{v}.png").convert("RGBA")
    m = Image.open(f"{prefix}_model_{v}.png").convert("RGBA")
    sm = s.getchannel("A").point(lambda x: 255 if x > 16 else 0)
    mm = m.getchannel("A").point(lambda x: 255 if x > 16 else 0)
    out = Image.new("RGB", s.size, (255, 255, 255))
    out.paste((140, 140, 140), mask=ImageChops.multiply(sm, mm))
    out.paste((230, 40, 40), mask=ImageChops.subtract(sm, mm))
    out.paste((40, 200, 230), mask=ImageChops.subtract(mm, sm))
    out.save(f"{prefix}_overlay_{v}.png")
    print(f"{prefix}_overlay_{v}.png")

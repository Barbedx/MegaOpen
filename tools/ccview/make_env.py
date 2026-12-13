#!/usr/bin/env python3
"""A scene's environment for the car view: a 2k HDR panorama -> an RGBM WebP (docs/design/companion-graphics.md §2.3).

The app (android/carview Env.kt) decodes the WebP and filters it on the device into a 512 or 256 px
reflection cube (Texture.generatePrefilterMipmap) and a 3-band irradiance SH. This tool is the other half
of that format, so the two must agree:

    linear = (c / 255) ** 2.2 * (a / 255) ** 2.2 * RANGE      c: R, G or B; a: alpha; RANGE = 64

The alpha (the scale) is smooth on purpose: the required scale is dilated and then blurred, so the lossy
RGB carries the picture and the lossless alpha compresses to almost nothing. Values above RANGE are
clipped (the sun: the scene's key light stands in for it, the IBL must not light the car twice).

    python tools/ccview/make_env.py studio_small_08_2k.hdr android/carview/src/main/assets/carview/ibl/studio.webp
    python tools/ccview/make_env.py studio_small_08_2k.hdr out.webp --ktx android/.../studio_ibl.ktx   # SH check

--scale multiplies the panorama first (bring a scene to a sane level before RANGE clips it); the scene's
own brightness is scenes.json "ibl.intensity", not this. Needs numpy and Pillow (with WebP).
"""
import argparse
import math
import struct
import sys

import numpy as np
from PIL import Image

RANGE = 64.0
GAMMA = 2.2
# cmgen windows the SH (less ringing): a sinc window, cutoff ~6.7, matches studio_ibl.ktx's numbers within 3 %
SH_WINDOW = [1.0, 0.963, 0.857]


def read_hdr(path):
    """A Radiance .hdr (RGBE, new-style RLE or flat) as float32 H x W x 3."""
    with open(path, 'rb') as f:
        data = f.read()
    at = 0
    w = h = None
    while True:
        end = data.index(b'\n', at)
        line = data[at:end].decode('ascii', 'replace').strip()
        at = end + 1
        if line.startswith('-Y'):
            p = line.split()
            h, w = int(p[1]), int(p[3])
            break
    out = np.zeros((h, w, 4), np.uint8)
    for y in range(h):
        if w >= 8 and w < 32768 and data[at] == 2 and data[at + 1] == 2 and (data[at + 2] << 8 | data[at + 3]) == w:
            at += 4
            for ch in range(4):
                x = 0
                while x < w:
                    n = data[at]
                    at += 1
                    if n > 128:
                        n -= 128
                        out[y, x:x + n, ch] = data[at]
                        at += 1
                    else:
                        out[y, x:x + n, ch] = np.frombuffer(data, np.uint8, n, at)
                        at += n
                    x += n
        else:
            out[y] = np.frombuffer(data, np.uint8, w * 4, at).reshape(w, 4)
            at += w * 4
    e = out[..., 3].astype(np.int32)
    f = np.where(e > 0, np.ldexp(1.0, e - 136), 0.0).astype(np.float32)
    return out[..., :3].astype(np.float32) * f[..., None]


def directions(h, w):
    """Each pixel's direction (Filament's cmgen: u from atan2(x, z), v from asin(y), +y up) and solid angle."""
    u = (np.arange(w) + 0.5) / w
    v = (np.arange(h) + 0.5) / h
    phi = (u * 2 - 1) * math.pi                     # atan2(x, z)
    lat = (1 - v * 2) * (math.pi / 2)               # asin(y)
    lat, phi = np.meshgrid(lat, phi, indexing='ij')
    d = np.stack([np.cos(lat) * np.sin(phi), np.sin(lat), np.cos(lat) * np.cos(phi)], -1)
    dw = np.cos(lat) * (2 * math.pi / w) * (math.pi / h)
    return d, dw


def sh9(pano, mirror=True):
    """The 9 irradiance SH (RGB) as Filament's shader takes them (cmgen's "sh": Lambert and the basis folded in)."""
    small = pano
    while small.shape[1] > 256:                      # 2x2 means: the SH do not need the detail
        hh, ww = small.shape[0] // 2, small.shape[1] // 2
        small = small[:hh * 2, :ww * 2].reshape(hh, 2, ww, 2, 3).mean((1, 3))
    d, dw = directions(*small.shape[:2])
    x, y, z = d[..., 0], d[..., 1], d[..., 2]
    if mirror:
        x = -x
    k = [0.282095, 0.488603, 0.488603, 0.488603, 1.092548, 1.092548, 0.315392, 1.092548, 0.546274]
    band = [1.0, 2 / 3, 2 / 3, 2 / 3, 0.25, 0.25, 0.25, 0.25, 0.25]   # Lambert's A_l / pi
    band = [b * SH_WINDOW[0 if i == 0 else 1 if i < 4 else 2] for i, b in enumerate(band)]
    poly = [np.ones_like(x), y, z, x, y * x, y * z, 3 * z * z - 1, z * x, x * x - y * y]
    return np.array([k[i] * k[i] * band[i] * (small * (poly[i] * dw)[..., None]).sum((0, 1)) for i in range(9)])


def ktx_sh(path):
    b = open(path, 'rb').read()
    kv = struct.unpack_from('<I', b, 60)[0]
    at = 64
    while at + 4 <= 64 + kv:
        n = struct.unpack_from('<I', b, at)[0]
        s = b[at + 4:at + 4 + n]
        z = s.index(0)
        if s[:z] == b'sh':
            return np.array([float(t) for t in s[z + 1:].strip(b'\0').split()][:27]).reshape(9, 3)
        at += 4 + ((n + 3) & ~3)
    return None


def box(a, r, axis):
    c = np.cumsum(np.pad(a, [(r + 1, r) if i == axis else (0, 0) for i in range(a.ndim)], mode='edge'), axis)
    n = a.shape[axis]
    return (np.take(c, range(2 * r + 1, 2 * r + 1 + n), axis) - np.take(c, range(0, n), axis)) / (2 * r + 1)


def dilate(a, r, axis):
    out = a.copy()
    for s in range(1, r + 1):
        out = np.maximum(out, np.roll(a, s, axis) if axis == 1 else np.concatenate([a[:1].repeat(s, 0), a[:-s]], 0))
        out = np.maximum(out, np.roll(a, -s, axis) if axis == 1 else np.concatenate([a[s:], a[-1:].repeat(s, 0)], 0))
    return out


def encode(pano):
    p = np.clip(pano, 0, RANGE)
    need = np.maximum(p.max(-1), 1e-9)                          # the scale each pixel needs
    a = (need / RANGE) ** (1 / GAMMA)                           # as the alpha, 0..1
    r = 4
    a = dilate(dilate(a, r, 0), r, 1)                           # dilate >= blur radius: the blur never goes below need
    a = box(box(a, r, 0), r, 1)                                 # (the panorama wraps in u)
    a8 = np.clip(np.ceil(a * 255), 1, 255)
    scale = (a8 / 255) ** GAMMA * RANGE
    c8 = np.clip(np.round(255 * (p / scale[..., None]) ** (1 / GAMMA)), 0, 255)
    return np.concatenate([c8, a8[..., None]], -1).astype(np.uint8)


def decode(rgba):
    f = rgba.astype(np.float32) / 255
    return f[..., :3] ** GAMMA * (f[..., 3:] ** GAMMA * RANGE)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('hdr')
    ap.add_argument('out')
    ap.add_argument('--scale', type=float, default=1.0, help='multiply the panorama first')
    ap.add_argument('--quality', type=int, default=90, help='WebP quality of the RGB')
    ap.add_argument('--ktx', help='a cmgen KTX of the same panorama: compare its SH with ours')
    a = ap.parse_args()

    pano = read_hdr(a.hdr) * a.scale
    if pano.shape[1] != 2 * pano.shape[0]:
        sys.exit(f'{a.hdr}: {pano.shape[1]}x{pano.shape[0]} is not a 2:1 panorama')
    lum = pano @ np.array([0.2126, 0.7152, 0.0722], np.float32)
    _, dw = directions(*pano.shape[:2])
    print(f'{a.hdr}: {pano.shape[1]}x{pano.shape[0]}, mean {float((lum * dw).sum() / (4 * math.pi)):.3f}, '
          f'p99 {float(np.percentile(lum, 99)):.2f}, max {float(lum.max()):.1f}, clipped above {RANGE:g}: '
          f'{float((pano.max(-1) > RANGE).mean() * 100):.3f} % of pixels')

    rgba = encode(pano)
    Image.fromarray(rgba, 'RGBA').save(a.out, 'WEBP', quality=a.quality, alpha_quality=100, method=6, exact=True)
    back = decode(np.asarray(Image.open(a.out).convert('RGBA')))
    ref = np.clip(pano, 0, RANGE)
    rel = np.abs(back - ref).sum(-1) / np.maximum(ref.sum(-1), 1e-3)
    sh_ours = sh9(ref)
    sh_back = sh9(back)
    import os
    print(f'{a.out}: {os.path.getsize(a.out) / 1024:.0f} KB; relative error median {float(np.median(rel)) * 100:.1f} %, '
          f'p95 {float(np.percentile(rel, 95)) * 100:.1f} %; SH0 {sh_ours[0].round(4)} -> {sh_back[0].round(4)}')
    print('sh', ' '.join(f'{v:.6g}' for v in sh_back.ravel()))
    if a.ktx:
        k = ktx_sh(a.ktx)
        for mirror in (True, False):
            s = sh9(np.asarray(read_hdr(a.hdr)), mirror)
            print(f'ktx vs ours (mirror={mirror}): max |diff| {float(np.abs(s - k).max()):.4f} '
                  f'(ktx SH0 {k[0].round(4)}, ours {s[0].round(4)})')
            for i in range(9):
                print(f'  {i}: ktx {k[i].round(4)}  ours {s[i].round(4)}')


if __name__ == '__main__':
    main()

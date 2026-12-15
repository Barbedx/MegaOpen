# The Mégane II CC phase 1's front on the sedan-derived car .glb (the ph2 sedan's nose has the facelift's lamps).
#
#   blender -b --factory-startup --python tools/blender_ph1_front.py -- in.glb out.glb
#   node tools/glb_merge_parts.js out.glb merged.glb && node tools/glb_author_materials.js merged.glb final.glb
#
# Like blender_ph1_rear.py (its helpers are copied here): glTF coordinates x forward, y up, z right; the old
# headlamps (body|lens, body|glass, body|chrome and their black frames) go into the paint, their pockets closed; ph1's
# lamps lie on the nose (rays through an axis point, a smooth envelope of the surface): a black gasket, the clear lens
# (body|lens: the car view lights it), a chrome projector ring with a dark glass, a second small reflector; the two
# grille bars beside the diamond are redone in ph1's long form, with slat lines.
import sys
import math
import bpy
import bmesh
from mathutils import Vector
from mathutils.bvhtree import BVHTree

argv = sys.argv[sys.argv.index("--") + 1:]
src, out = argv[0], argv[1]

# ---- the design, in metres (glTF coordinates; |z| for the right side, mirrored) ----
HEAD = [(0.400, 0.703), (0.400, 0.744), (0.540, 0.768), (0.680, 0.792), (0.785, 0.808),
        (0.805, 0.745), (0.790, 0.672), (0.660, 0.672), (0.520, 0.686)]      # headlamp outline (|z|, y), from the 2003-06 photos
PROJ = (0.665, 0.735, 0.040)          # the big projector: centre |z|, y, radius
REFL = (0.520, 0.724, 0.026)          # the small inner reflector
GRILLE = [(0.095, 0.668), (0.095, 0.742), (0.250, 0.752), (0.395, 0.752), (0.395, 0.668)]  # a grille bar (|z|, y)
SLATS = [0.680, 0.694, 0.708, 0.722, 0.736]   # slat line heights
GASKET = 0.010
AXIS_X, REF_X = 0.9, 2.2

bpy.ops.wm.read_factory_settings(use_empty=True)
bpy.ops.import_scene.gltf(filepath=src)


def W(p):  # glTF point → Blender world
    return Vector((p[0], -p[2], p[1]))


def G(v):  # Blender world → glTF
    return Vector((v.x, v.z, -v.y))


def base(o):
    return o.name.split('.')[0]


def obj(name):
    for o in bpy.data.objects:
        if o.type == 'MESH' and base(o) == name:
            return o
    return None


def ensure(name, like, material):
    """The mesh object [name], made as a child of [like]'s parent when it does not exist yet."""
    o = obj(name)
    if o is not None:
        return o
    me = bpy.data.meshes.new(name)
    me.materials.append(bpy.data.materials[material])
    o = bpy.data.objects.new(name, me)
    bpy.context.scene.collection.objects.link(o)
    o.parent = like.parent
    o.matrix_parent_inverse = like.matrix_parent_inverse.copy()
    o.matrix_world = like.matrix_world.copy()
    return o


class Adder:
    """Collects polygons given in glTF coordinates; writes them into the object (in its own space)."""
    def __init__(self, o, smooth=False):
        self.o, self.polys, self.smooth = o, [], smooth

    def poly(self, pts, outward=None):
        w = [W(p) for p in pts]
        if outward is not None:
            n = (w[1] - w[0]).cross(w[2] - w[0])
            if n.dot(W(outward) - W((0, 0, 0))) < 0:
                w.reverse()
        self.polys.append(w)

    def world_poly(self, w, outward_w=None):
        w = list(w)
        if outward_w is not None and len(w) >= 3 and (w[1] - w[0]).cross(w[2] - w[0]).dot(outward_w) < 0:
            w.reverse()
        self.polys.append(w)

    def flush(self):
        if not self.polys:
            return
        o = self.o
        inv = o.matrix_world.inverted()
        bm = bmesh.new(); bm.from_mesh(o.data)
        for w in self.polys:
            vs = [bm.verts.new(inv @ p) for p in w]
            try:
                bm.faces.new(vs).smooth = self.smooth
            except ValueError:
                pass
        bm.to_mesh(o.data); bm.free()
        o.data.update()


class Pt:
    def __init__(self, x, y, z, ymax):
        self.x, self.y, self.z, self.ymax = x, y, z, ymax


def take_faces(src_name, pred):
    """Removes the faces [pred](centre in glTF coordinates) from [src_name]; returns them as world polygons."""
    o = obj(src_name)
    if o is None:
        return []
    mw = o.matrix_world
    bm = bmesh.new(); bm.from_mesh(o.data); bm.faces.ensure_lookup_table()
    taken, doomed = [], []
    for f in bm.faces:
        g = G(mw @ f.calc_center_median())
        c = Pt(g.x, g.y, g.z, max(G(mw @ v.co).y for v in f.verts))    # the centre, and the face's highest point
        if pred(c):
            taken.append([mw @ v.co for v in f.verts]); doomed.append(f)
    if doomed:
        bmesh.ops.delete(bm, geom=doomed, context='FACES')
        bm.to_mesh(o.data)
    bm.free()
    o.data.update()
    return taken




def outline_mesh(points_zy, side, x_from=3.0, rings=5):
    """The outline as concentric rings shrinking to its centre (regular quads, a fan in the middle): a bmesh in world space."""
    bm = bmesh.new()
    n = len(points_zy)
    cz = sum(p[0] for p in points_zy) / n; cy = sum(p[1] for p in points_zy) / n
    ring = []
    for r in range(rings):
        k = 1.0 - r / rings
        ring.append([bm.verts.new(W((x_from, cy + (y - cy) * k, side * (cz + (z - cz) * k)))) for z, y in points_zy])
    mid = bm.verts.new(W((x_from, cy, side * cz)))
    for r in range(rings - 1):
        for i in range(n):
            bm.faces.new([ring[r][i], ring[r][(i + 1) % n], ring[r + 1][(i + 1) % n], ring[r + 1][i]])
    for i in range(n):
        bm.faces.new([ring[rings - 1][i], ring[rings - 1][(i + 1) % n], mid])
    return bm




def radial(side, z, y):
    """The direction from the axis point through the tail point (REF_X, y, side*z), as a glTF vector."""
    c = Vector((AXIS_X, y, 0.0))
    return (Vector((REF_X, y, side * z)) - c).normalized(), c


def nose_fit(side, z0=0.04, z1=0.92, y0=0.58, y1=0.86, step=0.01, win=3):
    """The nose's outer surface where the lamps go, as the distance from the axis point along the radial direction:
    ray hits on a 1 cm grid, the farthest within +-win cells (a lamp stands on the pocket's bumps instead of sinking),
    then averaged, so the lamp's surface is smooth."""
    import numpy as np
    nz, ny = int(round((z1 - z0) / step)) + 1, int(round((y1 - y0) / step)) + 1
    R = np.full((nz, ny), np.nan)
    for i in range(nz):
        for j in range(ny):
            d, c = radial(side, z0 + i * step, y0 + j * step)
            hit, nrm, _, _ = tree.ray_cast(W(tuple(c + d * 3.0)), (W(tuple(-d)) - W((0, 0, 0))).normalized())
            if hit is not None:
                r = (G(hit) - c).length
                if 1.0 < r < 1.7:
                    R[i, j] = r
    # fill the misses from their neighbours (the corner), then max-filter, then mean-filter
    for _ in range(40):
        miss = np.isnan(R)
        if not miss.any():
            break
        P = np.pad(R, 1, constant_values=np.nan)
        stack = np.stack([P[:-2, 1:-1], P[2:, 1:-1], P[1:-1, :-2], P[1:-1, 2:]])
        with np.errstate(all='ignore'):
            fill = np.nanmax(stack, axis=0)
        R = np.where(miss, fill, R)
    R = np.nan_to_num(R, nan=float(np.nanmean(R)))

    def filt(A, w, fn):
        P = np.pad(A, w, mode='edge'); out = np.empty_like(A)
        for i in range(A.shape[0]):
            for j in range(A.shape[1]):
                out[i, j] = fn(P[i:i + 2 * w + 1, j:j + 2 * w + 1])
        return out
    R = filt(R, win, np.max)
    for _ in range(3):
        R = filt(R, 2, np.mean)

    def f(z, y):
        i = min(nz - 1, max(0, int(round((z - z0) / step)))); j = min(ny - 1, max(0, int(round((y - y0) / step))))
        return float(R[i, j])
    return f


def project_fit(bm, side, fit, off):
    for v in bm.verts:
        g = G(v.co)
        z, y = abs(g.z), g.y
        d, c = radial(side, z, y)
        v.co = W(tuple(c + d * (fit(z, y) + off)))
    bm.normal_update()


def round_corners(points, r, n=4):
    """Rounds the corners of a closed polygon (2D, counter-clockwise) with arcs of radius ~r."""
    out = []
    k = len(points)
    for i in range(k):
        p0, p1, p2 = Vector(points[i - 1]), Vector(points[i]), Vector(points[(i + 1) % k])
        a, b = (p0 - p1), (p2 - p1)
        t = min(r, a.length * 0.45, b.length * 0.45)
        s, e = p1 + a.normalized() * t, p1 + b.normalized() * t
        for j in range(n + 1):
            u = j / n
            out.append(((1 - u) ** 2 * s + 2 * u * (1 - u) * p1 + u * u * e)[:])
    return out


def grow(points, d):
    """The polygon pushed outwards by about [d] from its centre of mass."""
    cx = sum(p[0] for p in points) / len(points); cy = sum(p[1] for p in points) / len(points)
    res = []
    for x, y in points:
        v = Vector((x - cx, y - cy)); L = v.length
        res.append((x + v.x / L * d, y + v.y / L * d))
    return res


FRONT = Vector((1.0, 0.0, 0.0))   # out of the nose, for the lamps' face orientation


# ---- 1. the old headlamps and the old grille bars go into the paint ----
paint = obj("body|paint")
a_paint = Adder(paint)
region = lambda c: c.x > 1.6 and 0.60 < c.y < 0.83 and 0.09 < abs(c.z) < 0.88
for n in ("body|lens", "body|glass", "body|chrome", "body|black"):
    for w in take_faces(n, region):
        a_paint.world_poly(w)
a_paint.flush()

# ---- 2. the nose as a target for the radial rays ----
dg = bpy.context.evaluated_depsgraph_get()
verts, polys = [], []
for n in ("body|paint", "body|black", "body|chrome", "body|lens"):
    o = obj(n)
    if o is None:
        continue
    ev = o.evaluated_get(dg); me = ev.to_mesh()
    base_i = len(verts)
    verts += [ev.matrix_world @ v.co for v in me.vertices]
    polys += [[base_i + i for i in p.vertices] for p in me.polygons]
    ev.to_mesh_clear()
tree = BVHTree.FromPolygons(verts, polys)



# ---- 3. the new lamps and grille bars ----
FIT = {1: nose_fit(1), -1: nose_fit(-1)}


def project_fit(bm, side, fit, off):
    for v in bm.verts:
        g = G(v.co)
        z, y = abs(g.z), g.y
        d, c = radial(side, z, y)
        v.co = W(tuple(c + d * (fit(z, y) + off)))
    bm.normal_update()


def layer(points, side, off, adder, rings=5):
    bm = outline_mesh(points, side, rings=rings)
    project_fit(bm, side, FIT[side], off)
    for f in bm.faces:
        adder.world_poly([v.co.copy() for v in f.verts], FRONT)
    bm.free()


def strip(z0, z1, ya, yb, side, off, adder, nz=18, ny=1):
    """A band between two heights over |z| z0..z1, cut finely along its length so it follows the nose's curve.
    ya, yb: (y at z0, y at z1) of the lower and the upper edge."""
    bm = bmesh.new()
    vs = {}
    for i in range(nz + 1):
        u = i / nz
        z = z0 + (z1 - z0) * u
        lo = ya[0] + (ya[1] - ya[0]) * u; hi = yb[0] + (yb[1] - yb[0]) * u
        for j in range(ny + 1):
            vs[i, j] = bm.verts.new(W((3.0, lo + (hi - lo) * j / ny, side * z)))
    for i in range(nz):
        for j in range(ny):
            bm.faces.new([vs[i, j], vs[i + 1, j], vs[i + 1, j + 1], vs[i, j + 1]])
    project_fit(bm, side, FIT[side], off)
    for f in bm.faces:
        adder.world_poly([v.co.copy() for v in f.verts], FRONT)
    bm.free()


def circle(cz, cy, r, n=16):
    return [(cz + r * math.cos(t), cy + r * math.sin(t)) for t in [i * 2 * math.pi / n for i in range(n)]]


black = Adder(ensure("body|black", paint, "black"), True)
lens = Adder(ensure("body|lens", paint, "lens"), True)
chrome = Adder(ensure("body|chrome", paint, "chrome"), True)
dash = Adder(ensure("body|dash", paint, "dash"), True)
head_pts = round_corners(HEAD, 0.02)
for side in (1, -1):
    # headlamp: black gasket, clear lens, chrome projector ring + dark glass, small reflector
    layer(grow(head_pts, GASKET), side, 0.004, black)
    layer(head_pts, side, 0.009, lens)
    layer(circle(PROJ[0], PROJ[1], PROJ[2]), side, 0.014, chrome, rings=3)
    layer(circle(PROJ[0], PROJ[1], PROJ[2] * 0.62), side, 0.018, black, rings=2)
    layer(circle(REFL[0], REFL[1], REFL[2]), side, 0.013, chrome, rings=2)
    # grille bar: black base and slat lines
    strip(0.095, 0.395, (0.668, 0.668), (0.742, 0.752), side, 0.004, black, ny=4)
    for y in SLATS:
        strip(0.105, 0.385, (y - 0.0025, y - 0.0025 + 0.003), (y + 0.0025, y + 0.0025 + 0.003), side, 0.008, dash)
for a in (black, lens, chrome, dash):
    a.flush()

bpy.ops.export_scene.gltf(filepath=out, export_format='GLB', export_yup=True, export_apply=False,
                          export_extras=False, export_animations=False)
print("DONE", out)

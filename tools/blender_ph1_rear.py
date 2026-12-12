# The Mégane II CC phase 1's rear on the sedan-derived car .glb (megane_sedan / megane_cc_open).
#
#   blender -b --factory-startup --python tools/blender_ph1_rear.py -- in.glb out.glb [stowed]
#   node tools/glb_merge_parts.js out.glb merged.glb && node tools/glb_author_materials.js merged.glb final.glb
#
# What it does (coordinates below are glTF's: x forward, y up, z right; Blender's are x, -z, y):
#  * the sedan's wedge tail lamps (body|red, TG|red behind x -1.0) go into the paint, their pockets closed;
#  * ph1's lamps instead, laid on the tail by ray casting: a black gasket, the red lens, the clear round
#    reverse/indicator disc (a wedge sloping down towards the centre, as on the 2005 CC photos);
#  * the Renault diamond and the lettering on the lid, red in the source, become chrome (TG|chrome);
#  * the third brake lamp, a red bar on the lid by the rear glass (TG|red: the car view lights it with the brake);
#  * "stowed": the roof's well is closed by a long rear deck from behind the rear seats up to the lid, so
#    the CC with its roof down has the long flat tail of the real car (the lid, TG, is unchanged: same node, same hinge).
import sys
import math
import bpy
import bmesh
from mathutils import Vector
from mathutils.bvhtree import BVHTree

argv = sys.argv[sys.argv.index("--") + 1:]
src, out = argv[0], argv[1]
STOWED = "stowed" in argv[2:]

# ---- the design, in metres (glTF coordinates; lamps for the right side, |z|, mirrored for the left) ----
# From the 2005-08 CC photos: tall at the inner end (where the round disc is), the top edge nearly level, the
# bottom edge rising to a thin tip that wraps round the corner.
LAMP = [(0.440, 0.705), (0.440, 0.945), (0.590, 0.962), (0.710, 0.955), (0.790, 0.925),
        (0.790, 0.890), (0.710, 0.845), (0.630, 0.785), (0.560, 0.735), (0.500, 0.708)]   # outline (|z|, y)
DISC = (0.545, 0.832, 0.055)                  # centre |z|, y, radius of the clear disc
GASKET = 0.012                                # the black rim around the lens
OFF_GASKET, OFF_LENS, OFF_DISC = 0.006, 0.013, 0.020   # how far each layer stands off the tail
BRAKE_BAR = (-1.66, 0.19, 0.012)              # third lamp: x, half-width (z), half-length (x)
DECK = dict(x0=-1.00, x1=-1.50, y0=0.895, y1=1.075, half=0.875, floor=0.78)   # the long deck over the stowed roof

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


# ---- 1. the sedan's lamps → paint; the lid's emblem → chrome ----
paint_b, paint_tg = obj("body|paint"), obj("TG|paint")
a_paint_b, a_paint_tg = Adder(paint_b), Adder(paint_tg)
for w in take_faces("body|red", lambda c: c.x < -1.0):
    a_paint_b.world_poly(w)
emblem = take_faces("TG|red", lambda c: c.x < -2.04 and abs(c.z) < 0.5 and c.y < 0.95)
lamp_bits = take_faces("TG|red", lambda c: True)
for w in lamp_bits:
    a_paint_tg.world_poly(w)
tg_chrome = ensure("TG|chrome", paint_tg, "chrome")
a_em = Adder(tg_chrome)
for w in emblem:
    a_em.world_poly(w)
# the sedan lamps' frames and discs (black, chrome) above the bumper at the corners
for n in ("body|black", "body|chrome", "body|lens"):
    for w in take_faces(n, lambda c: c.x < -1.7 and c.y > 0.72 and abs(c.z) > 0.38):
        a_paint_b.world_poly(w)
if STOWED:    # the quarter panels' fins above the lid line, left by the sedan's boot shoulders
    for n in ("body|paint", "body|black", "body|dash"):
        take_faces(n, lambda c: -2.1 < c.x < -1.45 and abs(c.z) > 0.64 and c.ymax > 1.03)
a_paint_b.flush(); a_paint_tg.flush(); a_em.flush()

# ---- the tail as a target for ray casting ----
dg = bpy.context.evaluated_depsgraph_get()
verts, polys = [], []
for n in ("body|paint", "body|black", "TG|paint", "TG|black", "TG|chrome"):
    o = obj(n)
    if o is None:
        continue
    ev = o.evaluated_get(dg); me = ev.to_mesh()
    base_i = len(verts)
    verts += [ev.matrix_world @ v.co for v in me.vertices]
    polys += [[base_i + i for i in p.vertices] for p in me.polygons]
    ev.to_mesh_clear()
tree = BVHTree.FromPolygons(verts, polys)


def cast(p_gl, d_gl, off):
    """Ray from the glTF point p along d; the hit pushed [off] out of the surface (None if it hits nothing)."""
    hit, nrm, _, _ = tree.ray_cast(W(p_gl), (W(d_gl) - W((0, 0, 0))).normalized())
    if hit is None:
        return None
    if nrm.dot(W(d_gl) - W((0, 0, 0))) > 0:
        nrm = -nrm
    return hit + nrm * off


def outline_mesh(points_zy, side, x_from=-3.0, rings=5):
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


AXIS_X, REF_X = -0.8, -2.1   # lamps are laid on the tail by rays through a point on the car's axis (so they wrap the corner)


def radial(side, z, y):
    """The direction from the axis point through the tail point (REF_X, y, side*z), as a glTF vector."""
    c = Vector((AXIS_X, y, 0.0))
    return (Vector((REF_X, y, side * z)) - c).normalized(), c


def tail_fit(side, z0=0.38, z1=0.90, y0=0.62, y1=1.06, step=0.01, win=3):
    """The tail's outer surface where the lamps go, as the distance from the axis point along the radial direction:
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
                if 1.0 < r < 1.6:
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


def project(bm, off):
    for v in bm.verts:
        g = G(v.co)
        h = cast((g.x, g.y, g.z), (1, 0, 0), off)
        if h is None:    # beyond the tail's edge (the corner): the nearest surface instead
            loc, nrm, _, _ = tree.find_nearest(W((-2.1, g.y, g.z)))
            h = loc + nrm * off if loc is not None else None
        if h is not None:
            v.co = h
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


REAR = Vector((-1.0, 0.0, 0.0))   # out of the tail, for the lamps' face orientation
lens_pts = round_corners(LAMP, 0.04)
gasket_pts = grow(lens_pts, GASKET)
black, red, chrome = Adder(ensure("body|black", paint_b, "black"), True), Adder(ensure("body|red", paint_b, "red"), True), Adder(ensure("body|chrome", paint_b, "chrome"), True)
FIT = {1: tail_fit(1), -1: tail_fit(-1)}
for side in (1, -1):
    for pts, off, target in ((gasket_pts, OFF_GASKET, black), (lens_pts, OFF_LENS, red)):
        bm = outline_mesh(pts, side)
        project_fit(bm, side, FIT[side], off)
        for f in bm.faces:
            target.world_poly([v.co.copy() for v in f.verts], REAR)
        bm.free()
    # the clear disc
    cz, cy, r = DISC
    disc = [(cz + r * math.cos(t), cy + r * math.sin(t)) for t in [i * math.pi / 8 for i in range(16)]]
    bm = outline_mesh(disc, side, rings=3)
    project_fit(bm, side, FIT[side], OFF_DISC)
    for f in bm.faces:
        chrome.world_poly([v.co.copy() for v in f.verts], REAR)
    bm.free()
black.flush(); red.flush(); chrome.flush()

# ---- the third brake lamp on the lid, by the rear glass ----
bx, hz, hl = BRAKE_BAR
bar = Adder(ensure("TG|red", paint_tg, "red"))
nz, nx = 8, 3
grid = {}
for i in range(nz + 1):
    for j in range(nx + 1):
        z = -hz + 2 * hz * i / nz
        x = bx + hl - 2 * hl * j / nx
        h = cast((x, 2.0, z), (0, -1, 0), 0.006)
        grid[i, j] = None if h is None else tuple(G(h))
for i in range(nz):
    for j in range(nx):
        q = [grid[i, j], grid[i + 1, j], grid[i + 1, j + 1], grid[i, j + 1]]
        if all(p is not None for p in q):
            bar.poly(q, outward=(0, 1, 0))
bar.flush()

# ---- the long deck over the stowed roof ----
if STOWED:
    D = DECK
    top_a, side_a, front_a = Adder(paint_b), Adder(paint_b), Adder(ensure("body|black", paint_b, "black"))

    def ydeck(x, z):
        s = (D['x0'] - x) / (D['x0'] - D['x1'])
        s = s * s * (3 - 2 * s)
        crown = 0.025 * (1 - (z / D['half']) ** 2)
        return D['y0'] + (D['y1'] - D['y0']) * s + crown
    nx_, nz_ = 14, 10
    P = {}
    for i in range(nx_ + 1):
        for k in range(nz_ + 1):
            x = D['x0'] + (D['x1'] - D['x0']) * i / nx_
            z = -D['half'] + 2 * D['half'] * k / nz_
            P[i, k] = (x, ydeck(x, z), z)
    for i in range(nx_):
        for k in range(nz_):
            top_a.poly([P[i, k], P[i + 1, k], P[i + 1, k + 1], P[i, k + 1]], outward=(0, 1, 0))
    for k in (0, nz_):
        for i in range(nx_):
            a, b = P[i, k], P[i + 1, k]
            side_a.poly([a, b, (b[0], D['floor'], b[2]), (a[0], D['floor'], a[2])], outward=(0, 0, 1 if k else -1))
    for k in range(nz_):
        a, b = P[0, k], P[0, k + 1]
        front_a.poly([a, b, (b[0], D['floor'], b[2]), (a[0], D['floor'], a[2])], outward=(1, 0, 0))
    top_a.flush(); side_a.flush(); front_a.flush()

# ---- smooth the new faces' look: flat is fine for the lamps; recompute normals of the added surfaces ----
for o in bpy.data.objects:
    if o.type == 'MESH':
        o.data.update()
bpy.ops.export_scene.gltf(filepath=out, export_format='GLB', export_yup=True, export_apply=False,
                          export_extras=False, export_animations=False)
print("DONE", out)

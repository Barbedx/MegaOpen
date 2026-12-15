# The free Mégane II sedan (Sketchfab, azul88007, CC BY) into the car view's
# layout: scene roots body, FL, FR, RL, RR, TG (the boot lid), wFL…wRR, their
# meshes named "<part>|<kind>" (kinds as tools/glb_author_materials.js knows
# them), x forward, y up, z right, the ground at y = 0, the car centred.
# Doors and the boot lid get an empty at their hinge, so turning the part
# turns them about it.
#
#   blender -b --factory-startup --python tools/blender_rig_sedan.py -- sedan.glb out.glb [no-roof]
#
# The source: length along Blender -y (the front at -y), the left side at +x,
# centred near x -0.6; parents named megan_door_FLs, megan_trunk, megan_rooSf …
import sys
import re
import bpy
from mathutils import Vector, Matrix

argv = sys.argv[sys.argv.index("--") + 1:]
src, out = argv[0], argv[1]
NO_ROOF = "no-roof" in argv[2:]

bpy.ops.wm.read_factory_settings(use_empty=True)
bpy.ops.import_scene.gltf(filepath=src)
meshes = [o for o in bpy.context.scene.objects if o.type == 'MESH']

# --- where the car is ---
pts = [o.matrix_world @ Vector(c) for o in meshes for c in o.bound_box]
cx = (min(p.x for p in pts) + max(p.x for p in pts)) / 2
cy = (min(p.y for p in pts) + max(p.y for p in pts)) / 2
gz = min(p.z for p in pts)
# Blender world → our space (as Blender coordinates of the glTF we export: x, -z, y):
# ours.x (forward) = -(y - cy), ours.y (up) = z - gz, ours.z (right) = -(x - cx)
# and back in Blender's frame for the export: X = ours.x, Y = -ours.z, Z = ours.y
#   → X = -(y - cy), Y = (x - cx), Z = z - gz
to_ours = Matrix(((0, -1, 0, cy), (1, 0, 0, -cx), (0, 0, 1, -gz), (0, 0, 0, 1)))
for o in meshes:
    o.matrix_world = to_ours @ o.matrix_world


def chain(o):
    n = []
    while o is not None:
        n.append(o.name); o = o.parent
    return " ".join(n).lower()


def part_of(o):
    c = chain(o)
    if "wheel" in c:
        return "wheel"
    for k, p in (("door_fls", "FL"), ("door_frs", "FR"), ("door_rls", "RL"), ("door_rrs", "RR"),
                 ("doorpanel_fls", "FL"), ("doorpanel_frs", "FR"), ("doorpanel_rls", "RL"), ("doorpanel_rrs", "RR"),
                 ("trunk", "TG")):
        if k in c:
            return p
    if "roo" in c and "megan_roo" in c:
        return "roof"
    return "body"


def kind_of(o, part):
    m = (o.data.materials[0].name if o.data.materials and o.data.materials[0] else "").lower()
    if part == "wheel":
        return "tire" if o.name in TIRES else "rim"
    if "glass" in m and ("red" in m or "tail" in m):
        return "red"
    if "boot_ok" in m or "taillight" in m:
        return "red"
    if "glass" in m or "glace" in m or "lunet" in m:
        return "glass"
    if "lowbeam" in m or "highbeam" in m or "signal" in m or m.startswith("megan_lights"):
        return "lens"
    if "hrom" in m or "chrome" in m or "symbol" in m or "srebro" in m:
        return "chrome"
    if m.startswith("megan_body") or "paint" in m:
        return "paint"
    if any(k in m for k in ("cloth", "carpet", "leat", "salon", "misc", "skin", "krov", "plastic_b")):
        return "dash"
    return "black"


# each object's part, read once from the source's names (renaming below loses them)
PART = {o.name: part_of(o) for o in meshes}
# a flat scene: some source meshes hang under other meshes
bpy.context.view_layer.update()
for o in meshes:
    mw = o.matrix_world.copy(); o.parent = None; o.matrix_world = mw

# --- the roof: gone in the open variant, with the glass above the belt ---
BELT = 0.86
removed = 0
for o in list(meshes):
    p = PART[o.name]
    if NO_ROOF and p == "roof":
        bpy.data.objects.remove(o); meshes.remove(o); removed += 1
print("RIG roof objects removed", removed)

# --- wheels: group by place ---
wheels = {}
for o in meshes:
    if PART[o.name] != "wheel":
        continue
    b = [o.matrix_world @ Vector(c) for c in o.bound_box]
    x = sum(p.x for p in b) / 8; y = sum(p.y for p in b) / 8
    key = ("F" if x > 0 else "R") + ("L" if y > 0 else "R")   # left = +Blender y (ours -z)
    wheels.setdefault(key, []).append(o)


def empty(name, at):
    e = bpy.data.objects.new(name, None)
    bpy.context.scene.collection.objects.link(e)
    e.location = at
    return e


def adopt(parent, objs, part):
    """Parents [objs] to [parent] with identity local transforms: their place goes into the vertices."""
    bpy.context.view_layer.update()
    inv = parent.matrix_world.inverted()
    for o in objs:
        name = f"{part}|{kind_of(o, 'wheel' if part.startswith('w') else part)}"
        local = inv @ o.matrix_world
        o.data = o.data.copy()                 # instanced meshes (the wheels) become their own
        o.parent = None
        o.data.transform(local)
        o.parent = parent
        o.matrix_parent_inverse = Matrix.Identity(4)
        o.matrix_basis = Matrix.Identity(4)
        o.name = name


def bbox(objs):
    b = [o.matrix_world @ Vector(c) for o in objs for c in o.bound_box]
    return Vector((min(p.x for p in b), min(p.y for p in b), min(p.z for p in b))), Vector((max(p.x for p in b), max(p.y for p in b), max(p.z for p in b)))


TIRES = set()
for key, objs in wheels.items():
    # the tyre is the wide piece (its tread across the car), the rim's face is thin
    for o in objs:
        b = [o.matrix_world @ Vector(c) for c in o.bound_box]
        if max(p.y for p in b) - min(p.y for p in b) > 0.09:
            TIRES.add(o.name)
    lo, hi = bbox(objs)
    # duplicates in the source (a fifth wheel at the same place): keep the set
    adopt(empty("w" + key, (lo + hi) / 2), objs, "w" + key)

groups = {}
for o in meshes:
    if o.name not in PART:
        continue                               # a wheel, renamed already
    p = PART[o.name]
    if p in ("wheel",):
        continue
    groups.setdefault("body" if p == "roof" else p, []).append(o)

for p, objs in groups.items():
    if p == "body":
        adopt(empty("body", (0, 0, 0)), objs, "body")
        continue
    lo, hi = bbox(objs)
    if p == "TG":
        hinge = Vector((hi.x, 0, hi.z))                    # the boot lid's front edge, at the top
    else:
        side = hi.y if (lo.y + hi.y) / 2 > 0 else lo.y     # the door's outer face
        hinge = Vector((hi.x, side, (lo.z + hi.z) / 2))    # its front edge
    adopt(empty(p, hinge), objs, p)

# glass that sat above the belt on the doors goes too in the open variant
if NO_ROOF:
    for o in list(bpy.context.scene.objects):
        if o.type == 'MESH' and o.name.split('.')[0].endswith('|glass'):
            lo, hi = bbox([o])
            if lo.z > BELT - 0.15 and not (o.name.startswith('body') and hi.x > 0.2):
                bpy.data.objects.remove(o)

for o in bpy.context.scene.objects:
    if o.type == 'EMPTY' and o.parent is None and o.name not in ('body', 'FL', 'FR', 'RL', 'RR', 'TG', 'wFL', 'wFR', 'wRL', 'wRR'):
        pass
lo, hi = bbox([o for o in bpy.context.scene.objects if o.type == 'MESH'])
print("RIG size", [round(v, 3) for v in (hi - lo)], "parts", sorted(groups), "wheels", sorted(wheels))

# keep only our roots: the source's empties and their leftovers go
for o in list(bpy.context.scene.objects):
    if o.type == 'EMPTY' and o.name not in ('body', 'FL', 'FR', 'RL', 'RR', 'TG', 'wFL', 'wFR', 'wRL', 'wRR'):
        for c in o.children:
            mw = c.matrix_world.copy(); c.parent = None; c.matrix_world = mw
        bpy.data.objects.remove(o)

bpy.ops.export_scene.gltf(filepath=out, export_format='GLB', export_yup=True, export_extras=False, export_animations=False)
print("RIG wrote", out)

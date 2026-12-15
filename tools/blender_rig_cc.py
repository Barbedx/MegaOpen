# The bought Mégane II CC (Swan3DStudios, "Renault Megane CC (2003 - 2006)", the
# OBJ of the set) into the car view's layout, with the parts the CC moves:
#
#   body                        the shell, interior, lamps that stay
#     lamp_<what>_<L|R>|<kind>  each lamp's glass on its own node (its own material)
#   FL, FR                      doors, hinged at the front edge (axis y)
#     WIN_FL, WIN_FR            the door glass (slides down, roof)
#   WIN_RL, WIN_RR              the rear quarter glass (slides down, roof)
#   HOOD                        hinged at its rear edge (axis z)
#   TGR                         the boot lid's rear hinge (the roof takes the boot)
#     TG                        the boot lid's front hinge (the boot opens)
#   RR                          the roof's rear half with the rear window, pivot at the C-pillar's foot
#     RF                        the front half (glass panel, header), hinged to RR
#   wFL, wFR, wRL, wRR          wheels
#
# Meshes are named "<node>|<kind>" (kinds of tools/glb_author_materials.js), x forward,
# y up, z right, the ground at y = 0, metres. The source: inches, X right, Y forward, Z up.
#
#   blender -b --factory-startup --python tools/blender_rig_cc.py -- in.obj out.glb [preview_prefix]
#
# The source is a paid model (no redistribution): the .obj and the .glb stay out of git.
import sys
import math
import bpy
import bmesh
from mathutils import Vector, Matrix

argv = sys.argv[sys.argv.index("--") + 1:]
src, out = argv[0], argv[1]
PREVIEW = argv[2] if len(argv) > 2 else None

K = 0.0254
bpy.ops.wm.read_factory_settings(use_empty=True)
bpy.ops.wm.obj_import(filepath=src, use_split_groups=True)
src_objs = [o for o in bpy.context.scene.objects if o.type == 'MESH']
ZMIN = min((o.matrix_world @ Vector(c)).z for o in src_objs for c in o.bound_box)


def B(xs, ys, zs):
    """Source inches -> Blender export frame (X forward, Y left, Z up, metres)."""
    return Vector((ys * K, -xs * K, (zs - ZMIN) * K))


# --- the cuts, in source inches ---
DOOR_REAR = -18.8      # the doors' rear edge
ROOF_FRONT = 12.5      # behind the windscreen's top edge: the roof's header moves, the A-pillars stay
ROOF_SPLIT = -24.7     # the two panels meet where the glass roof meets the rear window
HEADLINER_Z = 20.5

KIND = {
    "BodyPaintMetalicGloss": "paint", "FrameBlack": "black", "WindowBlack": "black",
    "WindowTransparent": "glass", "Chrome": "chrome", "Rims": "metal", "interior": "dash",
    "Red_glass": "red", "Red_chrome": "red3", "Reflector": "red3", "Orange_glass": "amber",
    "WindowClear": "lens", "white_tinted_glass": "lens", "Tire_Tread": "tire", "Sidewall": "tire",
    "Brake_disc": "disc",
}

# lamp glass: source group -> node stem (the side comes from x)
LAMPS = {
    "Headlight_main_lights": "lamp_low",      # the outer reflector: dipped (verify on the car)
    "Headlight_bulbs": "lamp_high",           # the inner one: main beam
    "Headlight_glasses": "lamp_head",         # the cover: side lights glow through it
    "Headlight_signal_bulb": "lamp_indF",
    "Side_signals_glass": "lamp_indS",
    "Signals_light_bulbs": "lamp_indS",
    "Rear_signal_bulbs": "lamp_indR",
    "Taillight_red_bulbs": "lamp_tail",
    "Taillight_glass": "lamp_tailglass",
    "Reverse_light_bulb": "lamp_rev",
    "Taillight_glass_clear": "lamp_disc",     # the tail lamp's clear disc: the bulbs behind it do not show
    "Taillight_reverse_light": "lamp_disc",
    "Fog_light_glass": "lamp_fog",
    "Fog_light_bulb": "lamp_fog",
    "Brake_light_glass": "lamp_brake3",
}
ON_LID = {"Trunk_lid", "Antenna", "Brake_light", "Brake_light_glass", "Brake_light_reflector",
          "Rear_logos", "Rear_logo_black_plastic"}
ON_DOOR = {"Doors", "Door_handles", "Doors_readers", "Wing_mirrors", "Wing_mirror_caps", "Wing_mirror_arms"}
WHEEL = ("Tire", "Rim", "Wheel_nuts", "Air_vent")


def side(x):
    return "L" if x < 0 else "R"      # the source's left is -X (the wheel is there: LHD)


def roof_half(y):
    return "RF" if y > ROOF_SPLIT else "RR"


def where(name, c):
    """(node, lamp?) for a face of source group [name] with centroid c (inches)."""
    base = name.split(".")[0]
    if base.startswith(WHEEL):
        return "w" + ("F" if c.y > 0 else "R") + side(c.x)
    if base in LAMPS:
        return f"{LAMPS[base]}_{side(c.x)}"
    if base == "Headlight_chrome_interior" and abs(abs(c.x) - 28.9) < 2.6 and abs(c.y - 69.4) < 2.6 and abs(c.z) < 2.6:
        return f"lamp_indF_{side(c.x)}"          # the indicator's reflector: its bulb alone is a speck
    if base in ON_LID:
        return "TG"
    if base in ON_DOOR:
        return "F" + side(c.x)
    if base == "Hood":
        return "HOOD"
    if base == "Roof":
        return "body" if c.y > ROOF_FRONT else roof_half(c.y)
    if base in ("Sunroof", "Rear_window"):
        return roof_half(c.y)
    if base == "Windows_black":
        if c.z > HEADLINER_Z and c.y < ROOF_FRONT:
            return roof_half(c.y)
        if c.y < DOOR_REAR and c.z > 12.0:     # the rear quarter glass's black edge: down with the glass
            return ("WIN_R" + side(c.x)) if abs(c.x) > 14.0 else "RR"
        return "body"
    if base == "Side_windows":
        return ("WIN_F" if c.y > DOOR_REAR else "WIN_R") + side(c.x)
    if base == "Side_window_frames":
        if c.z > HEADLINER_Z and c.y < ROOF_FRONT:
            return roof_half(c.y)
        return ("WIN_F" if c.y > DOOR_REAR else "WIN_R") + side(c.x)   # the glass's frames go down with it
    if base == "Interior_base":
        if c.z > HEADLINER_Z and c.y < ROOF_FRONT:
            return roof_half(c.y)
        if abs(c.x) > 24.0 and DOOR_REAR < c.y < 33.0 and -17.0 < c.z < 10.5:
            return "F" + side(c.x)          # the door card (all of it: |x| 24..30)
        if c.y < DOOR_REAR and c.z > 14.0 and abs(c.x) > 14.0:
            return "WIN_R" + side(c.x)      # the rear quarter trim above the belt: down with the glass
        return "body"
    return "body"


# --- split every source group into its nodes, by face ---
pieces = {}   # node -> list of (object, kind)
for o in src_objs:
    me = o.data
    mats = [m.name if m else "" for m in me.materials]
    labels = {}
    for p in me.polygons:
        c = o.matrix_world @ p.center
        labels.setdefault((where(o.name, c), mats[p.material_index] if mats else ""), []).append(p.index)
    for (node, mat), idx in labels.items():
        keep = set(idx)
        no = o.copy(); no.data = me.copy(); bpy.context.scene.collection.objects.link(no)
        bm = bmesh.new(); bm.from_mesh(no.data)
        bmesh.ops.delete(bm, geom=[f for f in bm.faces if f.index not in keep], context='FACES')
        bm.to_mesh(no.data); bm.free()
        kind = KIND.get(mat.split(".")[0], "grey")
        if node.startswith("w"):
            kind = "tire" if kind == "tire" else ("rim" if kind == "metal" else kind)
        pieces.setdefault(node, []).append((no, kind))
    bpy.data.objects.remove(o)

# into our frame: Blender X = y, Y = -x, Z = z - zmin, metres
to_b = Matrix(((0, K, 0, 0), (-K, 0, 0, 0), (0, 0, K, -ZMIN * K), (0, 0, 0, 1)))
for lst in pieces.values():
    for o, _ in lst:
        o.data.transform(to_b @ o.matrix_world)
        o.data.update()
        o.matrix_world = Matrix.Identity(4)


def bbox(objs):
    bpy.context.view_layer.update()
    b = [o.matrix_world @ Vector(c) for o in objs for c in o.bound_box]
    return (Vector((min(p.x for p in b), min(p.y for p in b), min(p.z for p in b))),
            Vector((max(p.x for p in b), max(p.y for p in b), max(p.z for p in b))))


def empty(name, at, parent=None):
    e = bpy.data.objects.new(name, None)
    bpy.context.scene.collection.objects.link(e)
    e.location = at
    if parent is not None:
        bpy.context.view_layer.update()
        e.parent = parent
        e.matrix_parent_inverse = parent.matrix_world.inverted()
    return e


def join(objs, name):
    """One mesh object from [objs] (world space kept)."""
    if len(objs) > 1:
        ctx = {"active_object": objs[0], "selected_editable_objects": objs, "selected_objects": objs}
        with bpy.context.temp_override(**ctx):
            bpy.ops.object.join()
    o = objs[0]; o.name = name; o.data.name = name
    return o


def adopt(parent, node, lst):
    """[lst]'s meshes, one per kind, under [parent] named "<node>|<kind>", vertices in its space."""
    bpy.context.view_layer.update()
    inv = parent.matrix_world.inverted()
    by = {}
    for o, k in lst:
        by.setdefault(k, []).append(o)
    for k, objs in by.items():
        o = join(objs, f"{node}|{k}")
        o.data.transform(inv @ o.matrix_world)
        o.parent = parent
        o.matrix_parent_inverse = Matrix.Identity(4)
        o.matrix_basis = Matrix.Identity(4)


def mesh_of(node):
    return [o for o, _ in pieces.get(node, [])]


body = empty("body", (0, 0, 0))
# lamps first (their own nodes under body, or the lid's for the high brake lamp)
lid_lamps = [n for n in pieces if n.startswith("lamp_brake3")]

# doors: hinge at the front edge, outer face, mid height; their glass slides inside
doors = {}
for s in ("L", "R"):
    n = "F" + s
    lo, hi = bbox(mesh_of(n))
    outer = 0.88 if s == "L" else -0.88       # the skin, not the mirror
    d = empty(n, (hi.x, outer, (lo.z + hi.z) / 2))
    doors[s] = d
    adopt(d, n, pieces[n])
    glo, ghi = bbox(mesh_of("WIN_F" + s))
    w = empty("WIN_F" + s, ((glo.x + ghi.x) / 2, (glo.y + ghi.y) / 2, glo.z), d)
    adopt(w, "WIN_F" + s, pieces["WIN_F" + s])
    glo, ghi = bbox(mesh_of("WIN_R" + s))
    w = empty("WIN_R" + s, ((glo.x + ghi.x) / 2, (glo.y + ghi.y) / 2, glo.z), body)
    adopt(w, "WIN_R" + s, pieces["WIN_R" + s])

# hood: hinge at its rear edge, top
lo, hi = bbox(mesh_of("HOOD"))
adopt(empty("HOOD", (lo.x, 0, hi.z)), "HOOD", pieces["HOOD"])

# boot lid: TGR at the rear edge (low), TG at the front edge (high)
lo, hi = bbox(mesh_of("TG"))
tgr = empty("TGR", (lo.x, 0, lo.z + 0.12), body)
tg = empty("TG", (hi.x, 0, hi.z - 0.03), tgr)
adopt(tg, "TG", pieces["TG"])
for n in lid_lamps:
    adopt(tg, n, pieces[n])

# roof: RR's pivot at the C-pillar's foot, RF's at the joint between the halves
lo, hi = bbox(mesh_of("RR"))
rr = empty("RR", (lo.x + 0.05, 0, lo.z), body)
adopt(rr, "RR", pieces["RR"])
flo, fhi = bbox(mesh_of("RF"))
rf = empty("RF", (flo.x, 0, fhi.z - 0.02), rr)
adopt(rf, "RF", pieces["RF"])

# wheels
for n in ("wFL", "wFR", "wRL", "wRR"):
    lo, hi = bbox(mesh_of(n))
    adopt(empty(n, (lo + hi) / 2), n, pieces[n])

# number plates: a quad each (EU 520 x 112 mm) on the flat of the bumpers, UVs 0..1, a material of
# their own ("plate"); the view draws the owner's text on it (models.json "plates")
def plate(name, at, facing, parent):
    w, h = 0.520, 0.112
    me = bpy.data.meshes.new(name)
    f = 1 if facing > 0 else -1
    # Blender frame: X forward, Y left, Z up; the plate stands in the Y-Z plane facing +-X
    vs = [(0, f * w / 2, -h / 2), (0, -f * w / 2, -h / 2), (0, -f * w / 2, h / 2), (0, f * w / 2, h / 2)]
    me.from_pydata(vs, [], [(0, 1, 2, 3)])
    uv = me.uv_layers.new(name="UVMap")
    for li, (u, v) in zip(range(4), [(1, 0), (0, 0), (0, 1), (1, 1)]):
        uv.data[li].uv = (u, v)
    o = bpy.data.objects.new(name, me)
    bpy.context.scene.collection.objects.link(o)
    o.location = at
    pieces.setdefault(name, []).append((o, "plate"))
    return o


bpy.context.view_layer.update()
# measured on the source (tools/probe: the flats facing out): front y 85.8 in, z -10.5..-7.3; rear y -85.9 in, z -10..-3.5
plate_F = plate("plate_F", B(0, 85.95, -8.9), 1, body)
plate_R = plate("plate_R", B(0, -86.05, -6.6), -1, body)

# what is left: the body and its lamps
for n, lst in pieces.items():
    if n in ("body",) or n.startswith(("lamp_", "plate_")) and n not in lid_lamps:
        adopt(body, n, lst)

# --- thin: the source is 341k triangles, the view wants ~70k ---
# Only the heavy, dark or round parts are thinned: decimating the paint dented the panels (owner, 2026-12-11)
RATIO = {"tire": 0.06, "rim": 0.15, "dash": 0.4, "metal": 0.5, "black": 0.5, "red3": 0.5}
tris0 = tris1 = 0
for o in bpy.context.scene.objects:
    if o.type != 'MESH':
        continue
    n0 = sum(len(p.vertices) - 2 for p in o.data.polygons); tris0 += n0
    kind = o.name.split("|")[1]
    r = RATIO.get(kind, 1.0)
    if o.name.startswith(("lamp_", "plate_")) or n0 < 800:
        r = 1.0
    if r < 1.0:
        m = o.modifiers.new("dec", 'DECIMATE'); m.ratio = r
        with bpy.context.temp_override(object=o, active_object=o):
            bpy.ops.object.modifier_apply(modifier="dec")
    tris1 += sum(len(p.vertices) - 2 for p in o.data.polygons)
print(f"RIG triangles {tris0} -> {tris1}")

for o in bpy.context.scene.objects:
    if o.type == 'MESH':
        o.data.materials.clear()
        # lamps keep a material of their own: the view lights each one alone
        mname = o.name if o.name.startswith(("lamp_", "plate_")) else o.name.split("|")[1]
        mat = bpy.data.materials.get(mname) or bpy.data.materials.new(mname)
        o.data.materials.append(mat)

lo, hi = bbox([o for o in bpy.context.scene.objects if o.type == 'MESH'])
print("RIG size", [round(v, 3) for v in (hi - lo)], "nodes", sorted(o.name for o in bpy.context.scene.objects if o.type == 'EMPTY'))
for n in ("FL", "HOOD", "TGR", "TG", "RR", "RF", "WIN_FL", "wFL"):
    print("RIG pivot", n, [round(v, 3) for v in bpy.data.objects[n].matrix_world.translation])
bpy.ops.export_scene.gltf(filepath=out, export_format='GLB', export_yup=True, export_extras=False,
                          export_animations=False, export_apply=True)
print("RIG wrote", out)

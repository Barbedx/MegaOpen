# The car without its roof, from a car .glb in BoardLauncher's layout (parts as
# scene roots, meshes "<part>|<material>"; tools/glb_merge_parts.js).
#
#   blender -b --factory-startup --python tools/blender_cut_roof.py -- in.glb out.glb [belt] [screen_top_x] [png]
#
# Deletes, behind the windscreen's top edge and above the belt line: the roof,
# the pillars, the side and rear glass, the door window frames, the headliner.
# Keeps the windscreen with its frame and the A-pillars, the cabin, the seats.
# Coordinates are glTF's (x forward, y up, z right); Blender's are x, -z, y.
#
# Defaults are the Mégane II Grand Tour's (megane.glb): belt y 0.86, the
# windscreen from (x 1.22, y 1.0) up to (x 0.5, y 1.36).
import sys
import bpy
import bmesh
from mathutils import Vector

argv = sys.argv[sys.argv.index("--") + 1:]
src, out = argv[0], argv[1]
BELT = float(argv[2]) if len(argv) > 2 else 0.86
TOP_X = float(argv[3]) if len(argv) > 3 else 0.48
PNG = argv[4] if len(argv) > 4 else ""
HEADLINER = 1.24          # the cabin's lining above this height goes too
SCREEN_HALF_WIDTH = 0.74  # the windscreen glass: |z| below this

bpy.ops.wm.read_factory_settings(use_empty=True)
bpy.ops.import_scene.gltf(filepath=src)


def gl(v):
    """Blender world (x, y, z) → glTF (x, y, z)."""
    return Vector((v.x, v.z, -v.y))


cut_faces = 0
for o in list(bpy.context.scene.objects):
    if o.type != 'MESH':
        continue
    name = o.name.split('.')[0]
    kind = name.split('|')[1] if '|' in name else ''
    part = name.split('|')[0]
    me = o.data
    bm = bmesh.new()
    bm.from_mesh(me)
    mw = o.matrix_world
    doomed = []
    for f in bm.faces:
        c = gl(mw @ f.calc_center_median())
        if part.startswith('w'):
            continue                           # wheels stay
        if kind == 'glass':
            # the doors' glass goes down; of the body's, only the windscreen stays
            keep = part == 'body' and c.x > TOP_X - 0.05 and abs(c.z) < SCREEN_HALF_WIDTH and c.y > BELT - 0.1
            if not keep and c.y > BELT - 0.12:
                doomed.append(f)
            continue
        if kind == 'dash' and c.y > HEADLINER and c.x < TOP_X + 0.1:
            doomed.append(f)                   # the headliner
            continue
        if c.y > BELT and c.x < TOP_X:
            doomed.append(f)                   # roof, pillars, frames behind the screen's top
            continue
        if part in ('FL', 'FR', 'RL', 'RR') and c.y > BELT + 0.02:
            doomed.append(f)                   # the doors' window frames, front ones too
    if doomed:
        bmesh.ops.delete(bm, geom=doomed, context='FACES')
        cut_faces += len(doomed)
        bm.to_mesh(me)
    bm.free()

print("CUT", cut_faces, "faces")


def add_quads(obj_name, quads):
    """Adds quads (4 glTF points each) to the mesh object [obj_name], in its first material."""
    o = bpy.data.objects.get(obj_name)
    if o is None:
        print("NO", obj_name); return
    inv = o.matrix_world.inverted()
    bm = bmesh.new(); bm.from_mesh(o.data)
    for q in quads:
        vs = [bm.verts.new(inv @ Vector((p[0], -p[2], p[1]))) for p in q]
        bm.faces.new(vs)
    bm.to_mesh(o.data); bm.free()


def box(x0, x1, y0, y1, z0, z1):
    """A box's six faces, glTF coordinates."""
    p = lambda x, y, z: (x, y, z)
    return [
        [p(x0, y1, z0), p(x1, y1, z0), p(x1, y1, z1), p(x0, y1, z1)],
        [p(x0, y0, z0), p(x0, y0, z1), p(x1, y0, z1), p(x1, y0, z0)],
        [p(x0, y0, z0), p(x1, y0, z0), p(x1, y1, z0), p(x0, y1, z0)],
        [p(x0, y0, z1), p(x0, y1, z1), p(x1, y1, z1), p(x1, y0, z1)],
        [p(x0, y0, z0), p(x0, y1, z0), p(x0, y1, z1), p(x0, y0, z1)],
        [p(x1, y0, z0), p(x1, y0, z1), p(x1, y1, z1), p(x1, y1, z0)],
    ]


# The rear deck over the boot, behind the rear seats (a CC with its roof stowed), in the body colour.
DECK_FRONT, DECK_BACK, DECK_HALF = -0.95, -2.02, 0.80
add_quads("body|paint", box(DECK_BACK, DECK_FRONT, BELT - 0.04, BELT + 0.02, -DECK_HALF, DECK_HALF))
# Black seals along the cut: they hide its ragged edge (body sides behind the doors, the doors' tops).
seal = lambda x0, x1, z: box(x0, x1, BELT - 0.03, BELT + 0.035, z - 0.035, z + 0.035)
add_quads("body|black", seal(DECK_BACK, -0.95, -0.80) + seal(DECK_BACK, -0.95, 0.80) + box(DECK_FRONT - 0.04, DECK_FRONT, BELT - 0.02, BELT + 0.12, -0.80, 0.80))
for part, z in (("FL", -0.84), ("FR", 0.84), ("RL", -0.84), ("RR", 0.84)):
    o = bpy.data.objects.get(part + "|black")
    if o is None:
        continue
    # the door's span along x, in world space
    xs = [ (o.matrix_world @ v.co).x for v in o.data.vertices ]
    if xs:
        add_quads(part + "|black", seal(min(xs) + 0.03, max(xs) - 0.03, z))
bpy.ops.export_scene.gltf(filepath=out, export_format='GLB', export_yup=True, export_apply=False,
                          export_extras=False, export_animations=False)

if PNG:
    sc = bpy.context.scene
    sc.render.engine = 'BLENDER_EEVEE'
    sc.render.resolution_x, sc.render.resolution_y = 900, 500
    w = bpy.data.worlds.new("w"); w.use_nodes = True
    w.node_tree.nodes["Background"].inputs[0].default_value = (0.5, 0.52, 0.56, 1)
    sc.world = w
    cam = bpy.data.objects.new("cam", bpy.data.cameras.new("cam")); sc.collection.objects.link(cam); sc.camera = cam
    cam.data.lens = 35
    for tag, pos in (("a", (4.6, 5.4, 2.6)), ("b", (-5.0, 4.2, 3.2))):
        cam.location = pos
        cam.rotation_euler = (Vector((0.1, 0, 0.7)) - Vector(pos)).to_track_quat('-Z', 'Y').to_euler()
        sc.render.filepath = f"{PNG}_{tag}.png"
        bpy.ops.render.render(write_still=True)

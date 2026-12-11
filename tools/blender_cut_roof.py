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
# Where the boot lid begins (a sedan, given): nothing behind it is cut, the lid stays whole.
DECK_BACK = float(argv[5]) if len(argv) > 5 else -2.02
SEDAN = len(argv) > 5
DECK_FRONT, DECK_HALF = -0.95, 0.80   # the rear deck: from behind the rear seats, its half width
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
    inv = mw.inverted()
    # straight cuts first: along the belt, and across behind the windscreen's top
    # (deleting whole triangles left a saw-tooth edge)
    if not part.startswith('w') and not (SEDAN and part == 'TG'):
        def plane(co, no):
            p = inv @ Vector((co[0], -co[2], co[1]))
            n = (inv.to_3x3().inverted().transposed() @ Vector((no[0], -no[2], no[1]))).normalized()
            geom = bm.verts[:] + bm.edges[:] + bm.faces[:]
            bmesh.ops.bisect_plane(bm, geom=geom, plane_co=p, plane_no=n)
        plane((0, BELT, 0), (0, 1, 0))
        plane((TOP_X, 0, 0), (1, 0, 0))
        if SEDAN:
            plane((DECK_BACK, 0, 0), (1, 0, 0))
    doomed = []
    for f in bm.faces:
        c = gl(mw @ f.calc_center_median())
        if part.startswith('w'):
            continue                           # wheels stay
        if SEDAN and (part == 'TG' or c.x < DECK_BACK - 0.02):
            continue                           # the boot and its surround stay
        if kind == 'glass':
            # the doors' glass goes down; of the body's, only the windscreen stays
            # the windscreen faces forward and up; a side glass (the quarter light by the pillar) faces sideways
            n = gl((mw.to_3x3().inverted().transposed() @ f.normal).normalized())
            keep = part == 'body' and c.x > TOP_X - 0.05 and abs(c.z) < SCREEN_HALF_WIDTH and c.y > BELT - 0.1 and abs(n.z) < 0.55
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


# The rear deck over the boot, behind the rear seats (a CC with its roof stowed), in the body colour,
# just under the belt; a thin black strip along its front edge.
add_quads("body|paint", box(DECK_BACK, DECK_FRONT, BELT - 0.05, BELT - 0.01, -DECK_HALF, DECK_HALF))
add_quads("body|black", box(DECK_FRONT - 0.03, DECK_FRONT, BELT - 0.05, BELT + 0.005, -DECK_HALF, DECK_HALF))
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

# A look at a car model: its size, its objects and materials, and renders from
# the front-left and rear-left, normalised to the car's length (whatever the
# file's scale and axes).
#
#   blender -b --factory-startup --python tools/blender_survey.py -- in.glb out_prefix
import sys
import bpy
from mathutils import Vector

argv = sys.argv[sys.argv.index("--") + 1:]
src, out = argv[0], argv[1]
bpy.ops.wm.read_factory_settings(use_empty=True)
if src.lower().endswith((".glb", ".gltf")):
    bpy.ops.import_scene.gltf(filepath=src)
else:
    bpy.ops.wm.obj_import(filepath=src)

meshes = [o for o in bpy.context.scene.objects if o.type == 'MESH']
pts = [o.matrix_world @ Vector(c) for o in meshes for c in o.bound_box]
mn = Vector((min(p.x for p in pts), min(p.y for p in pts), min(p.z for p in pts)))
mx = Vector((max(p.x for p in pts), max(p.y for p in pts), max(p.z for p in pts)))
size = mx - mn
tris = sum(sum(len(p.vertices) - 2 for p in o.data.polygons) for o in meshes)
print("SURVEY size", [round(v, 3) for v in size], "min", [round(v, 3) for v in mn], "objects", len(meshes), "tris", tris)
mats = {}
for o in meshes:
    for m in o.data.materials:
        if m: mats[m.name] = mats.get(m.name, 0) + 1
print("SURVEY materials", sorted(mats.items(), key=lambda x: -x[1])[:40])
big = sorted(meshes, key=lambda o: -len(o.data.polygons))[:40]
for o in big:
    b = [o.matrix_world @ Vector(c) for c in o.bound_box]
    lo = [round(min(p[i] for p in b), 2) for i in range(3)]; hi = [round(max(p[i] for p in b), 2) for i in range(3)]
    print("SURVEY obj", o.name, len(o.data.polygons), [m.name for m in o.data.materials if m][:3], lo, hi)

c = (mn + mx) / 2
L = max(size.x, size.y)
sc = bpy.context.scene
sc.render.engine = 'BLENDER_EEVEE'
sc.render.resolution_x, sc.render.resolution_y = 800, 480
w = bpy.data.worlds.new("w"); w.use_nodes = True
w.node_tree.nodes["Background"].inputs[0].default_value = (0.55, 0.57, 0.6, 1)
w.node_tree.nodes["Background"].inputs[1].default_value = 1.4
sc.world = w
cam = bpy.data.objects.new("cam", bpy.data.cameras.new("cam")); sc.collection.objects.link(cam); sc.camera = cam
cam.data.lens = 40
# the long axis is the car's length; look along both ends of it
long_x = size.x >= size.y
for tag, s in (("end1", 1), ("end2", -1), ("side", 0)):
    if s:
        d = Vector((s * 1.0, 0.75, 0.35)) if long_x else Vector((0.75, s * 1.0, 0.35))
    else:
        d = Vector((0.0, 1.0, 0.25)) if long_x else Vector((1.0, 0.0, 0.25))
    cam.location = c + d.normalized() * L * 1.35
    cam.rotation_euler = (c - cam.location).to_track_quat('-Z', 'Y').to_euler()
    sc.render.filepath = f"{out}_{tag}.png"
    bpy.ops.render.render(write_still=True)

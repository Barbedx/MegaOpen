"""A studio render of a car .glb (the car view's layout or any): Cycles on the
GPU, AgX, a dark glossy floor and soft area lights. After 3d prints/flexi_v2/render_pretty.py.

blender -b --factory-startup --python tools/blender_render_car.py -- out_prefix car.glb [az el ...]
Env RENDER_SAMPLES (default 128), RENDER_SIZE "1600x900".
"""
import sys, os, math
import bpy
from mathutils import Vector

argv = sys.argv[sys.argv.index("--") + 1:]
out, src = argv[0], argv[1]
views = [float(v) for v in argv[2:]] or [215, 14, 320, 18]
views = list(zip(views[0::2], views[1::2]))

bpy.ops.wm.read_factory_settings(use_empty=True)
scene = bpy.context.scene
prefs = bpy.context.preferences.addons["cycles"].preferences
for backend in ("OPTIX", "CUDA"):
    try:
        prefs.compute_device_type = backend
        prefs.get_devices()
        if any(d.type == backend for d in prefs.devices):
            break
    except TypeError:
        continue
for d in prefs.devices:
    d.use = d.type != "CPU"
scene.render.engine = "CYCLES"
scene.cycles.device = "GPU"
scene.cycles.samples = int(os.environ.get("RENDER_SAMPLES", 128))
scene.cycles.use_denoising = True
w, h = (int(v) for v in os.environ.get("RENDER_SIZE", "1600x900").split("x"))
scene.render.resolution_x, scene.render.resolution_y = w, h
scene.view_settings.view_transform = "AgX"
scene.view_settings.look = "AgX - Medium High Contrast"

bpy.ops.import_scene.gltf(filepath=src)
meshes = [o for o in scene.objects if o.type == "MESH"]
# Cycles shows glTF's blended glass nearly opaque: see-through here, as the car view draws it
for m in bpy.data.materials:
    if m.name.split(".")[0] in ("glass", "lens") and m.use_nodes:
        p = m.node_tree.nodes.get("Principled BSDF")
        if p:
            p.inputs["Alpha"].default_value = 0.18 if m.name.startswith("glass") else 0.12
            for l in list(p.inputs["Alpha"].links): m.node_tree.links.remove(l)
pts = [o.matrix_world @ Vector(c) for o in meshes for c in o.bound_box]
lo = Vector((min(p.x for p in pts), min(p.y for p in pts), min(p.z for p in pts)))
hi = Vector((max(p.x for p in pts), max(p.y for p in pts), max(p.z for p in pts)))
centre = (lo + hi) / 2
size = max(hi.x - lo.x, hi.y - lo.y)

# the floor: dark, a little glossy, so the car stands on its reflection
bpy.ops.mesh.primitive_plane_add(size=size * 12, location=(centre.x, centre.y, lo.z))
floor = bpy.context.object
fm = bpy.data.materials.new("floor"); fm.use_nodes = True
b = fm.node_tree.nodes["Principled BSDF"]
b.inputs["Base Color"].default_value = (0.012, 0.013, 0.016, 1)
b.inputs["Roughness"].default_value = 0.18
floor.data.materials.append(fm)

# a dim cool world, three soft lights (key, rim, fill) and a long strip above for the paint's highlight
world = bpy.data.worlds.new("w"); world.use_nodes = True
world.node_tree.nodes["Background"].inputs[0].default_value = (0.010, 0.011, 0.015, 1)
world.node_tree.nodes["Background"].inputs[1].default_value = 1.0
scene.world = world


def area_light(name, loc, energy, size_, color=(1, 1, 1), shape="RECTANGLE", size_y=None):
    d = bpy.data.lights.new(name, "AREA")
    d.energy = energy; d.color = color; d.shape = shape
    d.size = size_; d.size_y = size_y or size_
    o = bpy.data.objects.new(name, d); scene.collection.objects.link(o)
    o.location = centre + Vector(loc)
    o.rotation_euler = (centre - o.location).to_track_quat("-Z", "Y").to_euler()
    return o


area_light("key", (3.0, -5.0, 6.0), 1400, 4.0)
area_light("rim", (-6.0, 3.0, 3.5), 700, 3.0, (0.8, 0.88, 1.0))
area_light("fill", (5.0, 4.0, 2.0), 260, 3.0, (1.0, 0.95, 0.9))
strip = area_light("strip", (0, 0, 5.5), 900, 6.0, size_y=0.6)

cam = bpy.data.objects.new("cam", bpy.data.cameras.new("cam")); scene.collection.objects.link(cam); scene.camera = cam
cam.data.lens = 50
target = centre + Vector((0, 0, -0.1 * (hi.z - lo.z)))
for i, (az, el) in enumerate(views):
    a, e = math.radians(az), math.radians(el)
    dist = size * 1.35
    cam.location = target + Vector((math.cos(e) * math.cos(a), math.cos(e) * math.sin(a), math.sin(e))) * dist
    cam.rotation_euler = (target - cam.location).to_track_quat("-Z", "Y").to_euler()
    scene.render.filepath = f"{out}_{i}.png"
    bpy.ops.render.render(write_still=True)
    print("RENDER", scene.render.filepath)

# Lays an iPhone scan of the owner's CC next to the car view's model, same camera, for the eye (and a silhouette overlay).
#
#   blender -b --factory-startup --python tools/blender_scan_compare.py -- scan.(glb|usdz|obj|ply|fbx) model.glb out_prefix [scan_scale] [scan_rot_z_deg]
#
# The scan is scaled so its longest horizontal extent is the model's (4.36 m), put on the ground (min z = 0) and centred;
# [scan_scale] overrides the scale (an iPhone scan is in metres, usually right), [scan_rot_z_deg] turns it about the
# vertical axis (the scan's front must look to +x like the model's; Blender's world: x forward, y left, z up here, as the
# glTF import gives it). Writes <out>_scan_{side,front,rear34,top}.png and <out>_model_*.png (flat colours, transparent background); then
#   python tools/scan_overlay.py <out>   makes <out>_overlay_*.png: both grey, scan only red, model only cyan.
import sys, os, math
import bpy, mathutils

argv = sys.argv[sys.argv.index("--") + 1:]
scan, model, prefix = argv[0], argv[1], argv[2]
scale_override = float(argv[3]) if len(argv) > 3 and argv[3] != "-" else None
rot = math.radians(float(argv[4])) if len(argv) > 4 else 0.0

bpy.ops.wm.read_factory_settings(use_empty=True)


def import_any(path):
    before = set(bpy.data.objects)
    ext = os.path.splitext(path)[1].lower()
    if ext in ('.glb', '.gltf'): bpy.ops.import_scene.gltf(filepath=path)
    elif ext in ('.usd', '.usdz', '.usdc', '.usda'): bpy.ops.wm.usd_import(filepath=path)
    elif ext == '.obj': bpy.ops.wm.obj_import(filepath=path)
    elif ext == '.ply': bpy.ops.wm.ply_import(filepath=path)
    elif ext == '.fbx': bpy.ops.import_scene.fbx(filepath=path)
    else: raise SystemExit("unknown format " + ext)
    return [o for o in bpy.data.objects if o not in before]


def bbox(objs):
    mn = mathutils.Vector((1e9,) * 3); mx = mathutils.Vector((-1e9,) * 3)
    for o in objs:
        if o.type != 'MESH': continue
        for c in o.bound_box:
            w = o.matrix_world @ mathutils.Vector(c)
            for i in range(3): mn[i] = min(mn[i], w[i]); mx[i] = max(mx[i], w[i])
    return mn, mx


m_objs = import_any(model)
mmn, mmx = bbox(m_objs)
s_objs = import_any(scan)
# a root for the scan so it can be turned and scaled as one
root = bpy.data.objects.new("scanroot", None); bpy.context.scene.collection.objects.link(root)
for o in s_objs:
    if o.parent is None: o.parent = root
bpy.context.view_layer.update()
smn, smx = bbox(s_objs)
ext = smx - smn
longest = max(ext.x, ext.y)
k = scale_override or ((mmx.x - mmn.x) / longest)
root.rotation_euler = (0, 0, rot); root.scale = (k, k, k)
bpy.context.view_layer.update()
smn, smx = bbox(s_objs)
root.location = ((mmn.x + mmx.x) / 2 - (smn.x + smx.x) / 2, (mmn.y + mmx.y) / 2 - (smn.y + smx.y) / 2, mmn.z - smn.z)
bpy.context.view_layer.update()
print("SCAN scale", k, "model length", mmx.x - mmn.x, "scan extents", tuple(smx - smn))

sc = bpy.context.scene
sc.render.engine = 'BLENDER_WORKBENCH'
sc.display.shading.light = 'FLAT'
sc.world = bpy.data.worlds.new('w'); sc.world.color = (1, 1, 1)
sc.render.resolution_x, sc.render.resolution_y = 1000, 600
sc.render.film_transparent = True            # the overlay takes its masks from the alpha
sc.render.image_settings.color_mode = 'RGBA'
sc.view_settings.view_transform = 'Standard'
cam = bpy.data.objects.new('c', bpy.data.cameras.new('c')); sc.collection.objects.link(cam); sc.camera = cam
cam.data.type = 'ORTHO'


def tint(objs, rgb, alpha=1.0):
    mat = bpy.data.materials.new("t"); mat.diffuse_color = (*rgb, alpha)
    for o in objs:
        if o.type == 'MESH':
            o.data.materials.clear(); o.data.materials.append(mat)
    return mat


sc.display.shading.color_type = 'MATERIAL'
ctr = (mmn + mmx) / 2
views = {"side": (0, -1, 0), "front": (1, 0, 0), "rear34": (-0.8, -0.7, 0.35), "top": (0, 0, 1)}


def shoot(name, show_scan, show_model, cs, cm):
    for o in s_objs: o.hide_render = not show_scan
    for o in m_objs: o.hide_render = not show_model
    if show_scan: tint(s_objs, cs)
    if show_model: tint(m_objs, cm)
    for v, d in views.items():
        d = mathutils.Vector(d).normalized()
        cam.location = ctr + d * 12
        cam.rotation_euler = (-d).to_track_quat('-Z', 'Y').to_euler()
        cam.data.ortho_scale = 5.6 if v != "top" else 5.0
        sc.render.filepath = os.path.abspath(f"{prefix}_{name}_{v}.png")
        bpy.ops.render.render(write_still=True)


shoot("scan", True, False, (0.85, 0.2, 0.2), (0, 0, 0))
shoot("model", False, True, (0, 0, 0), (0.2, 0.55, 0.85))
print("DONE")

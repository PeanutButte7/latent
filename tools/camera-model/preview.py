"""Renders the model with Cycles in the same studio, to look at it without a phone.

python preview.py OUT.png [yaw] [pitch] [zoom] [aim]   (degrees; yaw 0 looks at the lens; aim x,y,z in mm)
"""

import math
import os
import sys

import bpy
from mathutils import Vector

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import build_camera  # noqa: E402
import studio  # noqa: E402

out = sys.argv[1]
yaw, pitch, zoom = (float(a) for a in (sys.argv[2:5] + ["28", "16", "1"][len(sys.argv) - 2:])[:3])
aim = Vector([float(v) / 1000 for v in sys.argv[5].split(",")]) if len(sys.argv) > 5 else Vector((0, -0.003, 0.034))

build_camera.build()
scene = bpy.context.scene
hdr = os.path.join(build_camera.WORK, "studio.hdr")
studio.write_hdr(hdr, studio.studio())
world = bpy.data.worlds.new("studio")
scene.world = world
world.use_nodes = True
nodes, links = world.node_tree.nodes, world.node_tree.links
env = nodes.new("ShaderNodeTexEnvironment")
env.image = bpy.data.images.load(hdr)
turn = nodes.new("ShaderNodeMapping")
turn.inputs["Rotation"].default_value[2] = math.radians(90)  # its middle is towards the viewer, at -Y
where = nodes.new("ShaderNodeTexCoord")
links.new(where.outputs["Generated"], turn.inputs["Vector"])
links.new(turn.outputs["Vector"], env.inputs["Vector"])
links.new(env.outputs["Color"], nodes["Background"].inputs["Color"])

# The model turns, the studio and the viewer stay, as in the app.
bpy.data.objects["camera"].rotation_euler[2] = math.radians(-yaw)
bpy.ops.mesh.primitive_plane_add(size=2)
bpy.context.object.is_shadow_catcher = True
camera = bpy.data.objects.new("view", bpy.data.cameras.new("view"))
bpy.context.collection.objects.link(camera)
camera.data.lens = 85
camera.data.clip_start = 0.01
p = math.radians(pitch)
camera.location = aim + Vector((0, -math.cos(p), math.sin(p))) * (0.40 / zoom)
camera.rotation_euler = (math.pi / 2 - p, 0, 0)
scene.camera = camera
scene.render.engine = "CYCLES"
scene.cycles.device = "CPU"
scene.cycles.samples = 48
scene.cycles.use_denoising = True
scene.render.threads_mode = "FIXED"
scene.render.threads = 8
scene.render.film_transparent = True
scene.render.resolution_x, scene.render.resolution_y = 1000, 760
scene.view_settings.view_transform = "AgX" if "--agx" in sys.argv else "Filmic"
scene.view_settings.look = "Medium High Contrast" if "Medium High Contrast" in str(scene.view_settings.bl_rna.properties["look"].enum_items.keys()) else "None"
scene.render.filepath = os.path.abspath(out)
bpy.ops.render.render(write_still=True)

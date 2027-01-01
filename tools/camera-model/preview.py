"""Renders a model with Cycles in the same studio, to look at it without a phone.

python preview.py x100v OUT.png [--yaw 28] [--pitch 16] [--zoom 1] [--aim 0,3,34] [--hood round]
Degrees; yaw 0 looks at the lens. --aim is in mm from the middle of the bottom plate: right, forward, up.
"""

import argparse
import math
import os
import sys

import bpy
from mathutils import Vector

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import build_camera  # noqa: E402
import studio  # noqa: E402
from kit import materials  # noqa: E402

THREADS = int(os.environ.get("HERO_THREADS", 6))


def light(turn=0.0, tilt=0.0, strength=1.0):
    """The app's studio around the scene, its middle towards -Y, [turn]ed about the vertical and [tilt]ed after that."""
    hdr = os.path.join(materials.WORK, "studio.hdr")
    studio.write_hdr(hdr, studio.studio())
    world = bpy.data.worlds.new("studio")
    bpy.context.scene.world = world
    world.use_nodes = True
    nodes, links = world.node_tree.nodes, world.node_tree.links
    env = nodes.new("ShaderNodeTexEnvironment")
    env.image = bpy.data.images.load(hdr)
    mapping = nodes.new("ShaderNodeMapping")
    mapping.inputs["Rotation"].default_value = (tilt, 0, math.radians(90) + turn)
    where = nodes.new("ShaderNodeTexCoord")
    links.new(where.outputs["Generated"], mapping.inputs["Vector"])
    links.new(mapping.outputs["Vector"], env.inputs["Vector"])
    links.new(env.outputs["Color"], nodes["Background"].inputs["Color"])
    nodes["Background"].inputs["Strength"].default_value = strength


def hoods(name):
    """Leaves only the hood [name] on the lens."""
    for o in list(bpy.data.objects):
        if o.name.startswith("hood_"):
            o.hide_render = o.name != "hood_" + name


def camera(location, rotation, angle):
    c = bpy.data.objects.new("view", bpy.data.cameras.new("view"))
    bpy.context.collection.objects.link(c)
    c.location, c.rotation_euler = location, rotation
    c.data.angle, c.data.clip_start, c.data.clip_end = angle, 0.01, 100
    bpy.context.scene.camera = c
    return c


def render(out, width, height, samples=48):
    scene = bpy.context.scene
    scene.render.engine = "CYCLES"
    scene.cycles.device = "CPU"
    scene.cycles.samples = samples
    scene.cycles.use_denoising = True
    scene.render.threads_mode = "FIXED"
    scene.render.threads = THREADS
    scene.render.film_transparent = True
    scene.render.resolution_x, scene.render.resolution_y = width, height
    scene.view_settings.view_transform = "Filmic"
    scene.view_settings.look = "Medium High Contrast"
    scene.render.filepath = os.path.abspath(out)
    bpy.ops.render.render(write_still=True)


def main():
    a = argparse.ArgumentParser()
    a.add_argument("camera")
    a.add_argument("out")
    a.add_argument("--yaw", type=float, default=28)
    a.add_argument("--pitch", type=float, default=16)
    a.add_argument("--zoom", type=float, default=1)
    a.add_argument("--aim", default="0,3,34")
    a.add_argument("--hood", default="none")
    args = a.parse_args()
    build_camera.build(args.camera)
    hoods(args.hood)
    light()
    # The model turns, the studio and the viewer stay, as in the app.
    root = bpy.data.objects["camera"]
    root.rotation_euler[2] = math.radians(-args.yaw)
    bpy.ops.mesh.primitive_plane_add(size=2)
    bpy.context.object.is_shadow_catcher = True
    x, ahead, up = (float(v) / 1000 for v in args.aim.split(","))
    aim = root.rotation_euler.to_matrix() @ Vector((x, -ahead, up))
    p = math.radians(args.pitch)
    camera(aim + Vector((0, -math.cos(p), math.sin(p))) * 0.40 / args.zoom, (math.pi / 2 - p, 0, 0), 2 * math.atan(18 / 85))
    render(args.out, 1000, 760)


if __name__ == "__main__":
    main()

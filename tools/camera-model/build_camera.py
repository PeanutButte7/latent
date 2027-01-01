"""Builds the 3D model of a camera: python build_camera.py x100v [--out folder] [--save]

What the camera is comes from bodies/<name>.py, how its parts are made from kit/. Writes <name>.glb, and for
the X100V shadow.glb and glow.glb too, into app/src/main/assets/hero, or --out. See README.md for how to run it, for the node names that the app
relies on, and for how to add a camera.
"""

import argparse
import importlib
import os
import sys

import bpy
from mathutils import Matrix

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

from kit import gltf, materials  # noqa: E402
from kit.parts import body_shell, dial, lens_node  # noqa: E402
from kit.shapes import node, settle  # noqa: E402

ASSETS = os.path.abspath(os.path.join(HERE, "../../app/src/main/assets/hero"))
SHADOW_OF = "x100v"  # the cameras share the shadow made for this one, which the app stretches, if they do not have their own


def build(name="x100v"):
    """Into the open scene, in metres: X to the right for who looks at the lens, -Y towards them, Z up."""
    c = importlib.import_module(f"bodies.{name}").CAMERA
    bpy.ops.wm.read_factory_settings(use_empty=True)
    materials.make(c.dress)
    root = bpy.data.objects.new("camera", None)
    bpy.context.collection.objects.link(root)

    bottom, leather, top, surface = body_shell(c.shell)
    parts, barrel = c.build(c, root, top, surface)
    settle(node("body", [bottom, leather, top, *parts], parent=root))
    for d in c.dials:
        more, finish = c.dial_extras(d, root) if c.dial_extras else ([], None)
        made = node(d.node, dial(d) + more, (d.x, -d.d, d.z), root)
        if finish:
            finish(made)
    if c.release:
        at, release = c.release()
        node("shutter_button", release, at, root)
    lens_node(c, root, barrel, c.hoods)

    for o in bpy.data.objects:  # the middle of the body becomes the middle of the model
        if o.parent == root:
            o.location.y -= c.depth / 2
    for o in bpy.data.objects:
        o.location *= 0.001
        if o.data:
            o.data.transform(Matrix.Scale(0.001, 4))
    bpy.context.view_layer.update()
    return c


def main():
    a = argparse.ArgumentParser()
    a.add_argument("camera", choices=sorted(f[:-3] for f in os.listdir(os.path.join(HERE, "bodies")) if f.endswith(".py") and f[0] != "_"))
    a.add_argument("--out", default=ASSETS)
    a.add_argument("--save", action="store_true", help="the .blend file as well, into $HERO_WORK")
    args = a.parse_args()
    c = build(args.camera)
    if args.camera == SHADOW_OF:
        gltf.contact_shadow(os.path.join(args.out, "shadow.glb"), c)
        gltf.lamp_glow(os.path.join(args.out, "glow.glb"))
    if c.lift:  # not in build(): the pictures to compare with are measured from the bottom plate
        for o in bpy.data.objects:
            if o.parent and o.parent.name == "camera":
                o.location.z += c.lift / 1000
        bpy.context.view_layer.update()
    gltf.export(os.path.join(args.out, args.camera + ".glb"), c if c.own_shadow else None)
    if args.save:
        bpy.ops.wm.save_as_mainfile(filepath=os.path.join(materials.WORK, args.camera + ".blend"))


if __name__ == "__main__":
    main()

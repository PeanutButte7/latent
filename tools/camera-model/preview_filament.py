"""Renders camera.glb with Filament's own gltf_viewer, lit exactly as in the app, to look at without a phone.

FILAMENT=/path/to/filament python preview_filament.py OUT.png [--yaw 28] [--pitch 14] [--state connected]
[--stage away] [--open 1] [--hood round]
[--zoom 1] [--aim 0,0,0] [--lamp green] [--background 505256] [--screen photo.png] [--iso number.png]

--stage takes angles, size, light and lens from the app; what is given besides it wins. The numbers in
LIGHT, STAGES and IRIS_TURN are the ones in HeroLight.kt, HeroStage.kt and HeroRenderer.kt; keep them in step.
"""

import argparse
import json
import math
import os
import struct
import subprocess
import tempfile

from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
ASSETS = os.path.join(HERE, "../../app/src/main/assets/hero")

LIGHT = {  # environment and key light in lux, colour of the key light
    "connected": (13500, 38000, (1.0, 0.96, 0.90)),
    "setup": (10200, 26600, (0.958, 0.96, 0.96)),
    "nearby": (8000, 19000, (0.93, 0.96, 1.0)),
    "away": (5800, 11000, (0.76, 0.86, 1.0)),
}
STAGES = {  # yaw (to the other side than here), pitch, size, light, how far the lens is open
    "away": (-142, 24, 0.62, "away", 0),
    "nearby": (-58, 17, 0.78, "nearby", 0),
    "connecting": (-46, 12, 0.86, "nearby", 0),
    "connected": (-28, 7, 1.0, "connected", 1),
    # While pairing. The other steps stand as one of those above.
    "intro": (-36, 9, 0.76, "setup", 0),
    "prepare": (-164, 10, 0.94, "setup", 0),
    "found": (-18, 7, 0.95, "setup", 0),
}
IRIS_TURN = -30
SIDEBAR = 440  # what the viewer keeps for its settings, also when nobody sees them
KEY = (0.55, -0.75, -0.62)
LAMPS = {  # the lamp itself, and the glow around it
    "green": ((0.05, 2.0, 0.42), (0.05, 1.0, 0.30)),
    "amber": ((2.4, 0.8, 0.06), (1.0, 0.45, 0.04)),
    "red": ((2.4, 0.12, 0.06), (1.0, 0.08, 0.04)),
}
GLOW_SIZE, GLOW_AHEAD, GLOW_STRENGTH = 0.30, 0.07, 0.95


def read_glb(path):
    data = open(path, "rb").read()
    length = struct.unpack_from("<I", data, 12)[0]
    return json.loads(data[20:20 + length]), data[20 + length + 8:]


def write_glb(path, tree, binary):
    text = json.dumps(tree).encode()
    text += b" " * (-len(text) % 4)
    with open(path, "wb") as f:
        f.write(struct.pack("<4sIIII", b"glTF", 2, 12 + 8 + len(text) + 8 + len(binary), len(text), 0x4E4F534A))
        f.write(text + struct.pack("<II", len(binary), 0x004E4942) + binary)


def footprint(tree, names):
    """The scale and place of the shadow under the camera without a hood, as the app stretches it, and its height. No node is turned at rest."""
    low, high = [1e9] * 3, [-1e9] * 3

    def visit(k, at):
        node = tree["nodes"][k]
        if (node.get("name") or "").startswith(("hood_", "ground_shadow")):
            return
        at = [a + b for a, b in zip(at, node.get("translation", (0, 0, 0)))]
        for p in tree["meshes"][node["mesh"]]["primitives"] if "mesh" in node else ():
            box = tree["accessors"][p["attributes"]["POSITION"]]
            for i in range(3):
                low[i], high[i] = min(low[i], at[i] + box["min"][i]), max(high[i], at[i] + box["max"][i])
        for child in node.get("children", ()):
            visit(child, at)
    visit(names.index("camera"), (0, 0, 0))
    return [high[0] - low[0], 1, high[2] - low[2]], [(low[0] + high[0]) / 2, low[1], (low[2] + high[2]) / 2], high[1] - low[1]


def add_file(tree, binary, name, parent, node, color=None):
    """Puts shadow.glb or glow.glb below the node [parent], or beside the model, placed as [node] says."""
    other, more = read_glb(os.path.join(ASSETS, name))
    binary += b"\0" * (-len(binary) % 4)
    views, accessors = len(tree["bufferViews"]), len(tree["accessors"])
    images, textures, samplers = (len(tree.setdefault(k, [])) for k in ("images", "textures", "samplers"))
    materials, meshes = len(tree["materials"]), len(tree["meshes"])
    for v in other["bufferViews"]:
        tree["bufferViews"].append({**v, "byteOffset": v["byteOffset"] + len(binary)})
    for v in other["accessors"]:
        tree["accessors"].append({**v, "bufferView": v["bufferView"] + views})
    tree["images"].append({**other["images"][0], "bufferView": other["images"][0]["bufferView"] + views})
    tree["samplers"] += other["samplers"]
    tree["textures"].append({"source": images, "sampler": samplers})
    material = other["materials"][0]
    material["pbrMetallicRoughness"]["baseColorTexture"]["index"] = textures
    if color:
        material["pbrMetallicRoughness"]["baseColorFactor"] = color
    tree["materials"].append(material)
    primitive = other["meshes"][0]["primitives"][0]
    primitive["attributes"] = {k: v + accessors for k, v in primitive["attributes"].items()}
    primitive["indices"] += accessors
    primitive["material"] = materials
    tree["meshes"].append(other["meshes"][0])
    tree["extensionsUsed"] = sorted({*tree.get("extensionsUsed", []), "KHR_materials_unlit"})
    tree["nodes"].append({"mesh": meshes, **node})
    siblings = tree["scenes"][0]["nodes"] if parent is None else tree["nodes"][parent]["children"]
    siblings.append(len(tree["nodes"]) - 1)
    tree["buffers"][0]["byteLength"] = len(binary) + len(more)
    return binary + more


def light_lamps(tree, binary, names, color, level, turn, pitch, scale, root):
    """Lights both lamps, and puts the glow in front of each that looks at the viewer, as the app does."""
    material = next(m for m in tree["materials"] if m["name"] == "lamp")
    core = [c * level for c in color[0]]
    material["emissiveFactor"] = [min(c, 1) for c in core]
    if max(core) > 1:  # glTF has no more than 1 here
        material["emissiveFactor"] = [c / max(core) for c in core]
        material["extensions"] = {"KHR_materials_emissive_strength": {"emissiveStrength": max(core)}}
        tree["extensionsUsed"] = sorted({*tree.get("extensionsUsed", []), "KHR_materials_emissive_strength"})
    eye = (0, math.sin(pitch), math.cos(pitch))
    for name, side in (("lamp_front", 1), ("lamp", -1)):
        x, y, z = (v * scale for v in tree["nodes"][names.index(name)]["translation"])
        x, z = x * math.cos(turn) + z * math.sin(turn), -x * math.sin(turn) + z * math.cos(turn)
        x, z = x + root[0], z + root[2]
        facing = side * math.cos(turn) * eye[2]
        if facing <= 0:
            continue
        place = [p + GLOW_AHEAD * e for p, e in zip((x, y, z), eye)]
        strength = level * GLOW_STRENGTH * min(facing * 3, 1)
        binary = add_file(tree, binary, "glow.glb", None, {
            "name": "glow", "scale": [GLOW_SIZE] * 3, "translation": place,
            "rotation": [-math.sin(pitch / 2), 0, 0, math.cos(pitch / 2)],
        }, [*color[1], strength])
    return binary


def add_picture(tree, binary, name, path, glow):
    """Puts a PNG where the app puts its own pictures."""
    data = open(path, "rb").read()
    binary += b"\0" * (-len(binary) % 4)
    tree["bufferViews"].append({"buffer": 0, "byteOffset": len(binary), "byteLength": len(data)})
    tree["images"].append({"bufferView": len(tree["bufferViews"]) - 1, "mimeType": "image/png"})
    tree["textures"].append({"source": len(tree["images"]) - 1})
    material = next(m for m in tree["materials"] if m["name"] == name)
    material["emissiveTexture"] = {"index": len(tree["textures"]) - 1}
    material["emissiveFactor"] = [glow] * 3
    material.pop("extensions", None)
    tree["buffers"][0]["byteLength"] = len(binary) + len(data)
    return binary + data


def main():
    a = argparse.ArgumentParser()
    a.add_argument("out")
    a.add_argument("--stage", default="connected", choices=STAGES)
    a.add_argument("--yaw", type=float)
    a.add_argument("--pitch", type=float)
    a.add_argument("--zoom", type=float)
    a.add_argument("--open", type=float)
    a.add_argument("--hood", default="none", help="as the node is called: round for hood_round")
    a.add_argument("--aim", help="in metres; the middle of the camera without a hood, around which it turns, if not given")
    a.add_argument("--state", choices=LIGHT)
    a.add_argument("--background", default="505256")  # the viewer's tone curve makes it the page's 0f1012
    a.add_argument("--size", default="1000x760")
    a.add_argument("--model", default=os.path.join(ASSETS, "x100v.glb"))
    a.add_argument("--screen")
    a.add_argument("--iso")
    a.add_argument("--lamp", choices=[*LAMPS, "off"])
    a.add_argument("--level", type=float, default=1.0)
    args = a.parse_args()
    yaw, pitch, size, light, opening = STAGES[args.stage]
    for name, value in (("yaw", -yaw), ("pitch", pitch), ("zoom", size), ("state", light), ("open", opening)):
        if getattr(args, name) is None:
            setattr(args, name, value)

    tree, binary = read_glb(args.model)
    names = [n.get("name") for n in tree["nodes"]]
    *shadow, tall = footprint(tree, names)
    # As the app does: all as wide as an X100V, and one that is deeper for that further away, to have room to turn.
    (wide, _, deep), (_, ground, ahead) = shadow
    scale = 10.0 * 0.1367 / wide
    args.zoom *= math.hypot(1, 0.427) / max(math.hypot(1, 0.427), math.hypot(1, deep / wide))
    root = tree["nodes"][names.index("camera")]
    yaw, pitch = math.radians(args.yaw), math.radians(args.pitch)
    root["rotation"] = [0, math.sin(-yaw / 2), 0, math.cos(yaw / 2)]
    root["scale"] = [scale] * 3
    if args.aim is None:
        args.aim = f"0,{ground + tall / 2},0"
        root["translation"] = [ahead * scale * math.sin(yaw), 0, -ahead * scale * math.cos(yaw)]
    half = math.radians(IRIS_TURN * args.open) / 2
    for node in tree["nodes"]:
        if node.get("name", "").startswith("iris_"):
            node["rotation"] = [0, 0, math.sin(half), math.cos(half)]
        if node.get("name", "").startswith("hood_") and node["name"] != "hood_" + args.hood:
            del node["mesh"]
    size, place = shadow
    if "ground_shadow" not in names:  # a camera may bring its own
        binary = add_file(tree, binary, "shadow.glb", names.index("camera"), {"name": "ground_shadow", "scale": size, "translation": place})
    lamp = args.lamp or ("green" if args.stage in ("connecting", "connected", "found") else "off")
    if lamp != "off":
        binary = light_lamps(tree, binary, names, LAMPS[lamp], args.level, -yaw, pitch, scale, root.get("translation", (0, 0, 0)))
    for name, path, glow in (("screen", args.screen, 1.0), ("iso", args.iso, 0.7)):
        if path:
            binary = add_picture(tree, binary, name, path, glow)
    work = tempfile.mkdtemp()
    model = os.path.join(work, "model.glb")
    write_glb(model, tree, binary)

    width, height = (int(v) for v in args.size.split("x"))
    aim = [float(v) * scale for v in args.aim.split(",")]
    distance = 5.4 / args.zoom
    eye = [aim[0], aim[1] + distance * math.sin(pitch), aim[2] + distance * math.cos(pitch)]
    ibl, key, color = LIGHT[args.state]
    background = [(int(args.background[i:i + 2], 16) / 255) ** 2.2 for i in (0, 2, 4)]
    settings = {
        "view": {
            "antiAliasing": "FXAA", "msaa": {"enabled": True, "sampleCount": 4},
            "ssao": {"enabled": True, "radius": 0.12, "power": 1.2, "intensity": 1.0, "quality": "MEDIUM", "upsampling": "HIGH"},
            "bloom": {"enabled": False}, "shadowType": "PCF", "colorGrading": {"toneMapping": "ACES_LEGACY"},
        },
        "lighting": {
            "iblIntensity": ibl,
            "sunlight": {"type": "DIRECTIONAL", "direction": KEY, "color": color, "intensity": key, "castShadows": True},
        },
        "viewer": {"skyboxEnabled": False, "autoScaleEnabled": False, "backgroundColor": background},
        "camera": {"enabled": True, "center": eye, "lookAt": aim, "focalLength": 70, "near": 0.5, "far": 20},
    }
    path = os.path.join(work, "settings.json")
    json.dump(settings, open(path, "w"))
    ibl_dir = os.path.join(work, "studio")
    os.makedirs(ibl_dir)
    os.symlink(os.path.abspath(os.path.join(ASSETS, "studio_ibl.ktx")), os.path.join(ibl_dir, "studio_ibl.ktx"))
    skybox = os.environ.get("HERO_SKYBOX")  # the viewer insists on one, though it is not shown
    os.symlink(os.path.abspath(skybox), os.path.join(ibl_dir, "studio_skybox.ktx"))
    subprocess.run([
        os.path.join(os.environ["FILAMENT"], "bin/gltf_viewer"), "-a", "vulkan", "-e", "-u", "-i", ibl_dir, "-t", path,
        "--window-size", f"{width + SIDEBAR}x{height}", "--frames", "6", "--screenshot", os.path.join(work, "shot.png"), model,
    ], check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    Image.open(os.path.join(work, "shot.png")).convert("RGB").save(args.out)  # it is a TIFF, whatever its name


main()

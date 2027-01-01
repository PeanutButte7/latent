"""Writes the files the app reads: the model, and the pictures of its shadow and of the light around its lamp."""

import io
import json
import os
import struct

import bpy
import numpy as np

SPREAD = 1.9  # how large the picture of the ground shadow is, in footprints
SHADOW_REACH = 0.1297  # of the footprint's width: past it the shadow has faded to nothing. HeroFraming.kt keeps this much room


def slim(path):
    """Leaves out what the exporter adds without need: empty clear coats, which would cost a heavier shader
    each, and texture coordinates of surfaces without a texture."""
    data = open(path, "rb").read()
    length = struct.unpack_from("<I", data, 12)[0]
    tree, old = json.loads(data[20:20 + length]), data[20 + length + 8:]
    for m in tree["materials"]:
        coat = m.get("extensions", {}).get("KHR_materials_clearcoat")
        if coat and not coat.get("clearcoatFactor"):
            del m["extensions"]
        m.get("normalTexture", {}).pop("texCoord", None)
    keep = {}
    for g in tree["meshes"]:
        for p in g["primitives"]:
            m = tree["materials"][p["material"]]
            if "normalTexture" not in m and "emissiveTexture" not in m:
                p["attributes"].pop("TEXCOORD_0", None)
            for holder, key in [(p["attributes"], k) for k in p["attributes"]] + [(p, "indices")]:
                holder[key] = keep.setdefault(holder[key], len(keep))
    chunks, views = b"", []

    def copy(index):
        nonlocal chunks
        view = dict(tree["bufferViews"][index])
        start = view.get("byteOffset", 0)
        view["byteOffset"] = len(chunks)
        chunks += old[start:start + view["byteLength"]]
        chunks += b"\0" * (-len(chunks) % 4)
        views.append(view)
        return len(views) - 1

    accessors = [dict(tree["accessors"][i]) for i in keep]
    for a in accessors:
        a["bufferView"] = copy(a["bufferView"])
    for i in tree["images"]:
        i["bufferView"] = copy(i["bufferView"])
    tree.update(accessors=accessors, bufferViews=views, buffers=[{"byteLength": len(chunks)}])
    write_glb(path, tree, chunks)


def write_glb(path, tree, chunks):
    text = json.dumps(tree, separators=(",", ":")).encode()
    text += b" " * (-len(text) % 4)
    with open(path, "wb") as f:
        f.write(struct.pack("<4sIIII", b"glTF", 2, 28 + len(text) + len(chunks), len(text), 0x4E4F534A) + text)
        f.write(struct.pack("<II", len(chunks), 0x004E4942) + chunks)


def export(path, c=None):
    """[c]: the camera, if it brings its own shadow."""
    os.makedirs(os.path.dirname(path), exist_ok=True)
    bpy.ops.export_scene.gltf(
        filepath=path, export_format="GLB", export_apply=False, export_tangents=False, export_yup=True,
        export_animations=False, export_cameras=False, export_lights=False, export_image_format="AUTO",
        export_materials="EXPORT", export_extras=False,
    )
    slim(path)
    if c:
        own_shadow(path, c)
    triangles = sum(len(p.vertices) - 2 for o in bpy.data.objects if o.type == "MESH" for p in o.data.polygons)
    print(f"{os.path.basename(path)}: {triangles} triangles, {os.path.getsize(path) / 1024:.0f} KB")


def contact_shadow(path, c, size=128):
    """A flat picture of the shadow where the camera stands: darkest and sharpest at the bottom plate,
    soft under the lens. The app stretches it to the footprint of whatever model it finds.

    SHADOW_REACH past the footprint it has faded to nothing, all the way round and well inside the picture:
    neither the picture's edge nor, with the room the app keeps, that of the view cuts it off.
    """
    half = SPREAD / 2  # one unit wide and deep before the app stretches it
    points = [(-half, 0, half), (half, 0, half), (half, 0, -half), (-half, 0, -half)]
    write_picture(path, "ground_shadow", points, (0, 1, 0), shadow_picture(c, size))


def own_shadow(path, c, size=128):
    """Puts a shadow made for this camera into its file, as the node "ground_shadow" in the units of the model. For one with a
    long lens: the shared picture stretched to its footprint would have the body reach far below the lens."""
    data = open(path, "rb").read()
    length = struct.unpack_from("<I", data, 12)[0]
    tree, chunks = json.loads(data[20:20 + length]), data[20 + length + 8:]
    long, ahead, behind = c.footprint
    ground = min((o.matrix_world @ v.co).z for o in bpy.data.objects if o.type == "MESH" for v in o.data.vertices)
    middle, x, z = ((ahead + behind) / 2 + c.depth / 2) / 1000, long * SPREAD / 2000, (ahead - behind) * SPREAD / 2000
    points = [(-x, ground, middle + z), (x, ground, middle + z), (x, ground, middle - z), (-x, ground, middle - z)]
    alone = path + ".shadow"
    write_picture(alone, "ground_shadow", points, (0, 1, 0), shadow_picture(c, size, strip=9))
    data = open(alone, "rb").read()
    os.remove(alone)
    length = struct.unpack_from("<I", data, 12)[0]
    other, more = json.loads(data[20:20 + length]), data[20 + length + 8:]
    counts = {k: len(tree.setdefault(k, [])) for k in ("bufferViews", "accessors", "images", "samplers", "textures", "materials", "meshes", "nodes")}
    for v in other["bufferViews"]:
        v["byteOffset"] += len(chunks)
    for a in (*other["accessors"], *other["images"]):
        a["bufferView"] += counts["bufferViews"]
    for t in other["textures"]:
        t.update(source=t["source"] + counts["images"], sampler=t["sampler"] + counts["samplers"])
    for m in other["materials"]:
        m["pbrMetallicRoughness"]["baseColorTexture"]["index"] += counts["textures"]
    for p in other["meshes"][0]["primitives"]:
        p.update(attributes={k: v + counts["accessors"] for k, v in p["attributes"].items()}, indices=p["indices"] + counts["accessors"],
                 material=p["material"] + counts["materials"])
    other["nodes"][0]["mesh"] += counts["meshes"]
    for k in counts:
        tree[k] += other[k]
    next(n for n in tree["nodes"] if n.get("name") == "camera")["children"].append(counts["nodes"])
    tree["extensionsUsed"] = sorted({*tree.get("extensionsUsed", []), *other["extensionsUsed"]})
    tree["buffers"][0]["byteLength"] = len(chunks) + len(more)
    write_glb(path, tree, chunks + more)


def shadow_picture(c, size, strip=0):
    """The picture covers the footprint and as much again around it as SPREAD says. [strip]: half the width of the line along which
    a lens that all but touches the ground darkens it, and then the grip counts as well."""
    from PIL import Image, ImageDraw, ImageFilter
    scale = 6
    long, ahead, behind = c.footprint
    deep, reach = ahead - behind, SHADOW_REACH * long
    wide = max(x for x, _ in c.shell.front_right + c.shell.back_right)
    width, depth = long * SPREAD, deep * SPREAD
    total = Image.new("L", (int(width * scale), int(depth * scale)), 0)

    def at(x, d):  # millimetres, in a footprint that reaches from the front of the lens to the eyepiece
        return (x + width / 2) * scale, (d - behind + (depth - deep) / 2) * scale

    layers = []
    for blur, strength, grow in ((2.0, 0.60, -1), (6.0, 0.50, 0), (12.0, 0.40, 3)):
        layer = total.copy()
        draw = ImageDraw.Draw(layer)
        draw.rounded_rectangle((*at(-wide - grow, c.shell.back_depth - grow), *at(wide + grow, grow)), 11 * scale, fill=255)
        if strip:
            draw.rounded_rectangle((*at(c.lens.x - strip, 0), *at(c.lens.x + strip, ahead - 3)), 4 * scale, fill=150)
            draw.polygon([at(x, d + grow) for x, d in (c.shell.grip[0] if c.shell.grip else c.shell.front_left)], fill=255)
        if blur > 4:
            draw.rounded_rectangle((*at(c.lens.x - 24, 0), *at(c.lens.x + 24, ahead)), 8 * scale, fill=170)
        layers.append(np.asarray(layer.filter(ImageFilter.GaussianBlur(blur * scale)), dtype=np.float32) / 255 * strength)
    light = np.prod([1 - layer for layer in layers], axis=0)

    # How far each point is past the footprint, a rectangle with round corners.
    corner = 13.0
    y, x = np.mgrid[0:total.height, 0:total.width].astype(np.float32) / scale
    over_x = np.abs(x - width / 2) - (long / 2 - corner)
    over_y = np.abs(y - depth / 2) - (deep / 2 - corner)
    past = np.hypot(np.maximum(over_x, 0), np.maximum(over_y, 0)) + np.minimum(np.maximum(over_x, over_y), 0) - corner
    fade = np.clip(1 - past / reach, 0, 1)
    fade = fade * fade * (3 - 2 * fade)
    alpha = Image.fromarray(np.uint8(np.clip((1 - light) * fade, 0, 1) * 255)).resize((size * 2, size), Image.LANCZOS)
    return Image.merge("LA", (Image.new("L", alpha.size, 0), alpha)).convert("RGBA")


def lamp_glow(path, size=64):
    """The light around a lit lamp: a round picture, one unit across, that looks along +Z. The app puts it in
    front of the lamp, turned to the viewer, in the lamp's colour."""
    from PIL import Image
    y, x = (np.mgrid[0:size, 0:size].astype(np.float32) + 0.5) / size * 2 - 1
    r = np.hypot(x, y)
    # Falls off as light does, and is nothing at all at the edge.
    glow = (1 / (1 + (r / 0.22) ** 2) - 1 / (1 + (1 / 0.22) ** 2)).clip(0) * (1 - r).clip(0) ** 0.5
    alpha = Image.fromarray(np.uint8(glow / glow.max() * 255))
    picture = Image.merge("LA", (Image.new("L", alpha.size, 255), alpha)).convert("RGBA")
    write_picture(path, "lamp_glow", [(-0.5, -0.5, 0), (0.5, -0.5, 0), (0.5, 0.5, 0), (-0.5, 0.5, 0)], (0, 0, 1), picture)


def write_picture(path, name, points, normal, picture):
    """A glTF file with a see-through [picture] on a rectangle, which no light falls on."""
    png = io.BytesIO()
    picture.save(png, "PNG", optimize=True)
    points = np.array(points, np.float32)
    normals = np.array([normal] * 4, np.float32)
    uvs = np.array([(0, 1), (1, 1), (1, 0), (0, 0)], np.float32)
    order = np.array([0, 1, 2, 0, 2, 3], np.uint16)
    chunks, views = b"", []
    for data in (points.tobytes(), normals.tobytes(), uvs.tobytes(), order.tobytes(), png.getvalue()):
        views.append({"buffer": 0, "byteOffset": len(chunks), "byteLength": len(data)})
        chunks += data + b"\0" * (-len(data) % 4)
    low, high = points.min(0).tolist(), points.max(0).tolist()
    tree = {
        "asset": {"version": "2.0"}, "scene": 0, "scenes": [{"nodes": [0]}],
        "nodes": [{"name": name, "mesh": 0}],
        "meshes": [{"primitives": [{"attributes": {"POSITION": 0, "NORMAL": 1, "TEXCOORD_0": 2}, "indices": 3, "material": 0}]}],
        "accessors": [
            {"bufferView": 0, "componentType": 5126, "count": 4, "type": "VEC3", "min": low, "max": high},
            {"bufferView": 1, "componentType": 5126, "count": 4, "type": "VEC3"},
            {"bufferView": 2, "componentType": 5126, "count": 4, "type": "VEC2"},
            {"bufferView": 3, "componentType": 5123, "count": 6, "type": "SCALAR"},
        ],
        "materials": [{"name": name, "alphaMode": "BLEND", "extensions": {"KHR_materials_unlit": {}},
                       "pbrMetallicRoughness": {"baseColorTexture": {"index": 0}}}],
        "textures": [{"source": 0, "sampler": 0}], "images": [{"bufferView": 4, "mimeType": "image/png"}],
        "samplers": [{"magFilter": 9729, "minFilter": 9729, "wrapS": 33071, "wrapT": 33071}],
        "extensionsUsed": ["KHR_materials_unlit"], "bufferViews": views, "buffers": [{"byteLength": len(chunks)}],
    }
    write_glb(path, tree, chunks)
    print(f"{os.path.basename(path)}: {os.path.getsize(path) / 1024:.0f} KB")

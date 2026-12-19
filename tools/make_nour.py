"""Builds "Nour", the child-friendly SignView character, in Blender.

Nour reuses the skeleton of the main character file (same bone names and rest
pose), so tools/retarget.py puts every sign clip on it unchanged. Only the body
is new: a soft cartoon look with big eyes, a teal hoodie and five-finger hands.

Run with Blender's Python (the `bpy` module, Blender 4.2 or later):

  blender -b -P tools/make_nour.py -- art/Sign_Interpreter_Prototype.glb art/Nour.glb
  python3 tools/retarget.py art/Nour.glb app/src/main/assets/models/nour.glb
"""
import math
import sys

import bpy  # noqa: I001  (bpy first: it provides bmesh)
import bmesh
import numpy as np
from mathutils import Matrix, Vector

SRC, OUT = sys.argv[sys.argv.index("--") + 1:][:2]

# ------------------------------------------------------------------ scene and skeleton

bpy.ops.wm.read_factory_settings(use_empty=True)
bpy.ops.import_scene.gltf(filepath=SRC)
ARM = next(o for o in bpy.data.objects if o.type == "ARMATURE")
for o in [o for o in bpy.data.objects if o.type != "ARMATURE"]:
    bpy.data.objects.remove(o, do_unlink=True)
for m in list(bpy.data.meshes):
    bpy.data.meshes.remove(m)
for m in list(bpy.data.materials):
    bpy.data.materials.remove(m)

BONES = {b.name: (ARM.matrix_world @ b.head_local, ARM.matrix_world @ b.tail_local) for b in ARM.data.bones}


def head(b):
    return BONES[b][0].copy()


def tail(b):
    return BONES[b][1].copy()


def lerp(a, b, t):
    return a + (b - a) * t

# ------------------------------------------------------------------ materials


def lin(hexcol):
    c = [int(hexcol[i:i + 2], 16) / 255 for i in (1, 3, 5)]
    return [x / 12.92 if x <= 0.04045 else ((x + 0.055) / 1.055) ** 2.4 for x in c]


MATS = {}


def mat(name, hexcol, rough=0.65):
    if name not in MATS:
        m = bpy.data.materials.new(name)
        m.use_nodes = True
        bsdf = m.node_tree.nodes["Principled BSDF"]
        bsdf.inputs["Base Color"].default_value = (*lin(hexcol), 1)
        bsdf.inputs["Roughness"].default_value = rough
        MATS[name] = m
    return MATS[name]


SKIN = ("Nour skin", "#c98e62", 0.6)
SKIN_DEEP = ("Nour skin shade", "#b97b52", 0.6)
HAIR = ("Nour hair", "#2a1d17", 0.5)
TEAL = ("Nour hoodie teal", "#2bb3a3", 0.8)
TEAL_DARK = ("Nour hoodie shade", "#1f8d80", 0.8)
STRING = ("Nour drawstring", "#f4efe6", 0.7)
EYE_WHITE = ("Nour eye white", "#ffffff", 0.25)
IRIS = ("Nour iris", "#5a3418", 0.2)
PUPIL = ("Nour pupil", "#1a0f0a", 0.15)
SHINE = ("Nour eye shine", "#ffffff", 0.1)
MOUTH = ("Nour mouth", "#6b2a22", 0.5)
TEETH = ("Nour teeth", "#fbf8f2", 0.4)
BLUSH = ("Nour cheeks", "#e3876e", 0.7)
PANTS = ("Nour trousers", "#34405a", 0.85)
SHOES = ("Nour shoes", "#f4efe6", 0.6)

# ------------------------------------------------------------------ mesh helpers

PARTS = []  # (object, weighting rule)


def obj_from_bmesh(name, bm, material, smooth=True):
    me = bpy.data.meshes.new(name)
    bm.to_mesh(me)
    bm.free()
    for p in me.polygons:
        p.use_smooth = smooth
    o = bpy.data.objects.new(name, me)
    bpy.context.scene.collection.objects.link(o)
    o.data.materials.append(mat(*material))
    return o


def ellipsoid(name, center, radii, material, rot=None, seg=32, rings=20, shape=None):
    """Sphere scaled to radii, optionally rotated (3x3 Matrix) and reshaped per vertex."""
    bm = bmesh.new()
    bmesh.ops.create_uvsphere(bm, u_segments=seg, v_segments=rings, radius=1.0)
    R = rot or Matrix.Identity(3)
    for v in bm.verts:
        p = Vector((v.co.x * radii[0], v.co.y * radii[1], v.co.z * radii[2]))
        if shape:
            p = shape(p)
        v.co = R @ p + Vector(center)
    return obj_from_bmesh(name, bm, material)


def evaluated_copy(o):
    """Applies all modifiers by replacing the mesh with its evaluated version."""
    dg = bpy.context.evaluated_depsgraph_get()
    me = bpy.data.meshes.new_from_object(o.evaluated_get(dg))
    old = o.data
    o.modifiers.clear()
    o.data = me
    bpy.data.meshes.remove(old)
    for p in o.data.polygons:
        p.use_smooth = True
    return o


def skin_tubes(name, points, edges, radii, material, subdiv=2, root=0):
    """Organic tube shapes (Blender's Skin modifier) along a graph of points."""
    me = bpy.data.meshes.new(name)
    me.from_pydata([tuple(p) for p in points], edges, [])
    o = bpy.data.objects.new(name, me)
    bpy.context.scene.collection.objects.link(o)
    o.modifiers.new("skin", "SKIN")
    sv = me.skin_vertices[0].data
    for i, r in enumerate(radii):
        sv[i].radius = r if isinstance(r, tuple) else (r, r)
        sv[i].use_root = i == root
    s = o.modifiers.new("smooth", "SUBSURF")
    s.levels = subdiv
    s.render_levels = subdiv
    evaluated_copy(o)
    o.data.materials.append(mat(*material))
    return o


def tube_along(name, pts, radius, material, sides=12):
    """A thin round tube through points, with rounded caps (brows, mouth line, strings)."""
    bm = bmesh.new()
    rings = []
    pts = [Vector(p) for p in pts]
    for i, p in enumerate(pts):
        d = (pts[min(i + 1, len(pts) - 1)] - pts[max(i - 1, 0)]).normalized()
        a = Vector((0, 0, 1)) if abs(d.z) < 0.9 else Vector((1, 0, 0))
        u = d.cross(a).normalized()
        w = d.cross(u).normalized()
        r = radius(i / (len(pts) - 1)) if callable(radius) else radius
        rings.append([bm.verts.new(p + (u * math.cos(t) + w * math.sin(t)) * r)
                      for t in np.linspace(0, 2 * math.pi, sides, endpoint=False)])
    for a, b in zip(rings, rings[1:]):
        for k in range(sides):
            bm.faces.new((a[k], a[(k + 1) % sides], b[(k + 1) % sides], b[k]))
    for ring, p in ((rings[0], pts[0]), (rings[-1], pts[-1])):
        c = bm.verts.new(p)
        for k in range(sides):
            bm.faces.new((ring[k], ring[(k + 1) % sides], c) if ring is rings[-1] else (ring[(k + 1) % sides], ring[k], c))
    return obj_from_bmesh(name, bm, material)

# ------------------------------------------------------------------ head shape

HEAD_C = Vector((0.0, 0.01, 1.985))
HEAD_R = Vector((0.300, 0.272, 0.355))


def jaw(p):
    # Softer, narrower lower face: a rounded cartoon chin.
    if p.z < 0:
        t = (-p.z / HEAD_R.z) ** 2
        p.x *= 1 - 0.22 * t
        p.y *= 1 - 0.10 * t
    if p.y < 0:  # slightly flatter face front
        p.y *= 0.96
    return p


def face_y(x, z):
    """Front surface of the head (most negative y) at x, z."""
    px, pz = x, z - HEAD_C.z
    sx = 1.0
    if pz < 0:
        t = (-pz / HEAD_R.z) ** 2
        sx = 1 - 0.22 * t
    nx, nz = px / (HEAD_R.x * sx), pz / HEAD_R.z
    k = max(0.0, 1 - nx * nx - nz * nz)
    sy = 0.96 * (1 - 0.10 * ((-pz / HEAD_R.z) ** 2 if pz < 0 else 0))
    return HEAD_C.y - HEAD_R.y * sy * math.sqrt(k)

# ------------------------------------------------------------------ build Nour


def build():
    # Head, ears, nose, neck
    PARTS.append((ellipsoid("Nour head", HEAD_C, HEAD_R, SKIN, shape=jaw, seg=48, rings=32), ("head",)))
    for s in (1, -1):
        PARTS.append((ellipsoid(f"Nour ear {s}", (s * 0.292, 0.03, 1.955), (0.032, 0.055, 0.078), SKIN), ("head",)))
    PARTS.append((ellipsoid("Nour nose", (0, face_y(0, 1.925) - 0.012, 1.925), (0.036, 0.03, 0.032), SKIN_DEEP), ("head",)))
    neck = skin_tubes("Nour neck", [(0, 0.01, 1.42), (0, 0.01, 1.60), (0, 0.02, 1.75)], [(0, 1), (1, 2)],
                      [0.098, 0.094, 0.10], SKIN)
    PARTS.append((neck, ("spine", "neck", "head")))

    # Eyes: big and round, with a shine, so gaze and feelings read from far away
    for s in (1, -1):
        ex, ez = s * 0.112, 2.0
        fy = face_y(ex, ez)
        PARTS.append((ellipsoid(f"Nour eye {s}", (ex, fy + 0.02, ez), (0.074, 0.045, 0.086), EYE_WHITE), ("head",)))
        PARTS.append((ellipsoid(f"Nour iris {s}", (ex - s * 0.006, fy - 0.018, ez - 0.004), (0.046, 0.014, 0.052), IRIS), ("head",)))
        PARTS.append((ellipsoid(f"Nour pupil {s}", (ex - s * 0.006, fy - 0.029, ez - 0.004), (0.026, 0.008, 0.03), PUPIL), ("head",)))
        PARTS.append((ellipsoid(f"Nour shine {s}", (ex - s * 0.006 + 0.016, fy - 0.035, ez + 0.02), (0.011, 0.005, 0.011), SHINE), ("head",)))
        # Brows: thick and dark, on the brow bones the app raises for questions
        pts = []
        for t in np.linspace(-1, 1, 9):
            x = ex + s * t * 0.062
            z = 2.118 + 0.016 * (1 - t * t) - 0.004 * t * s * s
            pts.append((x, face_y(x, z) - 0.006, z))
        PARTS.append((tube_along(f"Nour brow {s}", pts, lambda u: 0.011 + 0.006 * math.sin(math.pi * u), HAIR),
                      ("brow.L" if s > 0 else "brow.R",)))
        # Cheeks
        cx, cz = s * 0.175, 1.86
        PARTS.append((ellipsoid(f"Nour cheek {s}", (cx, face_y(cx, cz) + 0.008, cz), (0.042, 0.012, 0.024), BLUSH,
                                rot=Matrix.Rotation(-s * 0.55, 3, "Z")), ("head",)))

    # Smile: an open, friendly mouth with teeth
    def crescent(name, w, top, depth, z0, inset, material):
        bm = bmesh.new()
        n = 18
        upper = [(w * (2 * i / n - 1), z0 - top * (1 - (2 * i / n - 1) ** 2)) for i in range(n + 1)]
        lower = [(w * (2 * i / n - 1), z0 - depth * (1 - (2 * i / n - 1) ** 2)) for i in range(n + 1)]
        front, back = [], []
        for (x, z) in upper + lower[::-1][1:-1]:
            fy = face_y(x, z)
            front.append(bm.verts.new((x, fy - inset, z)))
            back.append(bm.verts.new((x, fy + 0.02, z)))
        bm.faces.new(front[::-1])
        bm.faces.new(back)
        m = len(front)
        for k in range(m):
            bm.faces.new((front[k], front[(k + 1) % m], back[(k + 1) % m], back[k]))
        return obj_from_bmesh(name, bm, material, smooth=False)

    PARTS.append((crescent("Nour mouth", 0.075, 0.006, 0.05, 1.815, 0.003, MOUTH), ("head",)))
    PARTS.append((crescent("Nour teeth", 0.062, 0.004, 0.018, 1.812, 0.005, TEETH), ("head",)))

    # Hair: a rounded cap with a side sweep, and a bun on top
    def hair_shape(p):
        return jaw(p) * 1.0

    cap = ellipsoid("Nour hair", HEAD_C + Vector((0, 0.012, 0.012)), HEAD_R + Vector((0.022, 0.026, 0.024)),
                    HAIR, shape=hair_shape, seg=48, rings=32)
    bm = bmesh.new()
    bm.from_mesh(cap.data)
    gone = []
    for v in bm.verts:
        x, y, z = v.co
        front = max(0.0, min(1.0, (-y + 0.02) / 0.12))  # 1 at the face, 0 behind the ears
        line = 2.145 - 0.07 * (x / 0.3)  # side sweep: lower on Nour's left
        line = line * front + 1.80 * (1 - front)
        if abs(x) > 0.24 and y < 0.02:
            line = max(line, 1.98)  # keep the ears free
        if z < line:
            gone.append(v)
    bmesh.ops.delete(bm, geom=gone, context="VERTS")
    bm.to_mesh(cap.data)
    bm.free()
    sol = cap.modifiers.new("thick", "SOLIDIFY")
    sol.thickness = 0.02
    sol.offset = -1
    sub = cap.modifiers.new("smooth", "SUBSURF")
    sub.levels = 1
    evaluated_copy(cap)
    PARTS.append((cap, ("head",)))
    PARTS.append((ellipsoid("Nour bun", (0.13, 0.10, 2.345), (0.088, 0.085, 0.082), HAIR), ("head",)))

    # Hoodie body
    torso = skin_tubes("Nour hoodie", [
        (0, 0.02, 0.58), (0, 0.02, 0.80), (0, 0.015, 1.05), (0, 0.01, 1.24), (0, 0.005, 1.37), (0, 0.0, 1.50)],
        [(0, 1), (1, 2), (2, 3), (3, 4), (4, 5)],
        [(0.30, 0.205), (0.295, 0.2), (0.31, 0.205), (0.35, 0.205), (0.36, 0.19), (0.16, 0.13)], TEAL)
    PARTS.append((torso, ("root", "spine")))
    # Shoulder caps on the arm pivots hide the joint when the arms rise
    # Hood lying on the back, and drawstrings
    hood = ellipsoid("Nour hood", (0, 0.10, 1.505), (0.25, 0.15, 0.115), TEAL_DARK,
                     rot=Matrix.Rotation(-0.30, 3, "X"))
    PARTS.append((hood, ("spine",)))
    for s in (1, -1):
        x = s * 0.055
        pts = [(x, -0.175, 1.44), (x * 1.05, -0.205, 1.36), (x * 1.1, -0.215, 1.27)]
        PARTS.append((tube_along(f"Nour string {s}", pts, 0.007, STRING), ("spine",)))
        PARTS.append((ellipsoid(f"Nour aglet {s}", (x * 1.1, -0.216, 1.255), (0.011, 0.011, 0.02), STRING), ("spine",)))

    # Sleeves as ball joints: each part is rigid on its bone, and the round ends
    # meet at the joint pivots, so elbows and wrists stay smooth at any angle.
    for s in ("R", "L"):
        sh, el, wr = head("upper_arm." + s), head("forearm." + s), head("hand." + s)
        cuff = lerp(el, wr, 0.80)
        upper = skin_tubes(f"Nour upper sleeve {s}", [sh, lerp(sh, el, 0.5), el], [(0, 1), (1, 2)],
                           [0.112, 0.096, 0.087], TEAL)
        PARTS.append((upper, ("upper_arm." + s,)))
        lower = skin_tubes(f"Nour lower sleeve {s}", [el, lerp(el, cuff, 0.5), cuff], [(0, 1), (1, 2)],
                           [0.087, 0.08, 0.072], TEAL)
        PARTS.append((lower, ("forearm." + s,)))
        PARTS.append((ellipsoid(f"Nour elbow {s}", el, (0.0875, 0.0875, 0.0875), TEAL), ("forearm." + s,)))
        d = (wr - el).normalized()
        cf = skin_tubes(f"Nour cuff {s}", [cuff - d * 0.012, cuff + d * 0.03], [(0, 1)], [0.074, 0.068], TEAL_DARK, subdiv=1)
        PARTS.append((cf, ("forearm." + s,)))
        arm_wrist = skin_tubes(f"Nour forearm skin {s}", [lerp(el, wr, 0.72), wr], [(0, 1)], [0.046, 0.044], SKIN)
        PARTS.append((arm_wrist, ("forearm." + s,)))
        hand_wrist = skin_tubes(f"Nour wrist {s}", [wr, lerp(wr, tail("hand." + s), 0.6)], [(0, 1)], [0.044, 0.05], SKIN)
        PARTS.append((hand_wrist, ("hand." + s,)))
        PARTS.append((ellipsoid(f"Nour wrist ball {s}", wr, (0.0445, 0.0445, 0.0445), SKIN), ("hand." + s,)))
        build_hand(s)

    # Trousers and shoes (mostly below the frame)
    for sx in (1, -1):
        leg = skin_tubes(f"Nour leg {sx}", [(sx * 0.13, 0.02, 0.62), (sx * 0.14, 0.0, 0.30), (sx * 0.14, 0.0, 0.05)],
                         [(0, 1), (1, 2)], [0.15, 0.12, 0.10], PANTS)
        PARTS.append((leg, ("root",)))
        PARTS.append((ellipsoid(f"Nour shoe {sx}", (sx * 0.14, -0.06, 0.04), (0.10, 0.16, 0.06), SHOES), ("root",)))


FINGERS = ("index", "middle", "ring", "pinky")


def build_hand(s):
    h = head("hand." + s)
    m1 = head(f"middle.1.{s}")
    v1 = (m1 - h).normalized()
    v2 = (head(f"pinky.1.{s}") - head(f"index.1.{s}")).normalized()
    n = v1.cross(v2) if s == "R" else v2.cross(v1)
    n.normalize()
    v2 = n.cross(v1).normalized()
    R = Matrix((v2, v1, n)).transposed()  # x across the palm, y toward the fingers, z out of the palm
    center = lerp(h, m1, 0.55)
    span = (head(f"index.1.{s}") - head(f"pinky.1.{s}")).length

    def palm_shape(p):
        if p.y > 0:  # wider at the knuckles
            p.x *= 1 + 0.12 * (p.y / 0.06)
        return p

    palm = ellipsoid(f"Nour palm {s}", center, (span * 0.62, (m1 - h).length * 0.58, 0.032), SKIN, rot=R, shape=palm_shape)
    PARTS.append((palm, (f"hand.{s}",)))
    radius = {"index": 0.0175, "middle": 0.018, "ring": 0.017, "pinky": 0.0152, "thumb": 0.02}
    for f in FINGERS + ("thumb",):
        b1, b2, b3 = (f"{f}.{k}.{s}" for k in (1, 2, 3))
        start = head(b1) if f != "thumb" else lerp(head(b1), h, 0.25)
        tip = tail(b3) + (tail(b3) - head(b3)).normalized() * 0.006
        r = radius[f]
        taper = [r * 1.05, r, r * 0.95, r * 0.85]
        if f == "thumb":  # shorter and fuller at the base, like a real thumb
            tip = lerp(head(b3), tail(b3), 0.8)
            taper = [0.026, 0.022, 0.019, 0.016]
        pts = [start, head(b2), head(b3), tip]
        tube = skin_tubes(f"Nour {f} {s}", pts, [(0, 1), (1, 2), (2, 3)], taper, SKIN)
        PARTS.append((tube, (f"hand.{s}", b1, b2, b3)))

# ------------------------------------------------------------------ skinning


def seg_dist(p, a, b):
    ab = b - a
    t = np.clip(((p - a) @ ab) / max(ab @ ab, 1e-9), 0, 1)
    return np.linalg.norm(p - (a + np.outer(t, ab)), axis=1)


def bind(o, bones, power=4, eps=0.004):
    """Vertex weights from the distance to each allowed bone: smooth at joints,
    rigid elsewhere (no bleeding between fingers or from arms into the body)."""
    P = np.array([o.matrix_world @ v.co for v in o.data.vertices])
    if len(bones) == 1:
        W = np.ones((len(P), 1))
    else:
        D = np.stack([seg_dist(P, np.array(BONES[b][0]), np.array(BONES[b][1])) for b in bones], axis=1)
        D = D - D.min(axis=1, keepdims=True)  # how much farther than the nearest bone
        W = 1.0 / (D + eps) ** power
        W /= W.sum(axis=1, keepdims=True)
        W[W < 0.02] = 0
        W /= W.sum(axis=1, keepdims=True)
    groups = [o.vertex_groups.new(name=b) for b in bones]
    for gi, g in enumerate(groups):
        for vi in np.nonzero(W[:, gi])[0]:
            g.add([int(vi)], float(W[vi, gi]), "REPLACE")
    o.parent = ARM
    o.matrix_parent_inverse = ARM.matrix_world.inverted()
    mod = o.modifiers.new("armature", "ARMATURE")
    mod.object = ARM


build()
for part in PARTS:
    bind(part[0], part[1], **(part[2] if len(part) > 2 else {}))

# One mesh per material keeps the file small and fast to draw on a TV.
by_mat = {}
for o, *_ in PARTS:
    by_mat.setdefault(o.data.materials[0].name, []).append(o)
for name, objs in by_mat.items():
    bpy.ops.object.select_all(action="DESELECT")
    for o in objs:
        o.select_set(True)
    bpy.context.view_layer.objects.active = objs[0]
    if len(objs) > 1:
        bpy.ops.object.join()
    objs[0].name = name

bpy.ops.export_scene.gltf(filepath=OUT, export_format="GLB", export_animations=False, export_skins=True,
                          export_yup=True, export_apply=False)
print("wrote", OUT, sum(len(o.data.vertices) for o in bpy.data.objects if o.type == "MESH"), "vertices")

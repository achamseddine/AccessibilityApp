#!/usr/bin/env python3
"""Builds the stand-in 3D interpreter (assets/models/interpreter.glb).

This is a PLACEHOLDER character. Its body, joints and clip names follow the
contract the app expects, so a real rigged character with motion-captured
International Sign clips can replace this file without code changes:

  * one clip per sign, named by concept id (HELLO, THANK-YOU, ...)
  * fingerspelling clips named FS_A ... FS_Z
  * a looping IDLE clip
  * nodes named BrowL / BrowR (raised by the app for questions)

The gestures below are rough approximations for testing only. They are NOT
verified International Sign and must be replaced by clips recorded with Deaf
IS signers before anyone relies on the app.

Usage: python3 tools/make_interpreter.py [output.glb]
"""
import json
import math
import struct
import sys

import numpy as np

# ---------------------------------------------------------------- math helpers


def q_axis(axis, deg):
    a = math.radians(deg) / 2
    s = math.sin(a)
    x, y, z = axis
    return np.array([x * s, y * s, z * s, math.cos(a)])  # glTF order x y z w


def qmul(a, b):
    ax, ay, az, aw = a
    bx, by, bz, bw = b
    return np.array([
        aw * bx + ax * bw + ay * bz - az * by,
        aw * by - ax * bz + ay * bw + az * bx,
        aw * bz + ax * by - ay * bx + az * bw,
        aw * bw - ax * bx - ay * by - az * bz,
    ])


def qx(d):
    return q_axis((1, 0, 0), d)


def qy(d):
    return q_axis((0, 1, 0), d)


def qz(d):
    return q_axis((0, 0, 1), d)


IDENT = np.array([0.0, 0.0, 0.0, 1.0])


def srgb(hexcol):
    h = hexcol.lstrip('#')
    out = []
    for i in (0, 2, 4):
        c = int(h[i:i + 2], 16) / 255
        out.append(c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4)
    return out + [1.0]

# ---------------------------------------------------------------- geometry


def ellipsoid(rx, ry, rz, seg=20, rings=14):
    pos, nor, idx = [], [], []
    for i in range(rings + 1):
        v = math.pi * i / rings
        for j in range(seg + 1):
            u = 2 * math.pi * j / seg
            x, y, z = math.sin(v) * math.cos(u), math.cos(v), math.sin(v) * math.sin(u)
            pos.append((x * rx, y * ry, z * rz))
            n = np.array([x / rx, y / ry, z / rz])
            n = n / (np.linalg.norm(n) or 1)
            nor.append(tuple(n))
    for i in range(rings):
        for j in range(seg):
            a = i * (seg + 1) + j
            b = a + seg + 1
            idx += [a, a + 1, b, a + 1, b + 1, b]
    return np.array(pos, np.float32), np.array(nor, np.float32), np.array(idx, np.uint16)


class Builder:
    def __init__(self):
        self.bin = bytearray()
        self.views, self.accessors, self.meshes, self.nodes = [], [], [], []
        self.materials, self.mat_index = [], {}
        self.anims = []

    def _view(self, data, target=None):
        while len(self.bin) % 4:
            self.bin.append(0)
        off = len(self.bin)
        self.bin += data
        v = {"buffer": 0, "byteOffset": off, "byteLength": len(data)}
        if target:
            v["target"] = target
        self.views.append(v)
        return len(self.views) - 1

    def _acc(self, arr, ctype, typ, target=None, minmax=False):
        view = self._view(arr.tobytes(), target)
        a = {"bufferView": view, "componentType": ctype, "count": len(arr), "type": typ}
        if minmax:
            a["min"] = [float(x) for x in np.atleast_1d(arr.min(axis=0))]
            a["max"] = [float(x) for x in np.atleast_1d(arr.max(axis=0))]
        self.accessors.append(a)
        return len(self.accessors) - 1

    def material(self, name, hexcol, rough=0.7):
        if name not in self.mat_index:
            self.materials.append({"name": name, "pbrMetallicRoughness": {
                "baseColorFactor": srgb(hexcol), "metallicFactor": 0.0, "roughnessFactor": rough}})
            self.mat_index[name] = len(self.materials) - 1
        return self.mat_index[name]

    def mesh(self, name, geom, mat):
        p, n, i = geom
        pa = self._acc(p, 5126, "VEC3", 34962, True)
        na = self._acc(n, 5126, "VEC3", 34962)
        ia = self._acc(i, 5123, "SCALAR", 34963)
        self.meshes.append({"name": name, "primitives": [
            {"attributes": {"POSITION": pa, "NORMAL": na}, "indices": ia, "material": mat}]})
        return len(self.meshes) - 1

    def node(self, name, parent=None, t=(0, 0, 0), r=None, mesh=None):
        nd = {"name": name, "translation": [float(v) for v in t]}
        if r is not None:
            nd["rotation"] = [float(v) for v in r]
        if mesh is not None:
            nd["mesh"] = mesh
        self.nodes.append(nd)
        idx = len(self.nodes) - 1
        if parent is not None:
            self.nodes[parent].setdefault("children", []).append(idx)
        return idx

    def geom(self, name, parent, center, radii, mat):
        m = self.mesh(name, ellipsoid(*radii), mat)
        return self.node(name, parent, center, mesh=m)

    def write(self, path, roots):
        gltf = {
            "asset": {"version": "2.0", "generator": "signview make_interpreter.py"},
            "scene": 0, "scenes": [{"nodes": roots}],
            "nodes": self.nodes, "meshes": self.meshes, "materials": self.materials,
            "accessors": self.accessors, "bufferViews": self.views,
            "buffers": [{"byteLength": len(self.bin)}],
            "animations": self.anims,
        }
        js = json.dumps(gltf, separators=(",", ":")).encode()
        js += b" " * ((4 - len(js) % 4) % 4)
        while len(self.bin) % 4:
            self.bin.append(0)
        total = 12 + 8 + len(js) + 8 + len(self.bin)
        with open(path, "wb") as f:
            f.write(struct.pack("<III", 0x46546C67, 2, total))
            f.write(struct.pack("<II", len(js), 0x4E4F534A) + js)
            f.write(struct.pack("<II", len(self.bin), 0x004E4942) + bytes(self.bin))

# ---------------------------------------------------------------- the character

SKIN, SHIRT, SLEEVE, HAIR, DARK = "#DFA57F", "#175A55", "#1B635D", "#3A2419", "#2B1A12"
PANTS, SILVER = "#1D1D21", "#C9CCD1"
# Look follows docs/character-reference.png (teal sweater, long dark-brown hair).
FINGERS = ["Index", "Middle", "Ring", "Pinky"]


def build_body(b):
    skin = b.material("skin", SKIN, 0.6)
    shirt = b.material("shirt", SHIRT, 0.85)
    sleeve = b.material("sleeve", SLEEVE, 0.85)
    hair = b.material("hair", HAIR, 0.5)
    dark = b.material("eyes", DARK, 0.3)
    lips = b.material("lips", "#C0675A", 0.5)
    pants = b.material("pants", PANTS, 0.9)
    silver = b.material("silver", SILVER, 0.25)

    root = b.node("Interpreter")
    b.geom("Chest", root, (0, 0.40, 0), (0.215, 0.2, 0.12), shirt)
    b.geom("Waist", root, (0, 0.13, 0), (0.18, 0.21, 0.11), shirt)
    b.geom("Hem", root, (0, -0.05, 0), (0.175, 0.04, 0.108), shirt)
    b.geom("Pants", root, (0, -0.12, 0), (0.17, 0.1, 0.1), pants)
    b.geom("Neck", root, (0, 0.62, -0.005), (0.048, 0.07, 0.045), skin)
    head = b.node("Head", root, (0, 0.77, 0))
    b.geom("Skull", head, (0, 0, 0), (0.092, 0.118, 0.1), skin)
    b.geom("Hair", head, (0, 0.03, -0.022), (0.098, 0.106, 0.098), hair)
    # Long wavy hair: a mass behind the head down to the shoulders, and locks at the sides.
    b.geom("HairBack", head, (0, -0.09, -0.05), (0.13, 0.21, 0.075), hair)
    b.geom("HairTop", head, (0.012, 0.06, 0.0), (0.104, 0.075, 0.1), hair)
    for x in (0.1, -0.1):
        b.geom("Lock%+.0f" % (x * 10), head, (x, -0.1, -0.005), (0.042, 0.15, 0.05), hair)
        b.geom("LockEnd%+.0f" % (x * 10), head, (x * 1.15, -0.24, -0.02), (0.045, 0.07, 0.05), hair)
    for x in (0.09, -0.09):
        b.geom("Earring%+.0f" % (x * 10), head, (x, -0.04, 0.012), (0.008, 0.009, 0.008), silver)
    b.geom("EarL", head, (0.09, -0.005, -0.005), (0.014, 0.026, 0.012), skin)
    b.geom("EarR", head, (-0.09, -0.005, -0.005), (0.014, 0.026, 0.012), skin)
    b.geom("EyeL", head, (0.033, 0.005, 0.088), (0.011, 0.013, 0.008), dark)
    b.geom("EyeR", head, (-0.033, 0.005, 0.088), (0.011, 0.013, 0.008), dark)
    b.geom("Nose", head, (0, -0.025, 0.1), (0.012, 0.018, 0.012), skin)
    b.geom("Mouth", head, (0, -0.062, 0.087), (0.024, 0.006, 0.008), lips)
    for side, x in (("L", 0.034), ("R", -0.034)):
        brow = b.node("Brow" + side, head, (x, 0.04, 0.09))
        b.geom("BrowGeom" + side, brow, (0, 0, 0), (0.022, 0.0055, 0.006), hair)

    for side in ("R", "L"):
        s = -1 if side == "R" else 1           # R arm is on -x (viewer's left)
        sh = b.node("Shoulder_" + side, root, (s * 0.19, 0.5, 0))
        b.geom("ShoulderCap_" + side, sh, (0, 0, 0), (0.06, 0.06, 0.06), shirt)
        b.geom("UpperArm_" + side, sh, (0, -0.13, 0), (0.052, 0.16, 0.052), sleeve)
        el = b.node("Elbow_" + side, sh, (0, -0.27, 0))
        b.geom("Forearm_" + side, el, (0, -0.12, 0), (0.043, 0.145, 0.043), sleeve)
        wr = b.node("Wrist_" + side, el, (0, -0.255, 0))
        b.geom("Palm_" + side, wr, (0, -0.045, 0), (0.04, 0.052, 0.019), skin)
        for k, name in enumerate(FINGERS):
            fx = s * (-0.026 + 0.0175 * k)  # index finger next to the thumb
            l1 = [0.026, 0.03, 0.028, 0.022][k]
            f1 = b.node(f"{name}1_{side}", wr, (fx, -0.088, 0))
            b.geom(f"{name}1Geom_{side}", f1, (0, -l1 / 2, 0), (0.0085, l1 / 2 + 0.006, 0.0085), skin)
            f2 = b.node(f"{name}2_{side}", f1, (0, -l1, 0))
            b.geom(f"{name}2Geom_{side}", f2, (0, -0.016, 0), (0.008, 0.02, 0.008), skin)
        t0 = b.node("Thumb1_" + side, wr, (s * -0.036, -0.03, 0.01))
        b.geom("Thumb1Geom_" + side, t0, (0, -0.02, 0), (0.01, 0.026, 0.01), skin)
        t1 = b.node("Thumb2_" + side, t0, (0, -0.038, 0))
        b.geom("Thumb2Geom_" + side, t1, (0, -0.016, 0), (0.009, 0.02, 0.009), skin)
    return root

# ---------------------------------------------------------------- poses

# Hand shapes: curl per finger (index, middle, ring, pinky) 0 = straight, 1 = fist,
# and thumb 0 = out to the side, 1 = folded across the palm.
HS = {
    "open": ([0, 0, 0, 0], 0.15), "relaxed": ([0.25, 0.3, 0.35, 0.35], 0.3),
    "flat": ([0, 0, 0, 0], 0.9), "fist": ([1, 1, 1, 1], 0.9), "A": ([1, 1, 1, 1], 0.25),
    "S": ([1, 1, 1, 1], 1.0), "B": ([0, 0, 0, 0], 1.0), "C": ([0.45, 0.45, 0.45, 0.45], 0.35),
    "D": ([0, 0.8, 0.8, 0.8], 0.8), "E": ([0.8, 0.8, 0.8, 0.8], 1.0), "F": ([0.75, 0, 0, 0], 0.8),
    "G": ([0, 1, 1, 1], 0.2), "H": ([0, 0, 1, 1], 0.9), "I": ([1, 1, 1, 0], 0.9),
    "K": ([0, 0.2, 1, 1], 0.4), "L": ([0, 1, 1, 1], 0.0), "M": ([0.85, 0.85, 0.85, 1], 1.0),
    "N": ([0.85, 0.85, 1, 1], 1.0), "O": ([0.6, 0.6, 0.6, 0.6], 0.7), "R": ([0, 0.1, 1, 1], 0.9),
    "U": ([0, 0, 1, 1], 0.95), "V": ([0, 0, 1, 1], 0.9), "W": ([0, 0, 0, 1], 0.9),
    "X": ([0.55, 1, 1, 1], 0.9), "Y": ([1, 1, 1, 0], 0.0), "Q": ([0, 1, 1, 1], 0.2),
    "T": ([0.8, 1, 1, 1], 0.7), "point": ([0, 1, 1, 1], 0.9), "thumbs": ([1, 1, 1, 1], 0.0),
    "3": ([0, 0, 1, 1], 0.0), "bent": ([0.5, 0.5, 0.5, 0.5], 0.8), "claw": ([0.55, 0.55, 0.55, 0.55], 0.2),
}


def arm(side, flex=10, abd=8, twist=0, elbow=20, wflex=0, wtwist=0, wdev=0, hand="relaxed"):
    """Joint rotations for one arm.
    flex: raise forward, abd: raise sideways, twist: + turns the forearm outward,
    elbow: bend, wflex/wtwist/wdev: wrist bend / forearm roll / side tilt."""
    s = 1 if side == "R" else -1
    rot = {}
    rot["Shoulder_" + side] = qmul(qmul(qz(-s * abd), qx(-flex)), qy(-s * twist))
    rot["Elbow_" + side] = qx(-elbow)
    rot["Wrist_" + side] = qmul(qmul(qy(-s * wtwist), qx(-wflex)), qz(-s * wdev))
    curls, thumb = HS[hand]
    for name, c in zip(FINGERS, curls):
        rot[f"{name}1_{side}"] = qx(-80 * c)
        rot[f"{name}2_{side}"] = qx(-95 * c)
    # thumb 0: out to the side (away from the palm); 1: folded across the palm
    rot["Thumb1_" + side] = qmul(qz(s * (-35 + 75 * thumb)), qx(-45 * thumb))
    rot["Thumb2_" + side] = qx(-55 * thumb)
    return rot


def pose(r=None, l=None, head=(0, 0, 0)):
    out = {}
    out.update(arm("R", **(r or REST)))
    out.update(arm("L", **(l or REST)))
    out["Head"] = qmul(qmul(qy(head[1]), qx(head[0])), qz(head[2]))
    return out


REST = dict(flex=10, abd=5, twist=-15, elbow=70, wtwist=-30, hand="relaxed")
# Hand held up in signing space in front of the right shoulder, palm toward the viewer.
SPACE = dict(flex=15, abd=15, twist=0, elbow=135, wflex=0, wtwist=180)
# Hand in front of the chest.
CHEST = dict(flex=20, abd=10, twist=-35, elbow=110, wtwist=150)


def sp(**kw):
    d = dict(SPACE)
    d.update(kw)
    return d


# Each sign: list of (seconds, pose). The app crossfades from whatever was playing,
# so clips start near the rest pose and end back at it.
def signs():
    R0 = pose()
    S = {}
    S["IDLE"] = [(0, R0), (2, pose(r=dict(REST, flex=14), l=dict(REST, flex=14), head=(2, 0, 0))), (4, R0)]
    wave = dict(flex=30, abd=25, twist=-10, elbow=140, wtwist=0, hand="open")  # beside the head, not out to the side
    S["HELLO"] = [(0, R0), (0.35, pose(r=wave)), (0.6, pose(r=dict(wave, wdev=18))),
                  (0.85, pose(r=dict(wave, wdev=-12))), (1.2, R0)]
    S["THANK-YOU"] = [(0, R0), (0.35, pose(r=dict(flex=20, abd=5, twist=-25, elbow=145, wtwist=150, hand="flat"))),
                      (0.75, pose(r=dict(flex=40, abd=8, twist=-15, elbow=95, wtwist=170, hand="flat"), head=(4, 0, 0))),
                      (1.1, R0)]
    S["WELCOME"] = [(0, R0), (0.35, pose(r=dict(flex=40, abd=35, twist=20, elbow=70, wtwist=-60, hand="flat"))),
                    (0.8, pose(r=dict(flex=30, abd=5, twist=-30, elbow=95, wtwist=-60, hand="flat"))), (1.1, R0)]
    two_apart = dict(flex=20, abd=20, twist=-10, elbow=115, wtwist=120, hand="C")
    two_close = dict(flex=25, abd=5, twist=-45, elbow=115, wtwist=120, hand="O")
    S["MEETING"] = [(0, R0), (0.35, pose(r=two_apart, l=two_apart)), (0.8, pose(r=two_close, l=two_close)), (1.15, R0)]
    base = dict(flex=20, abd=10, elbow=90, twist=-30, wtwist=-90, hand="flat")
    S["START"] = [(0, R0), (0.3, pose(r=sp(twist=-20, hand="point"), l=base)),
                  (0.7, pose(r=sp(twist=-20, wtwist=90, hand="point"), l=base)), (1.0, R0)]
    S["FINISH"] = [(0, R0), (0.3, pose(r=sp(hand="open"), l=sp(hand="open"))),
                   (0.65, pose(r=sp(wtwist=90, hand="open"), l=sp(wtwist=90, hand="open"))), (0.95, R0)]
    q = dict(flex=25, abd=18, twist=10, elbow=100, wtwist=-90, hand="open")
    S["QUESTION"] = [(0, R0), (0.35, pose(r=q, l=q, head=(-4, 0, 6))), (0.8, pose(r=dict(q, abd=26), l=dict(q, abd=26), head=(-4, 0, 6))), (1.1, R0)]
    S["YES"] = [(0, R0), (0.25, pose(r=sp(hand="S"))), (0.45, pose(r=sp(wflex=35, hand="S"), head=(10, 0, 0))),
                (0.65, pose(r=sp(hand="S"))), (0.85, pose(r=sp(wflex=35, hand="S"), head=(10, 0, 0))), (1.1, R0)]
    S["NO"] = [(0, R0), (0.25, pose(r=sp(hand="point"))), (0.45, pose(r=sp(wdev=20, hand="point"), head=(0, 12, 0))),
               (0.65, pose(r=sp(wdev=-20, hand="point"), head=(0, -12, 0))), (0.85, pose(r=sp(hand="point"))), (1.05, R0)]
    S["GOOD"] = [(0, R0), (0.35, pose(r=sp(wtwist=90, hand="thumbs"))), (0.7, pose(r=sp(wtwist=90, elbow=120, flex=25, hand="thumbs"))), (1.0, R0)]
    S["PLEASE"] = [(0, R0), (0.3, pose(r=dict(CHEST, hand="flat"))), (0.6, pose(r=dict(CHEST, abd=16, hand="flat"))),
                   (0.9, pose(r=dict(CHEST, hand="flat"))), (1.15, R0)]
    S["UNDERSTAND"] = [(0, R0), (0.35, pose(r=sp(abd=25, elbow=150, hand="S"))), (0.7, pose(r=sp(abd=25, elbow=150, hand="point"))), (1.0, R0)]
    left_wrist = dict(flex=20, abd=12, twist=-30, elbow=90, wtwist=-90, hand="S")
    S["TIME"] = [(0, R0), (0.3, pose(r=dict(CHEST, hand="point"), l=left_wrist)),
                 (0.6, pose(r=dict(CHEST, elbow=100, hand="point"), l=left_wrist)), (0.9, R0)]
    down = dict(flex=25, abd=15, twist=-20, elbow=90, wtwist=-90, hand="flat")
    S["TODAY"] = [(0, R0), (0.3, pose(r=down, l=down)), (0.6, pose(r=dict(down, flex=15, elbow=80), l=dict(down, flex=15, elbow=80))), (0.9, R0)]
    S["YOU"] = [(0, R0), (0.3, pose(r=dict(flex=55, abd=10, twist=-10, elbow=40, wtwist=-90, hand="point"))),
                (0.6, pose(r=dict(flex=60, abd=10, twist=-10, elbow=30, wtwist=-90, hand="point"))), (0.85, R0)]
    S["ME"] = [(0, R0), (0.3, pose(r=dict(flex=15, abd=5, twist=-45, elbow=125, wtwist=60, hand="point"))),
               (0.6, pose(r=dict(flex=12, abd=5, twist=-50, elbow=130, wtwist=60, hand="point"))), (0.85, R0)]
    # A flat hand, palm down, sweeping across the people in front, at chest height.
    S["ALL"] = [(0, R0), (0.3, pose(r=dict(flex=60, abd=40, twist=10, elbow=35, wtwist=-90, hand="flat"))),
                (0.6, pose(r=dict(flex=70, abd=10, twist=-10, elbow=35, wtwist=-90, hand="flat"))),
                (0.9, pose(r=dict(flex=68, abd=-8, twist=-15, elbow=40, wtwist=-90, hand="flat"))), (1.2, R0)]
    fist = dict(flex=20, abd=12, twist=-30, elbow=95, wtwist=-90, hand="S")
    S["WORK"] = [(0, R0), (0.25, pose(r=fist, l=fist)), (0.45, pose(r=dict(fist, elbow=108), l=fist)),
                 (0.65, pose(r=fist, l=fist)), (0.9, R0)]
    S["HELP"] = [(0, R0), (0.3, pose(r=dict(CHEST, wtwist=90, hand="A"), l=dict(base, flex=15))),
                 (0.7, pose(r=dict(CHEST, wtwist=90, flex=30, hand="A"), l=dict(base, flex=25))), (1.0, R0)]
    S["AGAIN"] = [(0, R0), (0.3, pose(r=sp(twist=-20, hand="C"), l=base)),
                  (0.65, pose(r=dict(CHEST, hand="O"), l=base)), (0.95, R0)]
    # ---- Extended placeholder vocabulary (to be replaced by signs recorded with Deaf IS signers) ----
    CHIN = dict(flex=20, abd=5, twist=-25, elbow=145, wtwist=150)
    TEMPLE = dict(flex=42, abd=26, twist=-10, elbow=155, wtwist=150)
    EYE = dict(flex=28, abd=12, twist=-20, elbow=150, wtwist=150)
    palm_up = dict(flex=20, abd=10, elbow=90, twist=-30, wtwist=-90, hand="flat")
    side_pt = dict(flex=55, abd=22, twist=10, elbow=70, wtwist=-90, hand="point")

    def tap(r, l=None, head=(0, 0, 0), up=None, dur=0.95):
        """Hand goes to r, lifts a little (or to up), comes back: a tap or short repeat."""
        lift = up or dict(r, elbow=r.get("elbow", 90) - 12)
        return [(0, R0), (0.3, pose(r=r, l=l, head=head)), (0.5, pose(r=lift, l=l, head=head)),
                (0.7, pose(r=r, l=l, head=head)), (dur, R0)]

    def move(a, b, la=None, lb=None, head=(0, 0, 0), dur=1.0):
        """From position a to position b (both hands if la/lb given)."""
        return [(0, R0), (0.3, pose(r=a, l=la, head=head)), (0.7, pose(r=b, l=lb or la, head=head)), (dur, R0)]

    # Question words (eyebrows lowered, head forward is shown by the face channel)
    qh = (-4, 0, 6)
    S["WHAT"] = [(0, R0), (0.3, pose(r=dict(q, hand="open"), l=dict(q, hand="open"), head=qh)),
                 (0.5, pose(r=dict(q, abd=24), l=dict(q, abd=24), head=qh)),
                 (0.7, pose(r=q, l=q, head=qh)), (1.0, R0)]
    S["WHERE"] = [(0, R0), (0.3, pose(r=sp(hand="point", wtwist=90), head=qh)),
                  (0.45, pose(r=sp(hand="point", wtwist=90, wdev=18), head=qh)),
                  (0.6, pose(r=sp(hand="point", wtwist=90, wdev=-18), head=qh)),
                  (0.75, pose(r=sp(hand="point", wtwist=90, wdev=18), head=qh)), (1.0, R0)]
    S["WHEN"] = move(sp(hand="point", abd=25), sp(hand="point", abd=5), la=dict(palm_up, hand="point"), head=qh)
    S["WHO"] = tap(dict(CHIN, hand="point"), up=dict(CHIN, hand="point", wdev=20), head=qh)
    S["WHY"] = move(dict(TEMPLE, hand="flat"), sp(hand="Y"), head=qh)
    hw = dict(flex=20, abd=8, twist=-40, elbow=110, wtwist=120, hand="bent")
    S["HOW"] = move(hw, dict(hw, wtwist=-30), la=hw, lb=dict(hw, wtwist=-30), head=qh)

    # People
    S["WE"] = move(dict(flex=15, abd=10, twist=-40, elbow=125, wtwist=60, hand="point"),
                   dict(flex=15, abd=-10, twist=-60, elbow=130, wtwist=60, hand="point"))
    S["HE-SHE"] = tap(side_pt, up=dict(side_pt, elbow=50))
    S["NAME"] = tap(dict(CHEST, hand="H", wtwist=170), l=dict(palm_up, hand="H", wtwist=0))
    S["FAMILY"] = move(sp(hand="F", abd=30), sp(hand="F", abd=8), la=sp(hand="F", abd=30), lb=sp(hand="F", abd=8))
    S["CHILD"] = tap(dict(flex=25, abd=14, twist=0, elbow=95, wtwist=-90, hand="flat"),
                     up=dict(flex=25, abd=14, twist=0, elbow=108, wtwist=-90, hand="flat"))

    # Conversation
    S["SORRY"] = [(0, R0), (0.25, pose(r=dict(CHEST, hand="A"))), (0.45, pose(r=dict(CHEST, abd=18, hand="A"))),
                  (0.65, pose(r=dict(CHEST, abd=4, hand="A"))), (0.85, pose(r=dict(CHEST, hand="A"))), (1.1, R0)]
    S["OK"] = tap(sp(hand="F", wtwist=90), up=sp(hand="F", wtwist=90, wflex=25))
    S["WAIT"] = [(0, R0), (0.3, pose(r=dict(q, hand="open"), l=dict(q, hand="open"))),
                 (0.5, pose(r=dict(q, hand="relaxed"), l=dict(q, hand="relaxed"))),
                 (0.7, pose(r=dict(q, hand="open"), l=dict(q, hand="open"))), (1.0, R0)]
    S["STOP"] = move(sp(hand="flat", wtwist=90, elbow=150), sp(hand="flat", wtwist=90, elbow=110), la=palm_up)
    S["SEE"] = move(dict(EYE, hand="V"), sp(hand="V", wtwist=90))
    S["SAY"] = move(dict(CHIN, hand="point"), sp(hand="point", wtwist=90))
    S["HEAR"] = tap(dict(TEMPLE, abd=38, hand="C"))
    S["KNOW"] = tap(dict(TEMPLE, hand="flat"))
    S["THINK"] = tap(dict(TEMPLE, hand="point"), up=dict(TEMPLE, hand="point", wdev=20))
    S["WANT"] = move(sp(hand="claw", wtwist=-90), dict(CHEST, hand="claw", wtwist=-60),
                     la=sp(hand="claw", wtwist=-90), lb=dict(CHEST, hand="claw", wtwist=-60))
    S["NEED"] = tap(sp(hand="X", wtwist=90), up=sp(hand="X", wtwist=90, wflex=35))
    S["CAN"] = move(sp(hand="S", elbow=130), sp(hand="S", elbow=100), la=sp(hand="S", elbow=130), lb=sp(hand="S", elbow=100))
    S["MORE"] = tap(sp(hand="O", abd=4, twist=-20), l=sp(hand="O", abd=4, twist=-20),
                    up=sp(hand="O", abd=18, twist=-10))
    S["SHARE"] = [(0, R0), (0.3, pose(r=dict(CHEST, hand="flat", wtwist=90), l=palm_up)),
                  (0.5, pose(r=dict(CHEST, hand="flat", wtwist=90, abd=18), l=palm_up)),
                  (0.7, pose(r=dict(CHEST, hand="flat", wtwist=90), l=palm_up)), (1.0, R0)]
    S["SEND"] = move(dict(CHEST, hand="bent", wtwist=180), sp(hand="open", wtwist=180, elbow=100), la=palm_up)
    S["DOCUMENT"] = move(sp(hand="flat", wtwist=90, abd=4), sp(hand="flat", wtwist=-30, abd=20),
                         la=sp(hand="flat", wtwist=90, abd=4), lb=sp(hand="flat", wtwist=-30, abd=20))
    S["MONEY"] = tap(dict(CHEST, hand="O", wtwist=180), l=palm_up)
    S["PROBLEM"] = move(dict(hw, hand="V"), dict(hw, hand="V", wtwist=-30), la=dict(hw, hand="V"), lb=dict(hw, hand="V", wtwist=-30))
    S["IMPORTANT"] = move(sp(hand="F", abd=20, elbow=110), sp(hand="F", abd=4, elbow=145),
                          la=sp(hand="F", abd=20, elbow=110), lb=sp(hand="F", abd=4, elbow=145))
    S["SCHOOL"] = tap(dict(CHEST, hand="flat", wtwist=180), l=palm_up)
    S["WATER"] = tap(dict(CHIN, hand="W"))
    S["HEALTH"] = move(dict(CHEST, hand="open", abd=4), sp(hand="S", abd=20),
                       la=dict(CHEST, hand="open", abd=4), lb=sp(hand="S", abd=20))

    # Time
    S["NOW"] = move(sp(hand="Y", elbow=125, wtwist=-60), sp(hand="Y", elbow=100, wtwist=-60),
                    la=sp(hand="Y", elbow=125, wtwist=-60), lb=sp(hand="Y", elbow=100, wtwist=-60))
    S["TOMORROW"] = move(dict(CHIN, abd=18, hand="A"), sp(hand="A", abd=18, wtwist=60))
    S["YESTERDAY"] = move(dict(CHIN, abd=18, hand="A"), dict(TEMPLE, abd=40, hand="A"))
    S["WEEK"] = move(dict(CHEST, hand="point", abd=0), dict(CHEST, hand="point", abd=18), la=palm_up)
    S["MONTH"] = move(dict(CHEST, hand="point", elbow=130), dict(CHEST, hand="point", elbow=100),
                      la=dict(palm_up, hand="point", wtwist=0))
    S["NEXT"] = move(dict(CHEST, hand="bent"), sp(hand="bent", wtwist=90), la=dict(CHEST, hand="bent"))
    S["LATER"] = move(sp(hand="L", wtwist=90), sp(hand="L", wtwist=90, wdev=-35))

    # Actions
    S["GO"] = move(dict(CHEST, hand="point", wtwist=90), sp(hand="point", wtwist=90, flex=35, elbow=80),
                   la=dict(CHEST, hand="point", wtwist=90), lb=sp(hand="point", wtwist=90, flex=35, elbow=80))
    S["COME"] = move(sp(hand="point", wtwist=-90, flex=35, elbow=80), dict(CHEST, hand="point", wtwist=-90))
    S["GIVE"] = move(dict(CHEST, hand="O", wtwist=-90), sp(hand="open", wtwist=-90, flex=35, elbow=80))
    S["MAKE"] = tap(dict(CHEST, hand="S", wtwist=90, abd=4), l=dict(CHEST, hand="S", wtwist=90, abd=4),
                    up=dict(CHEST, hand="S", wtwist=0, abd=4))
    S["CHANGE"] = move(dict(hw, hand="X"), dict(hw, hand="X", wtwist=-60), la=dict(hw, hand="X"), lb=dict(hw, hand="X", wtwist=-60))
    S["DECIDE"] = move(dict(TEMPLE, hand="point"), sp(hand="F", wtwist=90, elbow=100), lb=sp(hand="F", wtwist=90, elbow=100))
    S["PLAN"] = move(sp(hand="flat", wtwist=90, abd=10), sp(hand="flat", wtwist=90, abd=-5, flex=30),
                     la=sp(hand="flat", wtwist=90, abd=10), lb=sp(hand="flat", wtwist=90, abd=-5, flex=30))
    S["LEARN"] = move(dict(CHEST, hand="claw", wtwist=-90), dict(TEMPLE, hand="O"), la=palm_up)
    S["READ"] = move(dict(CHEST, hand="V", wtwist=180, elbow=130), dict(CHEST, hand="V", wtwist=180, elbow=100), la=palm_up)
    S["WRITE"] = tap(dict(CHEST, hand="O", wtwist=180, abd=4), l=palm_up, up=dict(CHEST, hand="O", wtwist=180, abd=18))
    S["EMAIL"] = move(dict(CHEST, hand="O", wtwist=180), sp(hand="open", wtwist=180, elbow=100),
                           la=dict(palm_up, hand="C", wtwist=0))
    S["PHONE"] = tap(dict(TEMPLE, abd=38, hand="Y"))
    S["COMPUTER"] = [(0, R0), (0.25, pose(r=sp(hand="claw", wtwist=180, elbow=95), l=sp(hand="claw", wtwist=180, elbow=95))),
                     (0.45, pose(r=sp(hand="claw", wtwist=180, elbow=90), l=sp(hand="claw", wtwist=180, elbow=100))),
                     (0.65, pose(r=sp(hand="claw", wtwist=180, elbow=100), l=sp(hand="claw", wtwist=180, elbow=90))), (0.95, R0)]


    # Qualities
    S["BIG"] = move(sp(hand="C", abd=8, wtwist=0), sp(hand="C", abd=30, wtwist=0), la=sp(hand="C", abd=8, wtwist=0),
                    lb=sp(hand="C", abd=30, wtwist=0))
    S["SMALL"] = move(sp(hand="flat", abd=22, wtwist=0), sp(hand="flat", abd=6, wtwist=0),
                      la=sp(hand="flat", abd=22, wtwist=0), lb=sp(hand="flat", abd=6, wtwist=0))
    S["NEW"] = move(dict(CHEST, hand="bent", wtwist=-90, abd=0), sp(hand="bent", wtwist=-90, abd=16), la=palm_up)
    S["READY"] = move(sp(hand="flat", wtwist=0, abd=24, elbow=110), sp(hand="flat", wtwist=0, abd=10, elbow=100),
                      la=sp(hand="flat", wtwist=0, abd=24, elbow=110), lb=sp(hand="flat", wtwist=0, abd=10, elbow=100))
    S["RIGHT"] = tap(sp(hand="point", wtwist=90, abd=6), l=sp(hand="point", wtwist=90, abd=6),
                     up=sp(hand="point", wtwist=90, abd=6, elbow=120))
    S["WRONG"] = tap(dict(CHIN, hand="Y"))
    S["EASY"] = move(sp(hand="bent", wtwist=-90), sp(hand="bent", wtwist=-90, wflex=-40), la=palm_up)
    S["DIFFICULT"] = tap(dict(hw, hand="X"), l=dict(hw, hand="X"), up=dict(hw, hand="X", elbow=125))
    S["MANY"] = move(sp(hand="S", wtwist=-90), sp(hand="open", wtwist=-90), la=sp(hand="S", wtwist=-90), lb=sp(hand="open", wtwist=-90))
    S["HAPPY"] = [(0, R0), (0.3, pose(r=dict(CHEST, hand="flat"), head=(-4, 0, 0))),
                  (0.55, pose(r=dict(CHEST, hand="flat", elbow=95), head=(-4, 0, 0))),
                  (0.8, pose(r=dict(CHEST, hand="flat"), head=(-4, 0, 0))), (1.05, R0)]
    S["LATE"] = tap(dict(flex=10, abd=20, twist=10, elbow=40, wtwist=-90, hand="flat"),
                    up=dict(flex=10, abd=20, twist=10, elbow=55, wtwist=-90, hand="flat"))

    # Time of day and calendar
    S["DAY"] = move(sp(hand="point", abd=30, elbow=140), sp(hand="point", abd=0, elbow=110), la=dict(palm_up, wtwist=0))
    # The sun rising: the left forearm is the horizon, the right hand comes up from behind it.
    horizon = dict(flex=25, abd=8, twist=-55, elbow=100, wtwist=-90, hand="flat")
    S["MORNING"] = [(0, R0), (0.3, pose(r=dict(flex=12, abd=8, twist=-45, elbow=75, wtwist=0, hand="flat"), l=horizon)),
                    (0.75, pose(r=dict(flex=30, abd=12, twist=-20, elbow=140, wtwist=0, hand="flat"), l=horizon)), (1.05, R0)]
    S["EVENING"] = move(sp(hand="bent", wtwist=180, elbow=130), sp(hand="bent", wtwist=180, elbow=100), la=dict(palm_up, wtwist=0))
    S["YEAR"] = [(0, R0), (0.3, pose(r=sp(hand="S", abd=4), l=sp(hand="S", abd=4))),
                 (0.55, pose(r=sp(hand="S", abd=4, elbow=150), l=sp(hand="S", abd=4))),
                 (0.8, pose(r=sp(hand="S", abd=4), l=sp(hand="S", abd=4))), (1.05, R0)]
    S["BEFORE"] = move(sp(hand="bent", wtwist=0), dict(CHEST, hand="bent", wtwist=0, abd=20), la=sp(hand="bent", wtwist=180))
    S["AFTER"] = move(dict(CHEST, hand="bent", wtwist=0), sp(hand="bent", wtwist=0, flex=35, elbow=90), la=sp(hand="bent", wtwist=180))

    # Places and organisation
    S["OFFICE"] = move(sp(hand="flat", wtwist=90, abd=20), sp(hand="flat", wtwist=0, abd=20),
                       la=sp(hand="flat", wtwist=90, abd=20), lb=sp(hand="flat", wtwist=0, abd=20))
    S["COUNTRY"] = [(0, R0), (0.3, pose(r=dict(CHEST, hand="flat", wtwist=180), l=dict(left_wrist, hand="S"))),
                    (0.6, pose(r=dict(CHEST, hand="flat", wtwist=180, abd=20), l=dict(left_wrist, hand="S"))), (0.95, R0)]
    S["PEOPLE"] = [(0, R0), (0.3, pose(r=sp(hand="K", wtwist=90), l=sp(hand="K", wtwist=90))),
                   (0.5, pose(r=sp(hand="K", wtwist=90, abd=22), l=sp(hand="K", wtwist=90, abd=8))),
                   (0.7, pose(r=sp(hand="K", wtwist=90, abd=8), l=sp(hand="K", wtwist=90, abd=22))), (1.0, R0)]
    S["INFORMATION"] = move(dict(TEMPLE, hand="O"), sp(hand="open", wtwist=-90),
                            la=dict(TEMPLE, hand="O"), lb=sp(hand="open", wtwist=-90))
    S["RESULT"] = move(sp(hand="flat", wtwist=180, elbow=130), dict(palm_up, wtwist=-90, abd=12), la=palm_up)

    # Frequent everyday concepts (third batch)
    S["HAVE"] = tap(dict(CHEST, hand="bent", wtwist=60, abd=6), l=dict(CHEST, hand="bent", wtwist=60, abd=6),
                    up=dict(CHEST, hand="bent", wtwist=60, abd=6, elbow=100))
    S["LIKE"] = move(dict(CHEST, hand="open", wtwist=60), sp(hand="F", wtwist=60, elbow=100))
    S["THING"] = [(0, R0), (0.3, pose(r=sp(hand="bent", wtwist=-90, abd=8))), (0.5, pose(r=sp(hand="bent", wtwist=-90, abd=20))),
                  (0.7, pose(r=sp(hand="bent", wtwist=-90, abd=30))), (0.95, R0)]
    S["USE"] = [(0, R0), (0.3, pose(r=sp(hand="U", wtwist=90, abd=12))), (0.5, pose(r=sp(hand="U", wtwist=90, abd=20, elbow=120))),
                (0.7, pose(r=sp(hand="U", wtwist=90, abd=12))), (0.95, R0)]
    S["SAME"] = move(sp(hand="point", abd=20, wtwist=-90), sp(hand="point", abd=4, wtwist=-90),
                     la=sp(hand="point", abd=20, wtwist=-90), lb=sp(hand="point", abd=4, wtwist=-90))
    S["DIFFERENT"] = move(sp(hand="point", abd=4, wtwist=-90), sp(hand="point", abd=30, wtwist=-90),
                          la=sp(hand="point", abd=4, wtwist=-90), lb=sp(hand="point", abd=30, wtwist=-90))
    S["FIND"] = move(sp(hand="open", wtwist=-90, elbow=90), sp(hand="F", wtwist=-90, elbow=125), la=palm_up)
    S["KEEP"] = tap(sp(hand="V", wtwist=0, abd=6), l=sp(hand="V", wtwist=180, abd=6))
    S["BAD"] = move(dict(CHIN, hand="flat"), sp(hand="flat", wtwist=-90, elbow=80))
    S["LIVE"] = move(dict(CHEST, hand="L", elbow=100, abd=8), dict(CHEST, hand="L", elbow=125, abd=8),
                     la=dict(CHEST, hand="L", elbow=100, abd=8), lb=dict(CHEST, hand="L", elbow=125, abd=8))
    S["PART"] = move(dict(CHEST, hand="flat", wtwist=90, abd=4), dict(CHEST, hand="flat", wtwist=90, abd=20), la=palm_up)
    S["NUMBER"] = tap(sp(hand="O", wtwist=180, abd=4), l=sp(hand="O", wtwist=0, abd=4),
                      up=sp(hand="O", wtwist=0, abd=4))
    S["MAN"] = tap(dict(TEMPLE, hand="flat", wtwist=90), up=dict(CHEST, hand="flat", wtwist=90))
    S["WOMAN"] = move(dict(CHIN, abd=18, hand="A"), dict(CHEST, hand="open"))
    S["HOME"] = tap(dict(CHIN, hand="O"), up=dict(CHIN, hand="O", abd=18))
    S["FOOD"] = tap(dict(CHIN, hand="O", elbow=150))
    S["BUY"] = move(dict(CHEST, hand="O", wtwist=180), sp(hand="O", wtwist=90, flex=35, elbow=85), la=palm_up)
    S["TRY"] = move(sp(hand="S", wtwist=0, abd=10), sp(hand="S", wtwist=0, abd=10, flex=35, elbow=95),
                    la=sp(hand="S", wtwist=0, abd=10), lb=sp(hand="S", wtwist=0, abd=10, flex=35, elbow=95))
    S["FRIEND"] = tap(sp(hand="X", wtwist=180, abd=6), l=sp(hand="X", wtwist=0, abd=6),
                      up=sp(hand="X", wtwist=0, abd=6))
    S["REMEMBER"] = move(dict(TEMPLE, hand="A"), sp(hand="A", wtwist=90, elbow=110), lb=sp(hand="A", wtwist=90, elbow=105))
    S["FORGET"] = move(dict(TEMPLE, hand="open"), dict(TEMPLE, hand="A", abd=40))
    S["ONLY"] = [(0, R0), (0.3, pose(r=sp(hand="point", wtwist=180))), (0.55, pose(r=sp(hand="point", wtwist=90))), (0.9, R0)]
    S["RULE"] = tap(dict(CHEST, hand="K", wtwist=180), l=dict(palm_up, wtwist=0))
    S["SAFE"] = move(sp(hand="S", abd=4, wtwist=0), dict(CHEST, hand="S", abd=20, wtwist=90),
                     la=sp(hand="S", abd=4, wtwist=0), lb=dict(CHEST, hand="S", abd=20, wtwist=90))
    S["CAR"] = [(0, R0), (0.3, pose(r=sp(hand="S", abd=10, elbow=115), l=sp(hand="S", abd=10, elbow=105))),
                (0.55, pose(r=sp(hand="S", abd=10, elbow=105), l=sp(hand="S", abd=10, elbow=115))),
                (0.8, pose(r=sp(hand="S", abd=10, elbow=115), l=sp(hand="S", abd=10, elbow=105))), (1.05, R0)]
    S["WALK"] = [(0, R0), (0.3, pose(r=sp(hand="flat", wtwist=0, elbow=100), l=sp(hand="flat", wtwist=0, elbow=115))),
                 (0.55, pose(r=sp(hand="flat", wtwist=0, elbow=115), l=sp(hand="flat", wtwist=0, elbow=100))),
                 (0.8, pose(r=sp(hand="flat", wtwist=0, elbow=100), l=sp(hand="flat", wtwist=0, elbow=115))), (1.05, R0)]
    S["LONG"] = move(dict(CHEST, hand="point", abd=0), sp(hand="point", abd=30, elbow=80), la=dict(palm_up, wtwist=0))
    S["HALF"] = tap(sp(hand="flat", wtwist=90, abd=6), l=dict(palm_up, wtwist=0))
    S["FREE"] = move(dict(CHEST, hand="F", abd=4, wtwist=180), sp(hand="F", abd=30, wtwist=90),
                     la=dict(CHEST, hand="F", abd=4, wtwist=180), lb=sp(hand="F", abd=30, wtwist=90))
    S["GET"] = move(sp(hand="claw", wtwist=-90, flex=35, elbow=90), dict(CHEST, hand="S", wtwist=-90))
    S["FEEL"] = tap(dict(CHEST, hand="K", wtwist=60), up=dict(CHEST, hand="K", wtwist=60, abd=16))
    S["TRUE"] = move(dict(CHIN, hand="point", wtwist=90), sp(hand="point", wtwist=90, elbow=110))

    # Numbers 0-10: one hand up to 5, then a full left hand plus the right hand.
    num_hand = {0: "O", 1: "point", 2: "V", 3: "3", 4: "B", 5: "open"}
    five = sp(hand="open", wtwist=90, abd=20)
    for n in range(11):
        if n <= 5:
            held = pose(r=sp(hand=num_hand[n], wtwist=90))
        elif n < 10:
            held = pose(r=sp(hand=num_hand[n - 5], wtwist=90), l=five)
        else:
            held = pose(r=sp(hand="open", wtwist=90), l=five)
        S["NUM-%d" % n] = [(0, held), (0.4, held)]

    # One-handed manual alphabet, held in signing space. Static approximations.
    for ch in "ABCDEFGHIJKLMNOPQRSTUVWXYZ":
        hs = {"J": "I", "Z": "point", "P": "K", "Q": "Q", "G": "G"}.get(ch, ch)
        extra = {}
        if ch in "GHPQ":
            extra = dict(wtwist=90)
        if ch in "PQ":
            extra["wflex"] = 50
        held = pose(r=sp(hand=hs, **extra))
        S["FS_" + ch] = [(0, held), (0.32, held)]
    return S


def add_clips(b, clips):
    names = {n["name"]: i for i, n in enumerate(b.nodes)}
    for clip, keys in clips.items():
        times = np.array([k[0] for k in keys], np.float32)
        t_acc = b._acc(times, 5126, "SCALAR", minmax=True)
        samplers, channels = [], []
        for joint in keys[0][1]:
            vals = []
            prev = None
            for _, p in keys:
                q = p[joint] / np.linalg.norm(p[joint])
                if prev is not None and np.dot(q, prev) < 0:
                    q = -q
                vals.append(q)
                prev = q
            v_acc = b._acc(np.array(vals, np.float32), 5126, "VEC4")
            samplers.append({"input": t_acc, "output": v_acc, "interpolation": "LINEAR"})
            channels.append({"sampler": len(samplers) - 1, "target": {"node": names[joint], "path": "rotation"}})
        b.anims.append({"name": clip, "samplers": samplers, "channels": channels})


def main():
    out = sys.argv[1] if len(sys.argv) > 1 else "app/src/main/assets/models/interpreter.glb"
    b = Builder()
    root = build_body(b)
    add_clips(b, signs())
    b.write(out, [root])
    print(f"wrote {out}: {len(b.anims)} clips, {len(b.nodes)} nodes, {len(b.bin) // 1024} KB")


if __name__ == "__main__":
    main()

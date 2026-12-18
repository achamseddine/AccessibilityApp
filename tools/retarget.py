#!/usr/bin/env python3
"""Puts the sign clips onto a realistic rigged character (Mixamo-style skeleton).

The poses are written once, for the simple rig in make_interpreter.py (arms hanging
down, palms forward). This script converts each pose into rotations for the
character's own bones and writes a new .glb with the character's mesh, skin and
textures plus the sign clips. Any character with a Mixamo skeleton works
(bones named mixamorig:RightArm, mixamorig:RightHandIndex1, ...).

Usage:
  python3 tools/retarget.py character.glb app/src/main/assets/models/interpreter.glb

The clip names follow the app's contract (see make_interpreter.py). The gestures
are placeholders, not verified International Sign.
"""
import json
import struct
import sys

import numpy as np

import make_interpreter as M

# ------------------------------------------------------------ quaternion helpers (x, y, z, w)


def qinv(q):
    return np.array([-q[0], -q[1], -q[2], q[3]])


def qrot(q, v):
    u = np.array(q[:3])
    w = q[3]
    return 2 * np.dot(u, v) * u + (w * w - np.dot(u, u)) * np.array(v) + 2 * w * np.cross(u, v)


def mat_to_q(m):
    t = np.trace(m)
    if t > 0:
        s = np.sqrt(t + 1) * 2
        return np.array([(m[2, 1] - m[1, 2]) / s, (m[0, 2] - m[2, 0]) / s, (m[1, 0] - m[0, 1]) / s, 0.25 * s])
    i = int(np.argmax([m[0, 0], m[1, 1], m[2, 2]]))
    j, k = (i + 1) % 3, (i + 2) % 3
    s = np.sqrt(1 + m[i, i] - m[j, j] - m[k, k]) * 2
    q = np.zeros(4)
    q[i] = 0.25 * s
    q[j] = (m[j, i] + m[i, j]) / s
    q[k] = (m[k, i] + m[i, k]) / s
    q[3] = (m[k, j] - m[j, k]) / s
    return q


def frame(dirv, palm):
    x = dirv / np.linalg.norm(dirv)
    y = palm - np.dot(palm, x) * x
    y /= np.linalg.norm(y)
    return np.column_stack([x, y, np.cross(x, y)])

# ------------------------------------------------------------ glb io


def read_glb(path):
    d = open(path, "rb").read()
    jl = struct.unpack("<I", d[12:16])[0]
    g = json.loads(d[20:20 + jl])
    off = 20 + jl
    bl = struct.unpack("<I", d[off:off + 4])[0]
    return g, bytearray(d[off + 8:off + 8 + bl])


def write_glb(path, g, bin_):
    while len(bin_) % 4:
        bin_.append(0)
    g["buffers"][0]["byteLength"] = len(bin_)
    js = json.dumps(g, separators=(",", ":")).encode()
    js += b" " * ((4 - len(js) % 4) % 4)
    with open(path, "wb") as f:
        f.write(struct.pack("<III", 0x46546C67, 2, 12 + 8 + len(js) + 8 + len(bin_)))
        f.write(struct.pack("<II", len(js), 0x4E4F534A) + js)
        f.write(struct.pack("<II", len(bin_), 0x004E4942) + bytes(bin_))


def strip_animations(g, bin_):
    """Drops the character's own clips and repacks the binary without their data."""
    anim_acc = {s[k] for a in g.get("animations", []) for s in a["samplers"] for k in ("input", "output")}
    g["animations"] = []
    used_acc = [i for i in range(len(g["accessors"])) if i not in anim_acc]
    acc_map = {old: new for new, old in enumerate(used_acc)}
    used_views = sorted({g["accessors"][i]["bufferView"] for i in used_acc if "bufferView" in g["accessors"][i]}
                        | {im["bufferView"] for im in g.get("images", []) if "bufferView" in im})
    view_map, new_bin, views = {}, bytearray(), []
    for old in used_views:
        v = dict(g["bufferViews"][old])
        start = v.get("byteOffset", 0)
        chunk = bin_[start:start + v["byteLength"]]
        while len(new_bin) % 4:
            new_bin.append(0)
        v["byteOffset"] = len(new_bin)
        new_bin += chunk
        view_map[old] = len(views)
        views.append(v)
    accessors = []
    for i in used_acc:
        a = dict(g["accessors"][i])
        if "bufferView" in a:
            a["bufferView"] = view_map[a["bufferView"]]
        accessors.append(a)
    g["accessors"], g["bufferViews"] = accessors, views
    for im in g.get("images", []):
        if "bufferView" in im:
            im["bufferView"] = view_map[im["bufferView"]]

    def remap(obj):
        if isinstance(obj, dict):
            for k, v in obj.items():
                if k in ("indices", "inverseBindMatrices") and isinstance(v, int):
                    obj[k] = acc_map[v]
                elif k in ("attributes",):
                    for a in v:
                        v[a] = acc_map[v[a]]
                elif k == "targets":
                    for t in v:
                        for a in t:
                            t[a] = acc_map[t[a]]
                else:
                    remap(v)
        elif isinstance(obj, list):
            for x in obj:
                remap(x)
    remap(g.get("meshes", []))
    remap(g.get("skins", []))
    return new_bin


def add_accessor(g, bin_, arr, typ, minmax=False):
    while len(bin_) % 4:
        bin_.append(0)
    off = len(bin_)
    bin_ += arr.astype(np.float32).tobytes()
    g["bufferViews"].append({"buffer": 0, "byteOffset": off, "byteLength": arr.nbytes})
    a = {"bufferView": len(g["bufferViews"]) - 1, "componentType": 5126, "count": len(arr), "type": typ}
    if minmax:
        a["min"], a["max"] = [float(arr.min())], [float(arr.max())]
    g["accessors"].append(a)
    return len(g["accessors"]) - 1

# ------------------------------------------------------------ the character's rest pose


class Rig:
    def __init__(self, g):
        self.g = g
        self.nodes = g["nodes"]
        self.by_name = {n.get("name"): i for i, n in enumerate(self.nodes)}
        self.parent = {}
        for i, n in enumerate(self.nodes):
            for c in n.get("children", []):
                self.parent[c] = i
        self.rest_local = [np.array(n.get("rotation", [0, 0, 0, 1]), float) for n in self.nodes]
        self.world_rot, self.world_pos = {}, {}
        for i in range(len(self.nodes)):
            self._world(i)

    def _world(self, i):
        if i in self.world_rot:
            return self.world_rot[i], self.world_pos[i]
        n = self.nodes[i]
        t = np.array(n.get("translation", [0, 0, 0]), float)
        s = np.array(n.get("scale", [1, 1, 1]), float)
        r = self.rest_local[i]
        if i in self.parent:
            pr, pp = self._world(self.parent[i])
            ps = self._scale(self.parent[i])
            pos = pp + qrot(pr, t * ps)
            rot = M.qmul(pr, r)
        else:
            pos, rot = t, r
        self.world_rot[i], self.world_pos[i] = rot, pos
        return rot, pos

    def _scale(self, i):
        s = np.array(self.nodes[i].get("scale", [1, 1, 1]), float)
        return s * (self._scale(self.parent[i]) if i in self.parent else 1)

    def idx(self, name):
        return self.by_name["mixamorig:" + name]

    def pos(self, name):
        return self.world_pos[self.idx(name)]

    def rot(self, name):
        return self.world_rot[self.idx(name)]

# ------------------------------------------------------------ mapping


FINGERS = M.FINGERS
SIDE_NAME = {"R": "Right", "L": "Left"}


def side_alignment(rig, side):
    """World rotation that turns the character's rest arm into the simple rig's
    rest posture: arm hanging down, palm facing forward."""
    sn = SIDE_NAME[side]
    arm = rig.pos(sn + "ForeArm") - rig.pos(sn + "Arm")
    v1 = rig.pos(sn + "HandIndex1") - rig.pos(sn + "Hand")
    v2 = rig.pos(sn + "HandPinky1") - rig.pos(sn + "HandIndex1")
    palm = np.cross(v1, v2) if side == "R" else np.cross(v2, v1)
    src = frame(arm, palm)
    dst = frame(np.array([0, -1.0, 0]), np.array([0, 0, 1.0]))
    return mat_to_q(dst @ src.T)


def my_world(pose):
    """World rotation of each simple-rig joint for one pose."""
    w = {"Head": pose["Head"]}
    for side in ("R", "L"):
        s = 1 if side == "R" else -1
        sh = pose["Shoulder_" + side]
        el = M.qmul(sh, pose["Elbow_" + side])
        wr = M.qmul(el, pose["Wrist_" + side])
        w["Arm_" + side], w["ForeArm_" + side], w["Hand_" + side] = sh, el, wr
        for f in FINGERS:
            f1 = M.qmul(wr, pose[f"{f}1_{side}"])
            f2 = M.qmul(f1, pose[f"{f}2_{side}"])
            w[f"{f}1_{side}"], w[f"{f}2_{side}"] = f1, f2
            w[f"{f}3_{side}"] = M.qmul(f2, pose[f"{f}2_{side}"])
        # The simple rig's thumb rest leans outward; use the change from a relaxed thumb.
        t0 = M.qmul(M.qz(s * (35 - 75 * 0.3)), M.qx(-45 * 0.3))
        t1 = M.qmul(wr, M.qmul(pose["Thumb1_" + side], qinv(t0)))
        t2 = M.qmul(t1, M.qmul(pose["Thumb2_" + side], qinv(M.qx(-55 * 0.3))))
        w["Thumb1_" + side], w["Thumb2_" + side] = t1, t2
        w["Thumb3_" + side] = M.qmul(t2, M.qmul(pose["Thumb2_" + side], qinv(M.qx(-55 * 0.3))))
    return w


def bone_map():
    m = {"Head": "Head"}
    for side in ("R", "L"):
        sn = SIDE_NAME[side]
        m[f"{sn}Arm"] = "Arm_" + side
        m[f"{sn}ForeArm"] = "ForeArm_" + side
        m[f"{sn}Hand"] = "Hand_" + side
        for f in FINGERS:
            for k in (1, 2, 3):
                m[f"{sn}Hand{f}{k}"] = f"{f}{k}_{side}"
        for k in (1, 2, 3):
            m[f"{sn}HandThumb{k}"] = f"Thumb{k}_{side}"
    return m


def retarget(rig, pose, align):
    mine = my_world(pose)
    bmap = bone_map()
    target_world = {}

    def world(i):
        if i in target_world:
            return target_world[i]
        name = (rig.nodes[i].get("name") or "").replace("mixamorig:", "")
        if name in bmap:
            side = "R" if name.startswith("Right") else "L" if name.startswith("Left") else None
            a = align[side] if side else np.array([0, 0, 0, 1.0])
            ref = M.qmul(a, rig.world_rot[i])
            w = M.qmul(mine[bmap[name]], ref)
        elif i in rig.parent:
            w = M.qmul(world(rig.parent[i]), rig.rest_local[i])
        else:
            w = rig.rest_local[i]
        target_world[i] = w
        return w

    local = {}
    for name in bmap:
        i = rig.idx(name)
        local[i] = M.qmul(qinv(world(rig.parent[i])), world(i))
    return local


def main():
    src, out = sys.argv[1], sys.argv[2]
    g, bin_ = read_glb(src)
    bin_ = strip_animations(g, bin_)
    rig = Rig(g)
    align = {"R": side_alignment(rig, "R"), "L": side_alignment(rig, "L")}
    for clip, keys in M.signs().items():
        times = np.array([k[0] for k in keys], np.float32)
        t_acc = add_accessor(g, bin_, times, "SCALAR", True)
        per_bone = {}
        for _, pose in keys:
            for i, q in retarget(rig, pose, align).items():
                q = q / np.linalg.norm(q)
                prev = per_bone.setdefault(i, [])
                if prev and np.dot(prev[-1], q) < 0:
                    q = -q
                prev.append(q)
        samplers, channels = [], []
        for i, qs in per_bone.items():
            v = add_accessor(g, bin_, np.array(qs), "VEC4")
            samplers.append({"input": t_acc, "output": v, "interpolation": "LINEAR"})
            channels.append({"sampler": len(samplers) - 1, "target": {"node": i, "path": "rotation"}})
        g["animations"].append({"name": clip, "samplers": samplers, "channels": channels})
    g["asset"]["generator"] = "signview retarget.py"
    write_glb(out, g, bin_)
    print(f"wrote {out}: {len(g['animations'])} clips, {len(bin_) // 1024} KB")


if __name__ == "__main__":
    main()

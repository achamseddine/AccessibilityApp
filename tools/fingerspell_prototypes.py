"""Builds app/src/main/assets/fingerspell/prototypes.json, the letter shapes used by
the camera fingerspelling reader (FingerspellClassifier.kt).

Input: a CSV of MediaPipe hand landmarks, one row per photo: x_0,y_0,z_0 ... x_20,y_20,z_20,label
(for example the landmark export of the public "ASL Alphabet" photo set). Only per-letter
medians and spreads of 30 hand measurements are kept, no photos or landmark rows.

    python3 tools/fingerspell_prototypes.py landmarks.csv

The hand is in "canonical" form: as a right hand seen by the camera (thumb on the right of
the image). The app mirrors left hands into this form. Feature code must match the Kotlin port;
the unit test checks this with app/src/test/resources/fingerspell_check.json.
"""
import csv, json, sys
import numpy as np

FINGERS = [(5, 6, 7, 8), (9, 10, 11, 12), (13, 14, 15, 16), (17, 18, 19, 20)]
LETTERS = list("ABCDEFGHIJKLMNOPQRSTUVWXYZ")


def frame(P):
    """Hand frame: wrist at 0, wrist->middle knuckle pointing up, palm length = 1."""
    a = P[:, 9, :2] - P[:, 0, :2]
    s = np.linalg.norm(a, axis=1)
    th = np.degrees(np.arctan2(a[:, 0], -a[:, 1]))  # 0 = fingers up, 90 = right, 180 = down
    c, si = np.cos(np.radians(th)), np.sin(np.radians(th))
    Q = P - P[:, :1]
    x = Q[..., 0] * c[:, None] + Q[..., 1] * si[:, None]
    up = Q[..., 0] * si[:, None] - Q[..., 1] * c[:, None]
    return np.stack([x, up, Q[..., 2]], -1) / s[:, None, None], th


def features(P):
    H, th = frame(P)
    d = lambda i, j: np.linalg.norm(H[:, i] - H[:, j], axis=1)
    out = {}
    for k, (a, b, c, t) in enumerate(FINGERS):
        out[f"str{k}"] = d(a, t) / (d(a, b) + d(b, c) + d(c, t))   # 1 = straight finger
        out[f"up{k}"] = H[:, t, 1] - H[:, a, 1]                     # tip above the knuckle
        out[f"pipup{k}"] = H[:, b, 1] - H[:, a, 1]
    out["tx"], out["ty"], out["tz"] = H[:, 4, 0], H[:, 4, 1], H[:, 4, 2]  # thumb tip
    for j in [5, 6, 8, 10, 12, 14, 16, 18, 20]:
        out[f"t4_{j}"] = d(4, j)                                    # thumb tip to other points
    out["i8_12"] = d(8, 12)
    out["ix_mx"] = H[:, 8, 0] - H[:, 12, 0]                         # index/middle crossed or spread
    out["th"] = th / 60.0                                           # where the hand points
    out["thstr"] = d(2, 4) / (d(2, 3) + d(3, 4))
    out["ix"], out["iy"] = H[:, 8, 0], H[:, 8, 1]
    return out


def matrix(P):
    f = features(P)
    return np.stack(list(f.values()), 1), list(f)


def palm_frames(P):
    """Per photo: rotation from the palm frame (x toward the index finger, y toward the
    fingers, z out of the palm) to the viewer's frame (x right, y up, z toward the viewer)."""
    V = P * np.array([1.0, -1.0, -1.0])  # MediaPipe: y down, smaller z = nearer the camera
    up = V[:, 9] - V[:, 0]
    up /= np.linalg.norm(up, axis=1)[:, None]
    across = V[:, 5] - V[:, 17]
    across -= (across * up).sum(1)[:, None] * up
    across /= np.linalg.norm(across, axis=1)[:, None]
    return V, np.stack([across, up, np.cross(across, up)], -1)


def hand_shapes(X, y):
    """tools/fingerspell_hands.json: for each letter the typical 21 points in the palm frame,
    and how the palm is held. retarget.py poses the 3D character's alphabet from it."""
    V, R = palm_frames(X)
    L = np.einsum("nji,nkj->nki", R, V - V[:, :1])
    L /= np.linalg.norm(L[:, 9], axis=1)[:, None, None]
    out = {}
    for letter in LETTERS:
        m = y == letter
        M = np.median(R[m], 0)
        u, _, vt = np.linalg.svd(M)
        rot = u @ vt
        out[letter] = {"points": np.median(L[m], 0).round(4).tolist(), "palm": rot.round(4).tolist()}
    json.dump(out, open("tools/fingerspell_hands.json", "w"), indent=0)


def main(path):
    rows = list(csv.reader(open(path)))[1:]
    rows = [r for r in rows if r[63] in LETTERS]
    X = np.array([[float(v) for v in r[:63]] for r in rows]).reshape(-1, 21, 3)
    y = np.array([r[63] for r in rows])
    A, keys = matrix(X)

    def fit(ix):
        C = np.array([np.median(A[ix][y[ix] == l], 0) for l in LETTERS])
        S0 = np.array([np.median(np.abs(A[ix][y[ix] == l] - C[i]), 0) for i, l in enumerate(LETTERS)]) + 0.03
        return C, np.sqrt(S0 * np.median(S0, 0)[None])

    idx = np.random.default_rng(0).permutation(len(y))
    tr, te = idx[: len(y) // 2], idx[len(y) // 2:]
    C, S = fit(tr)
    dd = np.sqrt((((A[te][:, None] - C[None]) / S[None]) ** 2).mean(-1))
    p = np.array(LETTERS)[dd.argmin(1)]
    print("held-out accuracy per frame: %.3f" % (p == y[te]).mean())

    C, S = fit(np.arange(len(y)))
    json.dump({"features": keys, "letters": LETTERS, "center": C.round(4).tolist(),
               "scale": S.round(4).tolist(), "rejectAbove": 2.5},
              open("app/src/main/assets/fingerspell/prototypes.json", "w"))

    hand_shapes(X, y)

    # Made-up hands to check that the Kotlin port computes the same numbers.
    T = np.random.default_rng(1).uniform(0, 1, (4, 21, 3))
    T[:, :, 2] *= 0.1
    TA, _ = matrix(T)
    json.dump({"landmarks": T.round(6).tolist(), "features": TA.round(6).tolist()},
              open("app/src/test/resources/fingerspell_check.json", "w"))


if __name__ == "__main__":
    main(sys.argv[1])

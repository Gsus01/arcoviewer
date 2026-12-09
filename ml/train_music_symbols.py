"""
Train a compact, high-accuracy on-device CNN for handwritten musical symbol recognition
and export to float16 TFLite (LiteRT 2.3.2 compatible) + labels metadata.

Designed to run on Google Colab GPU via `colab exec -s <session> -f ml/train_music_symbols.py`.
Rasterization matches Android's `StrokeRasterizer.kt` identically (64x64 grayscale,
aspect-preserving 48x48 content box centered at (32, 32), white strokes on black).
"""

import json
import math
import os
import random
import subprocess
from pathlib import Path

import cv2
import numpy as np
import tensorflow as tf
from tensorflow import keras
from tensorflow.keras import layers

SEED = 42
random.seed(SEED)
np.random.seed(SEED)
tf.random.set_seed(SEED)

IMG_SIZE = 64
TARGET_SPAN = 48.0

CLASSES = [
    "down_bow",        # 0
    "up_bow",          # 1
    "breath_mark",     # 2
    "finger_0",        # 3
    "finger_1",        # 4
    "finger_2",        # 5
    "finger_3",        # 6
    "finger_4",        # 7
    "finger_5",        # 8
    "dyn_p",           # 9
    "dyn_pp",          # 10
    "dyn_mp",          # 11
    "dyn_mf",          # 12
    "dyn_f",           # 13
    "dyn_ff",          # 14
    "dyn_sfz",         # 15
    "crescendo",       # 16
    "diminuendo",      # 17
    "sharp",           # 18
    "flat",            # 19
    "natural",         # 20
    "fermata",         # 21
    "accent",          # 22
    "other_freehand",  # 23
]
CLASS_TO_IDX = {c: i for i, c in enumerate(CLASSES)}


# ---------------------------------------------------------------------------
# Rasterization (must mirror StrokeRasterizer.kt)
# ---------------------------------------------------------------------------

def jitter_strokes(strokes, rot_deg=8.0, shear_x=0.14, scale_x_range=(0.88, 1.14), wobble=0.018):
    """Apply realistic human stylus variation (rotation, italic slant, slight tremor)."""
    angle = math.radians(random.uniform(-rot_deg, rot_deg))
    ca, sa = math.cos(angle), math.sin(angle)
    sh = random.uniform(-shear_x, shear_x)
    sx = random.uniform(*scale_x_range)

    all_pts = [pt for st in strokes for pt in st]
    if not all_pts:
        return strokes
    xs = [p[0] for p in all_pts]
    ys = [p[1] for p in all_pts]
    cx = 0.5 * (min(xs) + max(xs))
    cy = 0.5 * (min(ys) + max(ys))
    span = max(max(xs) - min(xs), max(ys) - min(ys), 1e-3)

    out = []
    for st in strokes:
        new_st = []
        phase = random.uniform(0, 6.28)
        for i, (x, y) in enumerate(st):
            dx = (x - cx) * sx
            dy = y - cy
            # Italic shear
            dx = dx - sh * dy
            # Rotate
            rx = dx * ca - dy * sa
            ry = dx * sa + dy * ca
            # Smooth hand tremor
            t = i / max(len(st) - 1, 1)
            rx += span * wobble * math.sin(t * 5.0 + phase)
            ry += span * wobble * math.cos(t * 4.3 + phase)
            new_st.append((rx, ry))
        out.append(new_st)
    return out


def rasterize_strokes(strokes, thickness=None, span=None, jitter_shift=2.5):
    """Render strokes into a 64x64 float32 image in [0, 1] matching Android StrokeRasterizer."""
    all_pts = [pt for st in strokes for pt in st]
    img = np.zeros((IMG_SIZE, IMG_SIZE), dtype=np.uint8)
    if not all_pts:
        return img.astype(np.float32)

    xs = [p[0] for p in all_pts]
    ys = [p[1] for p in all_pts]
    min_x, max_x = min(xs), max(xs)
    min_y, max_y = min(ys), max(ys)
    w = max(max_x - min_x, 1e-3)
    h = max(max_y - min_y, 1e-3)
    cx = 0.5 * (min_x + max_x)
    cy = 0.5 * (min_y + max_y)

    target_span = span if span is not None else random.uniform(41.0, 51.0)
    scale = target_span / max(w, h)
    shift_x = random.uniform(-jitter_shift, jitter_shift) if jitter_shift > 0 else 0.0
    shift_y = random.uniform(-jitter_shift, jitter_shift) if jitter_shift > 0 else 0.0

    # Supersample 2x for crisp anti-aliased strokes matching Android Paint(ANTI_ALIAS_FLAG).
    hi = np.zeros((IMG_SIZE * 2, IMG_SIZE * 2), dtype=np.uint8)
    thick_px = int(round((thickness if thickness is not None else random.uniform(2.0, 3.6)) * 2.0))
    thick_px = max(2, thick_px)

    for st in strokes:
        if not st:
            continue
        pts = np.array(
            [
                [
                    int(round(((x - cx) * scale + 32.0 + shift_x) * 2.0)),
                    int(round(((y - cy) * scale + 32.0 + shift_y) * 2.0)),
                ]
                for (x, y) in st
            ],
            dtype=np.int32,
        )
        if len(pts) == 1:
            cv2.circle(hi, tuple(pts[0]), max(2, thick_px // 2), 255, -1, lineType=cv2.LINE_AA)
        else:
            cv2.polylines(hi, [pts], isClosed=False, color=255, thickness=thick_px, lineType=cv2.LINE_AA)
            cv2.circle(hi, tuple(pts[0]), thick_px // 2, 255, -1, lineType=cv2.LINE_AA)
            cv2.circle(hi, tuple(pts[-1]), thick_px // 2, 255, -1, lineType=cv2.LINE_AA)

    img = cv2.resize(hi, (IMG_SIZE, IMG_SIZE), interpolation=cv2.INTER_AREA)
    return img.astype(np.float32) / 255.0


def thin_bitmap_to_stylus_width(crop_f32):
    """
    Convert a thick MNIST/EMNIST bitmap into thin stylus-width ink (~2.0-3.6px in 64x64)
    via iterative morphological skeletonization + controlled re-dilation so the CNN
    never learns a 'thick blob = MNIST, thin line = music symbol' shortcut.
    """
    bin_img = (crop_f32 > 0.35).astype(np.uint8) * 255
    # Fast Zhang-Suen-like morphological skeleton using OpenCV (zero extra deps)
    skel = np.zeros_like(bin_img)
    element = cv2.getStructuringElement(cv2.MORPH_CROSS, (3, 3))
    work = bin_img.copy()
    for _ in range(12):
        eroded = cv2.erode(work, element)
        opened = cv2.dilate(eroded, element)
        temp = cv2.subtract(work, opened)
        skel = cv2.bitwise_or(skel, temp)
        work = eroded
        if cv2.countNonZero(work) == 0:
            break

    # Re-stroke skeleton to match Android StrokeRasterizer (2.0..3.6px anti-aliased)
    k = random.choice([2, 3, 3])
    kernel = cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (k, k))
    stroked = cv2.dilate(skel, kernel, iterations=1).astype(np.float32) / 255.0
    stroked = cv2.GaussianBlur(stroked, (3, 3), 0.55)
    max_v = stroked.max()
    if max_v > 0.05:
        stroked = np.clip(stroked / max_v, 0.0, 1.0)
    return stroked


def normalize_bitmap_patch(gray_2d, target_span_range=(40.0, 50.0), rot_deg=9.0, shear_x=0.14):
    """Normalize a white-on-black handwritten bitmap (e.g. MNIST/EMNIST) into our 64x64 stylus format."""
    ys, xs = np.where(gray_2d > 30)
    if len(xs) == 0:
        return np.zeros((IMG_SIZE, IMG_SIZE), dtype=np.float32)
    crop = gray_2d[ys.min():ys.max() + 1, xs.min():xs.max() + 1].astype(np.float32) / 255.0
    h, w = crop.shape
    span = random.uniform(*target_span_range)
    scale = span / max(w, h)
    nw = max(4, int(round(w * scale)))
    nh = max(4, int(round(h * scale)))
    resized = cv2.resize(crop, (nw, nh), interpolation=cv2.INTER_AREA)

    # 80% of the time convert thick MNIST/EMNIST glyphs to exact thin stylus width!
    if random.random() < 0.80:
        resized = thin_bitmap_to_stylus_width(resized)
    else:
        resized = cv2.erode(resized, np.ones((2, 2), np.uint8), iterations=1)

    canvas = np.zeros((IMG_SIZE, IMG_SIZE), dtype=np.float32)
    ox = (IMG_SIZE - nw) // 2 + random.randint(-2, 2)
    oy = (IMG_SIZE - nh) // 2 + random.randint(-2, 2)
    x0, y0 = max(0, ox), max(0, oy)
    x1, y1 = min(IMG_SIZE, ox + nw), min(IMG_SIZE, oy + nh)
    sx0, sy0 = x0 - ox, y0 - oy
    canvas[y0:y1, x0:x1] = resized[sy0:sy0 + (y1 - y0), sx0:sx0 + (x1 - x0)]

    # Slight affine rotation + shear
    ang = random.uniform(-rot_deg, rot_deg)
    sh = random.uniform(-shear_x, shear_x)
    M_rot = cv2.getRotationMatrix2D((32.0, 32.0), ang, 1.0)
    M_sh = np.array([[1.0, sh, -32.0 * sh], [0.0, 1.0, 0.0]], dtype=np.float32)
    canvas = cv2.warpAffine(canvas, M_rot, (IMG_SIZE, IMG_SIZE), flags=cv2.INTER_LINEAR)
    canvas = cv2.warpAffine(canvas, M_sh, (IMG_SIZE, IMG_SIZE), flags=cv2.INTER_LINEAR)
    return np.clip(canvas, 0.0, 1.0)


def compose_bitmaps_horizontal(crops, overlap_range=(-0.18, 0.08)):
    """Stitch 2-3 real handwritten character crops (e.g. 'm'+'f', 'p'+'p', 's'+'f'+'z') into one 64x64 image."""
    normalized = []
    for raw in crops:
        ys, xs = np.where(raw > 30)
        if len(xs) == 0:
            continue
        c = raw[ys.min():ys.max() + 1, xs.min():xs.max() + 1].astype(np.float32) / 255.0
        # Keep natural height proportion with slight jitter
        th = random.uniform(26.0, 34.0)
        sc = th / max(c.shape[0], 1)
        nw = max(3, int(round(c.shape[1] * sc)))
        nh = max(3, int(round(c.shape[0] * sc)))
        normalized.append(cv2.resize(c, (nw, nh), interpolation=cv2.INTER_AREA))

    if not normalized:
        return np.zeros((IMG_SIZE, IMG_SIZE), dtype=np.float32)

    board = np.zeros((96, 160), dtype=np.float32)
    cur_x = 12
    base_y = 48
    for idx, ch in enumerate(normalized):
        h, w = ch.shape
        y_off = base_y - h // 2 + random.randint(-4, 4)
        y0 = max(0, y_off)
        y1 = min(96, y_off + h)
        x0 = max(0, cur_x)
        x1 = min(160, cur_x + w)
        if x1 > x0 and y1 > y0:
            board[y0:y1, x0:x1] = np.maximum(board[y0:y1, x0:x1], ch[y0 - y_off:y1 - y_off, x0 - cur_x:x1 - cur_x])
        gap = int(round(w * random.uniform(*overlap_range)))
        cur_x += max(4, w + gap)

    return normalize_bitmap_patch((board * 255.0).astype(np.uint8), target_span_range=(42.0, 52.0), rot_deg=7.0, shear_x=0.18)


# ---------------------------------------------------------------------------
# Procedural stroke helpers for musical symbols
# ---------------------------------------------------------------------------

def sample_line(p0, p1, n=12):
    return [(p0[0] + (p1[0] - p0[0]) * i / (n - 1), p0[1] + (p1[1] - p0[1]) * i / (n - 1)) for i in range(n)]


def sample_quad(p0, p1, p2, n=18):
    pts = []
    for i in range(n):
        t = i / (n - 1)
        mt = 1.0 - t
        x = mt * mt * p0[0] + 2 * mt * t * p1[0] + t * t * p2[0]
        y = mt * mt * p0[1] + 2 * mt * t * p1[1] + t * t * p2[1]
        pts.append((x, y))
    return pts


def sample_arc(cx, cy, rx, ry, a0, a1, n=22):
    return [(cx + rx * math.cos(a0 + (a1 - a0) * i / (n - 1)), cy + ry * math.sin(a0 + (a1 - a0) * i / (n - 1))) for i in range(n)]


def gen_down_bow():
    """Generate down-bow (∏): 1-stroke continuous, 3-stroke, or thick-top style."""
    w = random.uniform(0.75, 1.35)
    h = random.uniform(0.75, 1.25)
    hl = w * 0.5
    left_bottom = ( -hl + random.uniform(-0.08, 0.08), h )
    left_top = ( -hl + random.uniform(-0.06, 0.06), 0.0 )
    right_top = ( hl + random.uniform(-0.06, 0.06), random.uniform(-0.05, 0.05) )
    right_bottom = ( hl + random.uniform(-0.08, 0.08), h + random.uniform(-0.1, 0.1) )

    style = random.random()
    if style < 0.45:
        # 1 continuous stroke (either left->right or right->left)
        s = sample_line(left_bottom, left_top, 10) + sample_line(left_top, right_top, 10) + sample_line(right_top, right_bottom, 10)
        if random.random() < 0.5:
            s.reverse()
        strokes = [s]
    elif style < 0.80:
        # 3 strokes (top bar + two vertical legs, slight overshoot/gap)
        over = random.uniform(-0.06, 0.12)
        top = sample_line((-hl - over, 0.0), (hl + over, random.uniform(-0.05, 0.05)), 12)
        leg_l = sample_line((-hl, random.uniform(-0.05, 0.06)), left_bottom, 10)
        leg_r = sample_line((hl, random.uniform(-0.05, 0.06)), right_bottom, 10)
        strokes = [top, leg_l, leg_r]
    else:
        # Engraved-like thick top bar (double bar on top + two legs)
        bar_h = random.uniform(0.14, 0.28)
        top1 = sample_line((-hl, 0.0), (hl, 0.0), 10)
        top2 = sample_line((-hl, bar_h), (hl, bar_h), 10)
        mid = sample_line((-hl, bar_h * 0.5), (hl, bar_h * 0.5), 10)
        leg_l = sample_line((-hl, 0.0), left_bottom, 10)
        leg_r = sample_line((hl, 0.0), right_bottom, 10)
        strokes = [top1, top2, mid, leg_l, leg_r]
    return jitter_strokes(strokes, rot_deg=10.0, shear_x=0.14)


def gen_up_bow():
    """Generate up-bow (V): sharp or gently curved V, 1 or 2 strokes."""
    w = random.uniform(0.55, 1.25)
    h = random.uniform(0.85, 1.35)
    apex = (random.uniform(-0.1, 0.1), h)
    left_top = (-w * 0.5 + random.uniform(-0.08, 0.08), random.uniform(-0.08, 0.08))
    right_top = (w * 0.5 + random.uniform(-0.08, 0.08), random.uniform(-0.08, 0.08))
    c_l = ((left_top[0] + apex[0]) * 0.5 + random.uniform(-0.08, 0.08), (left_top[1] + apex[1]) * 0.5)
    c_r = ((right_top[0] + apex[0]) * 0.5 + random.uniform(-0.08, 0.08), (right_top[1] + apex[1]) * 0.5)
    if random.random() < 0.75:
        strokes = [sample_quad(left_top, c_l, apex, 12) + sample_quad(apex, c_r, right_top, 12)]
    else:
        strokes = [sample_quad(left_top, c_l, apex, 12), sample_quad(right_top, c_r, apex, 12)]
    return jitter_strokes(strokes, rot_deg=12.0, shear_x=0.18)


def gen_breath_mark():
    """Generate comma-like breath mark (,)."""
    if random.random() < 0.65:
        # Curved comma tail
        p0 = (random.uniform(0.0, 0.18), 0.0)
        p1 = (random.uniform(0.22, 0.42), random.uniform(0.35, 0.65))
        p2 = (random.uniform(-0.35, -0.05), 1.0)
        strokes = [sample_quad(p0, p1, p2, 16)]
        if random.random() < 0.45:
            # Small top bulb/dot
            strokes.append(sample_arc(p0[0], p0[1] + 0.05, 0.1, 0.1, 0, 2 * math.pi, 10))
    else:
        # Classic check-like tick comma
        p0 = (0.2, 0.0)
        p1 = (0.15, 0.45)
        p2 = (-0.25, 1.0)
        strokes = [sample_quad(p0, p1, p2, 16)]
    return jitter_strokes(strokes, rot_deg=14.0, shear_x=0.15)


def gen_fermata():
    """Generate fermata (𝄐): dome arc + center dot underneath."""
    w = random.uniform(1.1, 1.7)
    h = random.uniform(0.5, 0.85)
    arc = sample_arc(0.0, h, w * 0.5, h, math.pi + random.uniform(-0.15, 0.15), 2 * math.pi + random.uniform(-0.15, 0.15), 24)
    dot_x = random.uniform(-0.08, 0.08)
    dot_y = h - random.uniform(0.05, 0.25)
    if random.random() < 0.6:
        dot = sample_arc(dot_x, dot_y, random.uniform(0.06, 0.13), random.uniform(0.06, 0.13), 0, 2 * math.pi, 10)
    else:
        dot = [(dot_x, dot_y), (dot_x + random.uniform(-0.06, 0.06), dot_y + random.uniform(0.03, 0.09))]
    return jitter_strokes([arc, dot], rot_deg=10.0, shear_x=0.12)


def gen_crescendo():
    """Wide horizontal '<' hairpin."""
    w = random.uniform(1.8, 3.6)
    h = random.uniform(0.45, 0.95)
    apex = (0.0, h * 0.5)
    top_r = (w, random.uniform(-0.05, 0.08))
    bot_r = (w, h + random.uniform(-0.08, 0.05))
    if random.random() < 0.7:
        strokes = [sample_line(top_r, apex, 14) + sample_line(apex, bot_r, 14)]
    else:
        strokes = [sample_line(apex, top_r, 14), sample_line(apex, bot_r, 14)]
    return jitter_strokes(strokes, rot_deg=7.0, shear_x=0.08)


def gen_diminuendo():
    """Wide horizontal '>' hairpin."""
    w = random.uniform(1.8, 3.6)
    h = random.uniform(0.45, 0.95)
    apex = (w, h * 0.5)
    top_l = (0.0, random.uniform(-0.05, 0.08))
    bot_l = (0.0, h + random.uniform(-0.08, 0.05))
    if random.random() < 0.7:
        strokes = [sample_line(top_l, apex, 14) + sample_line(apex, bot_l, 14)]
    else:
        strokes = [sample_line(top_l, apex, 14), sample_line(bot_l, apex, 14)]
    return jitter_strokes(strokes, rot_deg=7.0, shear_x=0.08)


def gen_accent():
    """Compact musical accent '>' (aspect ratio ~0.8 to 1.45)."""
    w = random.uniform(0.75, 1.35)
    h = random.uniform(0.75, 1.15)
    apex = (w, h * 0.5)
    top_l = (0.0, random.uniform(-0.05, 0.05))
    bot_l = (0.0, h + random.uniform(-0.05, 0.05))
    if random.random() < 0.8:
        strokes = [sample_line(top_l, apex, 10) + sample_line(apex, bot_l, 10)]
    else:
        strokes = [sample_line(top_l, apex, 10), sample_line(bot_l, apex, 10)]
    return jitter_strokes(strokes, rot_deg=10.0, shear_x=0.12)


def gen_sharp():
    """Procedural sharp (#) to complement HOMUS real strokes."""
    w = random.uniform(0.65, 1.0)
    h = random.uniform(1.0, 1.45)
    slant = random.uniform(-0.18, -0.05)
    v1 = sample_line((-w * 0.28, 0.0), (-w * 0.34, h), 10)
    v2 = sample_line((w * 0.28, -0.08), (w * 0.22, h - 0.08), 10)
    h1 = sample_line((-w * 0.65, h * 0.38 - slant), (w * 0.65, h * 0.38 + slant), 10)
    h2 = sample_line((-w * 0.65, h * 0.70 - slant), (w * 0.65, h * 0.70 + slant), 10)
    return jitter_strokes([v1, v2, h1, h2], rot_deg=10.0, shear_x=0.14)


def gen_flat():
    """Procedural flat (b) to complement HOMUS real strokes."""
    h = random.uniform(1.1, 1.5)
    stem = sample_line((0.0, 0.0), (random.uniform(-0.08, 0.05), h), 12)
    belly = sample_quad(
        (0.0, h * 0.55),
        (random.uniform(0.55, 0.85), h * 0.45),
        (0.0, h),
        16,
    )
    if random.random() < 0.5:
        strokes = [stem + belly]
    else:
        strokes = [stem, belly]
    return jitter_strokes(strokes, rot_deg=10.0, shear_x=0.14)


def gen_natural():
    """Procedural natural (♮) to complement HOMUS real strokes."""
    w = random.uniform(0.45, 0.75)
    h = random.uniform(1.1, 1.5)
    s1 = sample_line((-w * 0.5, 0.0), (-w * 0.5, h * 0.72), 10) + sample_line((-w * 0.5, h * 0.72), (w * 0.5, h * 0.62), 8)
    s2 = sample_line((-w * 0.5, h * 0.38), (w * 0.5, h * 0.28), 8) + sample_line((w * 0.5, h * 0.28), (w * 0.5, h), 10)
    return jitter_strokes([s1, s2], rot_deg=10.0, shear_x=0.14)


def gen_letter_p_strokes(ox=0.0):
    stem = sample_line((ox, 0.0), (ox - random.uniform(0.08, 0.22), 1.35), 12)
    loop = sample_arc(ox + 0.24, 0.32, 0.28, 0.28, -math.pi * 0.85, math.pi * 0.75, 16)
    return [stem, loop]


def gen_letter_f_strokes(ox=0.0):
    top = sample_quad((ox + 0.42, 0.0), (ox + 0.12, -0.05), (ox + 0.02, 0.45), 10)
    mid = sample_line((ox + 0.02, 0.45), (ox - 0.18, 1.25), 10)
    bot = sample_quad((ox - 0.18, 1.25), (ox - 0.28, 1.48), (ox - 0.45, 1.40), 8)
    cross = sample_line((ox - 0.26, 0.56), (ox + 0.32, 0.52), 8)
    return [top + mid + bot, cross]


def gen_letter_m_strokes(ox=0.0):
    s = (
        sample_line((ox, 0.9), (ox + 0.1, 0.25), 8)
        + sample_quad((ox + 0.1, 0.25), (ox + 0.25, 0.15), (ox + 0.35, 0.85), 10)
        + sample_quad((ox + 0.35, 0.85), (ox + 0.48, 0.15), (ox + 0.65, 0.85), 10)
        + sample_quad((ox + 0.65, 0.85), (ox + 0.78, 0.15), (ox + 0.92, 0.85), 10)
    )
    return [s]


def gen_letter_s_strokes(ox=0.0):
    s = sample_quad((ox + 0.35, 0.15), (ox - 0.1, 0.1), (ox + 0.15, 0.5), 10) + sample_quad((ox + 0.15, 0.5), (ox + 0.42, 0.82), (ox - 0.05, 0.9), 10)
    return [s]


def gen_letter_z_strokes(ox=0.0):
    s = sample_line((ox, 0.22), (ox + 0.45, 0.22), 8) + sample_line((ox + 0.45, 0.22), (ox, 0.88), 10) + sample_line((ox, 0.88), (ox + 0.48, 0.88), 8)
    return [s]


def gen_digit_procedural(d):
    """Procedural thin-stylus strokes for digits 0..5 matching real tablet handwriting."""
    if d == 0:
        rx = random.uniform(0.32, 0.50)
        ry = random.uniform(0.55, 0.72)
        a0 = random.uniform(-0.4, 0.4)
        st = [sample_arc(0.0, 0.0, rx, ry, a0, a0 + 2 * math.pi + random.uniform(-0.18, 0.22), 28)]
    elif d == 1:
        stem = sample_line((0.0, 0.0), (random.uniform(-0.08, 0.08), 1.25), 12)
        style = random.random()
        if style < 0.35:
            st = [stem]
        elif style < 0.75:
            hook = sample_line((-random.uniform(0.22, 0.38), random.uniform(0.18, 0.36)), (0.0, 0.0), 8)
            st = [hook + stem]
        else:
            hook = sample_line((-0.28, 0.25), (0.0, 0.0), 8)
            base = sample_line((-0.26, 1.25), (0.28, 1.25), 8)
            st = [hook + stem, base]
    elif d == 2:
        top = sample_quad((-0.38, 0.28), (0.02, -0.15), (0.38, 0.26), 12)
        diag = sample_quad((0.38, 0.26), (0.28, 0.65), (-0.40, 1.20), 12)
        base = sample_line((-0.40, 1.20), (0.44, 1.20 + random.uniform(-0.06, 0.06)), 10)
        st = [top + diag + base]
    elif d == 3:
        top = sample_quad((-0.34, 0.12), (0.42, -0.05), (0.02, 0.56), 14)
        bot = sample_quad((0.02, 0.56), (0.48, 0.90), (-0.36, 1.20), 14)
        st = [top + bot]
    elif d == 4:
        style = random.random()
        if style < 0.55:
            # Open-top 2-stroke '4'
            s1 = sample_line((-0.25, 0.0), (-0.42, 0.68), 10) + sample_line((-0.42, 0.68), (0.45, 0.66), 10)
            s2 = sample_line((0.18, 0.0), (0.16, 1.22), 12)
            st = [s1, s2]
        else:
            # Closed-triangle '4'
            s1 = sample_line((0.18, 0.0), (-0.44, 0.72), 12) + sample_line((-0.44, 0.72), (0.46, 0.70), 10)
            s2 = sample_line((0.18, 0.0), (0.16, 1.24), 12)
            st = [s1, s2]
    else:
        # '5': 1-stroke or 2-stroke
        top = sample_line((0.40, 0.02), (-0.32, 0.02), 8)
        down = sample_line((-0.32, 0.02), (-0.36, 0.54), 8)
        belly = sample_quad((-0.36, 0.54), (0.58, 0.58), (-0.36, 1.20), 16)
        if random.random() < 0.55:
            st = [top + down + belly]
        else:
            st = [down + belly, top]
    return jitter_strokes(st, rot_deg=10.0, shear_x=0.16)


def gen_dynamic_procedural(kind):
    if kind == "dyn_p":
        st = gen_letter_p_strokes(0.0)
    elif kind == "dyn_pp":
        st = gen_letter_p_strokes(0.0) + gen_letter_p_strokes(random.uniform(0.55, 0.75))
    elif kind == "dyn_mp":
        st = gen_letter_m_strokes(0.0) + gen_letter_p_strokes(random.uniform(0.95, 1.15))
    elif kind == "dyn_mf":
        st = gen_letter_m_strokes(0.0) + gen_letter_f_strokes(random.uniform(1.05, 1.3))
    elif kind == "dyn_f":
        st = gen_letter_f_strokes(0.0)
    elif kind == "dyn_ff":
        st = gen_letter_f_strokes(0.0) + gen_letter_f_strokes(random.uniform(0.55, 0.75))
    elif kind == "dyn_sfz":
        st = gen_letter_s_strokes(0.0) + gen_letter_f_strokes(0.65) + gen_letter_z_strokes(1.12)
    else:
        st = []
    return jitter_strokes(st, rot_deg=9.0, shear_x=0.20)


def gen_other_freehand_procedural():
    """Diverse non-musical freehand drawings so Auto mode never false-triggers on notes/scribbles."""
    choice = random.random()
    if choice < 0.16:
        # Smooth slur / arc (handled geometrically, must NOT trigger fermata/up_bow)
        w = random.uniform(1.5, 4.0)
        arch = random.uniform(0.25, 0.9) * random.choice([-1, 1])
        st = [sample_quad((0, 0), (w * 0.5, arch), (w, random.uniform(-0.2, 0.2)), 20)]
    elif choice < 0.30:
        # Closed box / rectangle (distinguishes closed boxes from open-bottom down-bow ∏)
        w, h = random.uniform(0.7, 1.5), random.uniform(0.7, 1.5)
        st = [sample_line((0, 0), (w, 0), 8) + sample_line((w, 0), (w, h), 8) + sample_line((w, h), (0, h), 8) + sample_line((0, h), (0, 0), 8)]
    elif choice < 0.44:
        # Straight line / underline / barline / slash
        ang = random.uniform(0, math.pi)
        st = [sample_line((0, 0), (math.cos(ang) * 2.0, math.sin(ang) * 2.0), 12)]
    elif choice < 0.58:
        # Arrow (very common in orchestra scores)
        w = random.uniform(1.5, 3.0)
        shaft = sample_line((0, 0), (w, random.uniform(-0.3, 0.3)), 12)
        head = sample_line((w - 0.4, -0.35), (w, 0), 8) + sample_line((w, 0), (w - 0.4, 0.35), 8)
        st = [shaft, head]
    elif choice < 0.72:
        # X cross / eyeglasses / double circle
        if random.random() < 0.5:
            st = [sample_line((0, 0), (1, 1), 10), sample_line((1, 0), (0, 1), 10)]
        else:
            st = [
                sample_arc(0.0, 0.0, 0.4, 0.35, 0, 2 * math.pi, 16),
                sample_arc(1.1, 0.0, 0.4, 0.35, 0, 2 * math.pi, 16),
                sample_line((0.4, 0.0), (0.7, 0.0), 6),
            ]
    elif choice < 0.86:
        # Wavy / trill squiggle / zigzag scribble
        n = random.randint(20, 40)
        freq = random.uniform(2.5, 5.5)
        st = [[(i / n * 2.5, 0.35 * math.sin(i / n * freq * math.pi)) for i in range(n)]]
    else:
        # Random multi-segment scribble
        st = []
        for _ in range(random.randint(1, 3)):
            pts = [(random.uniform(-1, 1), random.uniform(-1, 1)) for _ in range(random.randint(3, 6))]
            seg = []
            for a, b in zip(pts, pts[1:]):
                seg.extend(sample_line(a, b, 6))
            st.append(seg)
    return jitter_strokes(st, rot_deg=20.0, shear_x=0.2)


# ---------------------------------------------------------------------------
# External real handwritten datasets (HOMUS + MNIST + EMNIST)
# ---------------------------------------------------------------------------

def load_homus_strokes():
    """Clone apacha/Homus and parse Sharp, Flat, Natural, plus negatives."""
    homus_dir = Path("/content/Homus")
    if not homus_dir.exists():
        print("[data] Cloning apacha/Homus...")
        subprocess.run(
            ["git", "clone", "--depth", "1", "https://github.com/apacha/Homus.git", str(homus_dir)],
            check=True,
        )

    mapping = {
        "Sharp": "sharp",
        "Flat": "flat",
        "Natural": "natural",
    }
    collected = {"sharp": [], "flat": [], "natural": [], "homus_other": []}

    for txt_path in homus_dir.rglob("*.txt"):
        lines = txt_path.read_text(encoding="utf-8", errors="ignore").splitlines()
        if len(lines) < 2:
            continue
        label_raw = lines[0].strip()
        strokes = []
        for line in lines[1:]:
            line = line.strip()
            if not line:
                continue
            pts = []
            for tok in line.split(";"):
                tok = tok.strip()
                if "," not in tok:
                    continue
                parts = tok.split(",")
                if len(parts) >= 2:
                    try:
                        pts.append((float(parts[0]), float(parts[1])))
                    except ValueError:
                        pass
            if pts:
                strokes.append(pts)
        if not strokes:
            continue
        if label_raw in mapping:
            collected[mapping[label_raw]].append(strokes)
        else:
            collected["homus_other"].append(strokes)

    for k, v in collected.items():
        print(f"[HOMUS] {k}: {len(v)} real stroke samples")
    return collected


def load_mnist_and_emnist():
    """Load MNIST (digits 0-9) via Keras and EMNIST letters via tensorflow_datasets / torchvision."""
    (x_tr, y_tr), (x_te, y_te) = keras.datasets.mnist.load_data()
    mnist_imgs = np.concatenate([x_tr, x_te], axis=0)
    mnist_lbls = np.concatenate([y_tr, y_te], axis=0)
    mnist_by_digit = {d: mnist_imgs[mnist_lbls == d] for d in range(10)}
    print("[MNIST] Loaded digits 0..9:", {d: len(v) for d, v in mnist_by_digit.items()})

    emnist_by_letter = {}
    try:
        import torchvision
        ds = torchvision.datasets.EMNIST(root="/content/emnist", split="letters", train=True, download=True)
        # EMNIST images are transposed in raw format; transpose axes (0, 2, 1) to make upright.
        data = ds.data.numpy().transpose(0, 2, 1)
        targets = ds.targets.numpy()  # 1='a' .. 26='z'
        for idx in range(1, 27):
            ch = chr(ord("a") + idx - 1)
            emnist_by_letter[ch] = data[targets == idx]
        print(f"[EMNIST] Loaded {len(emnist_by_letter)} letters (e.g. p={len(emnist_by_letter['p'])}, f={len(emnist_by_letter['f'])}, m={len(emnist_by_letter['m'])})")
    except Exception as exc:
        print(f"[EMNIST] Warning: could not load EMNIST letters ({exc}); falling back to procedural letters.")

    return mnist_by_digit, emnist_by_letter


# ---------------------------------------------------------------------------
# Dataset assembly
# ---------------------------------------------------------------------------

def build_dataset(per_class=2600, other_count=9000):
    homus = load_homus_strokes()
    mnist, emnist = load_mnist_and_emnist()
    has_emnist = len(emnist) > 0

    X_list = []
    y_list = []

    def add(img, cls_name):
        X_list.append(img)
        y_list.append(CLASS_TO_IDX[cls_name])

    # 1. Bowing & Breath
    for _ in range(per_class):
        add(rasterize_strokes(gen_down_bow()), "down_bow")
        add(rasterize_strokes(gen_up_bow()), "up_bow")
        add(rasterize_strokes(gen_breath_mark()), "breath_mark")
    # Also mix EMNIST 'v' into up_bow (35%) for real human V diversity
    if has_emnist:
        v_pool = emnist["v"]
        for _ in range(per_class // 2):
            raw = v_pool[random.randrange(len(v_pool))]
            add(normalize_bitmap_patch(raw, rot_deg=12.0), "up_bow")

    # 2. Fingerings 0..5: 55% thinned real MNIST + 45% procedural thin-stylus strokes
    for d in range(6):
        pool = mnist[d]
        cls = f"finger_{d}"
        for i in range(per_class):
            if i % 100 < 55:
                raw = pool[random.randrange(len(pool))]
                add(normalize_bitmap_patch(raw, rot_deg=10.0), cls)
            else:
                add(rasterize_strokes(gen_digit_procedural(d)), cls)

    # 3. Dynamics: mix EMNIST real letters + procedural cursive
    def sample_emnist(ch):
        pool = emnist[ch]
        return pool[random.randrange(len(pool))]

    for dyn_cls, letters_seq in [
        ("dyn_p", ["p"]),
        ("dyn_pp", ["p", "p"]),
        ("dyn_mp", ["m", "p"]),
        ("dyn_mf", ["m", "f"]),
        ("dyn_f", ["f"]),
        ("dyn_ff", ["f", "f"]),
        ("dyn_sfz", ["s", "f", "z"]),
    ]:
        for i in range(per_class):
            if has_emnist and (i % 10 < 6):
                if len(letters_seq) == 1:
                    img = normalize_bitmap_patch(sample_emnist(letters_seq[0]), rot_deg=9.0, shear_x=0.22)
                else:
                    img = compose_bitmaps_horizontal([sample_emnist(c) for c in letters_seq])
                add(img, dyn_cls)
            else:
                add(rasterize_strokes(gen_dynamic_procedural(dyn_cls)), dyn_cls)

    # 4. Crescendo, Diminuendo, Accent, Fermata
    for _ in range(per_class):
        add(rasterize_strokes(gen_crescendo()), "crescendo")
        add(rasterize_strokes(gen_diminuendo()), "diminuendo")
        add(rasterize_strokes(gen_accent()), "accent")
        add(rasterize_strokes(gen_fermata()), "fermata")

    # 5. Sharp, Flat, Natural (Real HOMUS augmented + 25% procedural)
    for cls, gen_fn in [("sharp", gen_sharp), ("flat", gen_flat), ("natural", gen_natural)]:
        real_pool = homus[cls]
        for i in range(per_class):
            if real_pool and (i % 4 != 0):
                st = real_pool[random.randrange(len(real_pool))]
                add(rasterize_strokes(jitter_strokes(st, rot_deg=10.0, shear_x=0.15)), cls)
            else:
                add(rasterize_strokes(gen_fn()), cls)

    # 6. Rich Negative Class (other_freehand)
    non_target_letters = list("acdeghiklnqrtuwxy")
    words = ["rit", "div", "arco", "pizz", "dim", "soli", "tutti", "coda", "fine", "vivo", "sub", "ten"]
    homus_other = homus["homus_other"]

    for i in range(other_count):
        r = random.random()
        if r < 0.35:
            add(rasterize_strokes(gen_other_freehand_procedural()), "other_freehand")
        elif r < 0.52 and homus_other:
            st = homus_other[random.randrange(len(homus_other))]
            add(rasterize_strokes(jitter_strokes(st, rot_deg=12.0)), "other_freehand")
        elif r < 0.66:
            # Digits 6..9 or two-digit numbers
            if random.random() < 0.6:
                d = random.choice([6, 7, 8, 9])
                raw = mnist[d][random.randrange(len(mnist[d]))]
                add(normalize_bitmap_patch(raw, rot_deg=10.0), "other_freehand")
            else:
                d1, d2 = random.randint(1, 9), random.randint(0, 9)
                c1 = mnist[d1][random.randrange(len(mnist[d1]))]
                c2 = mnist[d2][random.randrange(len(mnist[d2]))]
                add(compose_bitmaps_horizontal([c1, c2]), "other_freehand")
        elif has_emnist and r < 0.84:
            # Handwritten words (rit, div, arco, pizz, etc.)
            w = random.choice(words)
            add(compose_bitmaps_horizontal([sample_emnist(c) for c in w]), "other_freehand")
        elif has_emnist:
            # Single non-musical letters
            ch = random.choice(non_target_letters)
            add(normalize_bitmap_patch(sample_emnist(ch), rot_deg=12.0), "other_freehand")
        else:
            add(rasterize_strokes(gen_other_freehand_procedural()), "other_freehand")

    X = np.stack(X_list, axis=0)[..., np.newaxis].astype(np.float32)
    y = np.array(y_list, dtype=np.int32)

    perm = np.random.permutation(len(y))
    X, y = X[perm], y[perm]
    print(f"[dataset] Total samples: {len(y)}, shape={X.shape}")
    return X, y


# ---------------------------------------------------------------------------
# Model architecture & training
# ---------------------------------------------------------------------------

def build_model(num_classes):
    inp = keras.Input(shape=(IMG_SIZE, IMG_SIZE, 1), name="stroke_patch")
    x = layers.Conv2D(24, 3, strides=2, padding="same", use_bias=False)(inp)
    x = layers.BatchNormalization()(x)
    x = layers.ReLU()(x)

    for filters in (48, 96, 128):
        x = layers.SeparableConv2D(filters, 3, padding="same", use_bias=False)(x)
        x = layers.BatchNormalization()(x)
        x = layers.ReLU()(x)
        x = layers.MaxPooling2D(2)(x)

    x = layers.SeparableConv2D(160, 3, padding="same", use_bias=False)(x)
    x = layers.BatchNormalization()(x)
    x = layers.ReLU()(x)
    x = layers.GlobalAveragePooling2D()(x)
    x = layers.Dropout(0.25)(x)
    x = layers.Dense(96, activation="relu")(x)
    x = layers.Dropout(0.15)(x)
    out = layers.Dense(num_classes, activation="softmax", name="probs")(x)
    return keras.Model(inp, out, name="ArcoMusicSymbolCNN")


def main():
    print("[env] TensorFlow:", tf.__version__, "GPUs:", tf.config.list_physical_devices("GPU"))
    X, y = build_dataset(per_class=2600, other_count=9000)

    n_val = int(len(y) * 0.12)
    X_val, y_val = X[:n_val], y[:n_val]
    X_tr, y_tr = X[n_val:], y[n_val:]

    batch_size = 128
    epochs = 22
    steps_per_epoch = len(X_tr) // batch_size

    lr_schedule = keras.optimizers.schedules.CosineDecay(
        initial_learning_rate=2.2e-3,
        decay_steps=steps_per_epoch * epochs,
        alpha=0.02,
    )

    model = build_model(len(CLASSES))
    model.summary()
    model.compile(
        optimizer=keras.optimizers.AdamW(learning_rate=lr_schedule, weight_decay=1e-4),
        loss=keras.losses.SparseCategoricalCrossentropy(),
        metrics=["accuracy"],
    )

    train_ds = (
        tf.data.Dataset.from_tensor_slices((X_tr, y_tr))
        .shuffle(16384)
        .batch(batch_size)
        .prefetch(tf.data.AUTOTUNE)
    )
    val_ds = (
        tf.data.Dataset.from_tensor_slices((X_val, y_val))
        .batch(batch_size)
        .prefetch(tf.data.AUTOTUNE)
    )

    model.fit(train_ds, validation_data=val_ds, epochs=epochs, verbose=2)

    # Per-class evaluation
    preds = model.predict(val_ds, verbose=0).argmax(axis=1)
    overall = (preds == y_val).mean()
    print(f"\n=== Validation Overall Accuracy: {overall * 100:.2f}% ===")
    for idx, cls_name in enumerate(CLASSES):
        mask = y_val == idx
        acc = (preds[mask] == idx).mean() if mask.any() else 0.0
        print(f"  {idx:2d} {cls_name:16s}: {acc * 100:6.2f}%  (n={mask.sum()})")

    # Export Float16 TFLite (tiny & fast on LiteRT 2.3.2 CPU/GPU)
    converter = tf.lite.TFLiteConverter.from_keras_model(model)
    converter.optimizations = [tf.lite.Optimize.DEFAULT]
    converter.target_spec.supported_types = [tf.float16]
    tflite_bytes = converter.convert()

    out_path = Path("/content/music_symbols.tflite")
    out_path.write_bytes(tflite_bytes)
    Path("/content/music_symbols_labels.json").write_text(json.dumps(CLASSES, indent=2), encoding="utf-8")

    # Sanity check exported TFLite accuracy on 500 val samples
    interp = tf.lite.Interpreter(model_content=tflite_bytes)
    interp.allocate_tensors()
    in_idx = interp.get_input_details()[0]["index"]
    out_idx = interp.get_output_details()[0]["index"]
    correct = 0
    for i in range(500):
        interp.set_tensor(in_idx, X_val[i:i + 1])
        interp.invoke()
        if int(interp.get_tensor(out_idx)[0].argmax()) == int(y_val[i]):
            correct += 1
    print(f"\n[export] Saved {out_path} ({len(tflite_bytes) / 1024:.1f} KB), TFLite sanity acc={correct / 5:.1f}%")


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""Makes the dots of the "Bones" background art: a skeleton with a rose window for a heart.

The skeleton comes from an old engraving after Vesalius, looking up to heaven. The Wellcome
Collection shares its scan as public domain: https://iiif.wellcomecollection.org/image/V0007798
Its left side is mirrored, so it stands straight like a saint in an icon. The window and the halo
are carved here, out of the same kind of bones.

    pip install numpy pillow scipy
    curl -o skeleton.jpg https://iiif.wellcomecollection.org/image/V0007798/full/max/0/default.jpg
    python3 tools/dot-art/bones.py skeleton.jpg

It writes three drawings to app/src/main/assets/ascii. Bones drawn with dark dots would look like a
photo negative, so there are two of those: ascii_bones.txt has dots where the bones are light, for
dark screens, and ascii_bones_ink.txt has dots where they are dark. ascii_bones_light.txt
has the light that shines through. DotDrawing.kt explains the format.
"""
import sys
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw
from scipy import ndimage
from scipy.spatial import cKDTree

ASSETS = Path(__file__).resolve().parents[2] / "app/src/main/assets/ascii"
BONE_DOTS, GLOW_DOTS = 14000, 1900
STEPS = 4  # Positions in a dp of the picture.
TURN = 2 * np.pi

# The picture is 360 x 430 dp. It is worked on at two samples a dp.
WIDTH, HEIGHT, SAMPLES = 360, 430, 2

# BonesPicture.kt knows these too.
HEART = np.array((187, 246))
HALO = np.array((185, 99))
HEART_RADIUS, HALO_RADIUS, HOURS = 49, 58, 24
PETALS = 8

# The part of the engraving that is used, 1380 x 1560 pixels, and where it goes.
PART, PART_SIZE = (179, 0, 1555, 1555), (1380, 1560)
SPINE, SCALE, TOP = 818, 0.271, 12.9

SKULL = [
    (800, 137), (860, 144), (915, 178), (958, 230), (980, 290), (986, 340), (976, 400), (958, 440), (938, 478),
    (900, 480), (890, 500), (885, 540), (888, 580), (886, 612), (868, 650), (775, 642), (785, 600), (785, 560),
    (792, 535), (788, 508), (765, 516), (735, 511), (712, 488), (668, 455), (640, 395), (626, 330), (632, 260),
    (655, 200), (700, 160), (750, 141),
]
LEFT_SIDE = [
    (818, 650), (775, 664), (778, 640), (740, 634), (700, 640), (660, 620), (640, 626), (570, 628), (500, 648),
    (440, 664), (424, 688), (440, 697), (480, 694), (430, 704), (405, 722), (374, 735), (370, 770), (376, 850),
    (378, 980), (380, 1100), (374, 1230), (352, 1295), (322, 1342), (302, 1356), (310, 1380), (300, 1420),
    (280, 1470), (235, 1559), (360, 1559), (400, 1470), (445, 1400), (478, 1376), (470, 1348), (450, 1310),
    (436, 1200), (440, 1100), (446, 1000), (440, 880), (460, 815), (485, 802), (530, 830), (545, 870), (526, 905),
    (524, 950), (540, 975), (526, 1040), (530, 1130), (545, 1190), (560, 1238), (590, 1264), (630, 1262),
    (645, 1242), (668, 1230), (712, 1226), (765, 1190), (796, 1140), (790, 1190), (766, 1200), (790, 1225),
    (780, 1250), (760, 1262), (784, 1290), (780, 1310), (750, 1318), (784, 1345), (780, 1370), (752, 1380),
    (780, 1410), (776, 1440), (750, 1445), (780, 1480), (818, 1490),
]

ys, xs = np.mgrid[0:HEIGHT * SAMPLES, 0:WIDTH * SAMPLES] / SAMPLES


def ramp(values, start, end):
    return np.clip((values - start) / (end - start), 0, 1)


def stretch(values, inside, low, high):
    return ramp(values, *np.percentile(values[inside], [low, high]))


def at(values, dots):
    x, y = (dots * SAMPLES).astype(int).T
    return values[np.clip(y, 0, values.shape[0] - 1), np.clip(x, 0, values.shape[1] - 1)]


# ---- The bones ----

def read(path):
    """Returns how light the bones are, where they are, and where the skull is."""
    blur = ndimage.gaussian_filter
    scan = np.asarray(Image.open(path).convert("L").crop(PART).resize(PART_SIZE, Image.LANCZOS), float) / 255
    paper = blur(ndimage.maximum_filter(blur(scan, 2), 61), 40)
    scan = np.clip(scan / paper, 0, 1)

    def inside(outline):
        mask = Image.new("L", PART_SIZE, 0)
        ImageDraw.Draw(mask).polygon(outline, fill=255)
        return blur(np.asarray(mask, float) / 255, 1.2)

    columns = np.arange(PART_SIZE[0])
    mirrored = np.where(columns <= SPINE, columns, np.clip(2 * SPINE - columns, 0, None))
    row, column = (ys - TOP) / SCALE, (xs - HEART[0]) / SCALE + SPINE

    def place(image, mode="constant"):
        return ndimage.map_coordinates(image, [row, column], order=1, mode=mode)

    head = place(inside(SKULL))
    bones = np.maximum(head, place(inside(LEFT_SIDE)[:, mirrored]))
    soft, fine = blur(scan, 2.6), blur(scan, 2.0)
    body = np.where(head > 0.5, place(soft, "nearest"), place(soft[:, mirrored], "nearest"))
    body = stretch(body, bones > 0.6, 4, 80)
    body = np.clip(body + 0.5 * (body - blur(body, 5)), 0, 1)
    skull = stretch(place(fine + 1.1 * (fine - blur(fine, 9)), "nearest"), head > 0.6, 10, 88)
    head *= ramp(ys, 190, 176)
    return body * (1 - head) + skull * head, bones, head


def stipple(weight, count, rounds=45):
    """Spreads the dots so that each one carries the same weight (Lloyd's algorithm)."""
    y, x = np.nonzero(weight > 0.004)
    weight = weight[y, x]
    spots = np.c_[x, y] / SAMPLES + 0.25
    random = np.random.default_rng(3)
    dots = spots[random.choice(len(spots), count, replace=False, p=weight / weight.sum())]
    dots += random.random(dots.shape) * 0.4
    for _ in range(rounds):
        nearest = cKDTree(dots).query(spots, workers=-1)[1]
        total = np.bincount(nearest, weight, count)
        used = total > 0
        for axis in (0, 1):
            dots[used, axis] = np.bincount(nearest, weight * spots[:, axis], count)[used] / total[used]
    return dots


# ---- The window and the halo ----
#
# Both are built from bones, like the chapels in the Capuchin Crypt in Rome. They are carved here
# with the same light and the same wear as the engraving, so that they belong to the skeleton.

FINE = 4  # Samples in a dp while carving.
LIGHT = np.array((-0.5, -0.62, 0.6))


class Carving:
    def __init__(self):
        shape = (HEIGHT * FINE, WIDTH * FINE)
        self.light, self.solid = np.zeros(shape), np.zeros(shape)
        random = np.random.default_rng(11)

        def noise(size):
            field = ndimage.gaussian_filter(random.standard_normal(shape), size * FINE)
            return field / field.std()

        self.wear = 0.6 * noise(0.8) + 0.5 * noise(2.2)
        # A hand never draws a perfect circle.
        self.shake = noise(9) * 0.45, noise(9) * 0.45

    def bone(self, path, width, knobs=0.0, joints=0.0):
        """Carves a bone along a path. It can be thicker at its ends, or be a row of vertebrae."""
        steps = np.r_[0, np.cumsum(np.hypot(*np.diff(path, axis=0).T))]
        length = steps[-1]
        along = np.linspace(0, length, max(4, int(length * FINE)))
        spine = np.c_[np.interp(along, steps, path[:, 0]), np.interp(along, steps, path[:, 1])]
        way = np.gradient(spine, axis=0)
        way /= np.maximum(np.hypot(*way.T), 1e-6)[:, None]
        half = np.full(len(along), width / 2)
        half *= 1 + knobs * (np.exp(-(along / (width * 0.55)) ** 2) + np.exp(-((length - along) / (width * 0.55)) ** 2))
        cut = np.zeros(len(along))
        if joints:
            phase = np.abs((along / length * round(length / joints)) % 1 - 0.5) * 2  # 1 at a joint.
            half *= 1 - 0.24 * phase ** 3
            cut = phase ** 7

        reach = half.max() + 4
        x0, y0 = np.maximum(((spine.min(0) - reach) * FINE).astype(int), 0)
        x1, y1 = ((spine.max(0) + reach) * FINE).astype(int)
        area = np.s_[y0:min(y1, HEIGHT * FINE), x0:min(x1, WIDTH * FINE)]
        gy, gx = np.mgrid[area]
        gx, gy = gx / FINE + self.shake[0][area], gy / FINE + self.shake[1][area]
        distance, i = cKDTree(spine).query(np.c_[gx.ravel(), gy.ravel()], workers=-1)
        distance, i = distance.reshape(gx.shape), i.reshape(gx.shape)
        side = np.clip(distance / half[i], 0, 1)
        away = np.stack([gx - spine[i, 0], gy - spine[i, 1]]) / np.maximum(distance, 1e-6)
        shade = side * (away[0] * LIGHT[0] + away[1] * LIGHT[1]) + np.sqrt(1 - side ** 2) * LIGHT[2]
        tone = 0.12 + 1.02 * np.clip(shade, 0, 1) + 0.13 * self.wear[area]
        tone *= (1 - 0.85 * cut[i]) * ramp(side, 1, 0.8)
        inside = ramp(distance, half[i] + 0.15, half[i] - 0.15)
        # It throws a little shadow on what lies behind it.
        shadow = 1 - 0.85 * np.exp(-np.maximum(distance - half[i], 0) / 0.9)
        self.light[area] = self.light[area] * shadow * (1 - inside) + np.clip(tone, 0, 1) * inside
        self.solid[area] = np.maximum(self.solid[area], inside)

    def shown(self):
        """At the scale of the picture."""
        def shrink(values):
            return values.reshape(HEIGHT * SAMPLES, 2, WIDTH * SAMPLES, 2).mean((1, 3))
        return shrink(self.light), shrink(self.solid)


def polar(center, radius, angle):
    """A place around a center, with the angle clockwise from the top."""
    return np.stack([center[0] + radius * np.sin(angle), center[1] - radius * np.cos(angle)], -1)


def ring(center, radius):
    return polar(center, radius, np.linspace(0, TURN, 400))


def pointed_arch(center, inner, outer, start, end):
    """From one pillar up to the tip and down to the next. Each side is part of a circle from beyond the other pillar."""
    middle, half = (start + end) / 2, (end - start) / 2
    tip = np.arccos(2.5 / 3.5)
    rise = np.linspace(0, tip, 24)
    lean = half * (3.5 * np.cos(rise) - 2.5)
    radius = inner + (outer - inner) * np.sin(rise) / np.sin(tip)
    return polar(center, radius, middle - lean), polar(center, radius, middle + lean)


def carve_window(carving):
    r = HEART_RADIUS
    petal = TURN / PETALS
    for i in range(PETALS):
        for side in pointed_arch(HEART, r * 0.5, r * 0.88, i * petal, (i + 1) * petal):
            carving.bone(side, 4.1)
    for i in range(PETALS):
        carving.bone(polar(HEART, np.linspace(r * 0.24, r * 0.6, 20), i * petal), 4.4, knobs=0.6)
    carving.bone(ring(HEART, r * 0.2), 5.4, joints=7.5)
    carving.bone(ring(HEART, r * 0.92), 8, joints=8)


def carve_halo(carving):
    hour = TURN / HOURS
    for i in range(HOURS):
        for side in pointed_arch(HALO, HALO_RADIUS + 8, HALO_RADIUS + 24.5, i * hour, (i + 1) * hour):
            carving.bone(side, 3.4)
    for i in range(HOURS):
        carving.bone(polar(HALO, np.linspace(HALO_RADIUS + 2, HALO_RADIUS + 11, 16), i * hour), 3.9, knobs=0.5)
    carving.bone(ring(HALO, HALO_RADIUS), 5.6, joints=6.6)
    carving.bone(ring(HALO, HALO_RADIUS + 26.5), 6.6, joints=7.4)


# ---- The light ----

def openings(solid):
    """How deep each place in an arch of the halo or in the window is, from 0 at its bones to 1."""
    return ramp(ndimage.distance_transform_edt(solid < 0.4) / SAMPLES, 0, 1.2)


def glow(bones, halo, window):
    """How much light shows in the window, in the arches of the halo, and between the ribs."""
    away = np.hypot(xs - HEART[0], ys - HEART[1]) / HEART_RADIUS
    in_window = np.where(away < 0.86, np.clip(1.05 - 1.15 * away, 0.05, 1), 0) * openings(window)

    out = (np.hypot(xs - HALO[0], ys - HALO[1]) - HALO_RADIUS) / 25
    in_halo = np.where((out > 0.1) & (out < 0.95), 1.05 - 0.9 * out, 0) * openings(np.maximum(halo, bones))

    between_ribs = 0.7 * np.clip(1 - (away - 1.05) / 1.1, 0, 1) ** 1.6 * (away > 1.05) * openings(bones) * (out > 1.25)
    return in_window, in_halo, between_ribs


# ---- Writing ----

def encode(dots, strength):
    rows = {}
    if len(dots) == 0:
        return "", 0
    for (x, y), value in zip(np.rint(dots * STEPS).astype(int), np.rint(np.clip(strength, 0, 1) * 9).astype(int)):
        if value > 0:
            rows.setdefault(y, {})[x] = value
    lines = []
    for y in range(max(rows) + 1):
        line, last = "", -1
        for x, value in sorted(rows.get(y, {}).items()):
            jumps, step = divmod(x - last - 1, 60)
            line += "+" * jumps + chr(ord("A") + step) + str(value)
            last = x
        lines.append(line)
    return "\n".join(lines) + "\n", sum(map(len, rows.values()))


def write(name, *groups):
    parts = [encode(*group) for group in groups]
    (ASSETS / name).write_text("-\n".join(text for text, _ in parts))
    print(name, [count for _, count in parts])


def main():
    light, bones, head = read(sys.argv[1])
    # The arms fade out sooner than the ribs, which lets the heart be the middle of it all.
    fade = ramp(ys, 378, 318) * np.where(np.abs(xs - HEART[0]) > 84, ramp(ys, 345, 225), 1)

    carving = Carving()
    carve_halo(carving)
    halo_light, halo = carving.shown()
    carving = Carving()
    carve_window(carving)
    window_light, window = carving.shown()

    # The halo is behind the skeleton, and the window sits in front of the ribs, which end under its rim.
    halo = halo * (1 - bones)
    away = np.hypot(xs - HEART[0], ys - HEART[1])
    under = ramp(away, HEART_RADIUS - 1, HEART_RADIUS + 3.5)
    in_window = away < HEART_RADIUS
    light = np.where(in_window, window_light, np.where(halo > bones, halo_light, light * under))
    solid = np.where(in_window, window, np.maximum(bones * fade, halo))
    fine = np.where(in_window, window, np.maximum(head, halo))
    bone = np.where(in_window, window, np.maximum(bones, halo))

    # Engravers fill a hole with shadow. With dark dots that is what makes the bones around it stand out.
    out = np.hypot(xs - HALO[0], ys - HALO[1]) - HALO_RADIUS
    in_arch = (out > 1) & (out < 25) & (halo < 0.5) & (bones < 0.5)
    hole = in_arch * 1.0 + in_window * ramp(away / HEART_RADIUS, 0.05, 0.35)
    hole *= openings(bone)

    def draw(name, tone, solid, floor, fine_floor, fine_gain, fine_strength):
        # On the body the dots themselves make the tones. In the fine parts they stay close together,
        # and their strength makes the tones.
        weight = tone ** 1.3 * (1 - fine) + fine * (fine_floor + fine_gain * tone) + floor
        dots = stipple(weight * solid, BONE_DOTS)
        value, part = at(tone, dots), at(fine, dots)
        # Quieter further down, where the names of the days stand in front.
        quiet = 1 - 0.55 * ramp(dots[:, 1], 285, 335)
        strength = ((0.32 + 0.68 * value) * (1 - part) + part * fine_strength(value)) * quiet
        in_hole = at(bone, dots) <= 0.4
        kind = np.select(
            [at(in_window, dots) & in_hole, at(in_window, dots), at(in_arch, dots), at(halo, dots) > at(bones, dots)],
            [4, 2, 3, 1], 0)
        write(name, *((dots[kind == k], strength[kind == k]) for k in range(5)))

    draw("ascii_bones.txt", light, solid * (bone > 0.4), 0.02, 0.5, 0.9, lambda t: 0.08 + 0.92 * t)
    # Paper is the brightest that ink gets, so the carved bones need more of it to look lit.
    # The rim of the halo gets a firm outline, or it would fall apart into loose dots on the paper.
    from_edge = ndimage.distance_transform_edt(ndimage.binary_fill_holes(bone > 0.4)) / SAMPLES
    outline = np.where(halo > bones, ramp(from_edge, 0.9, 1.7), 1)
    paper = np.where(in_window | (halo > bones), ramp(light, 0.08, 0.62) * outline, light)
    dark = np.where(bone > 0.4, 1 - paper, hole)
    draw("ascii_bones_ink.txt", dark, np.maximum(solid, hole > 0.05), 0.04, 0.16, 1.05, lambda t: 0.05 + 0.95 * t)

    parts = glow(bones * np.clip(light * 1.6, 0, 1), halo, window)
    weight = np.sum(parts, axis=0)
    dots = stipple(weight, GLOW_DOTS)
    kind = np.argmax([at(part, dots) for part in parts], axis=0)
    strength = np.clip(0.2 + 0.85 * at(weight, dots), 0, 1)
    write("ascii_bones_light.txt", *((dots[kind == k], strength[kind == k]) for k in range(3)))


if __name__ == "__main__":
    main()

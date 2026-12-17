#!/usr/bin/env python3
"""Draws the camera scene of the store screenshots (issue #161) and writes it as SVG.

The room, the cot, the night table, the rug and the toy are built from 3D coordinates in
centimetres and drawn through one perspective camera, so that every edge meets where it should.

  python3 -I e2e/store/scene.py e2e/store/scene.svg
  rsvg-convert --width 1280 --height 720 e2e/store/scene.svg --output e2e/store/scene.png

(scene.png is what the test camera sends; the store check compares it with the render of
scene.svg. Run the second line with the librsvg of Ubuntu, as the check does.)

The world: the floor is z = 0. The cot stands against the wall in the plane x = 0 (the right
wall in the picture); the window and the night table are on the wall in the plane y = 0 (the left
wall). The camera hangs high in the opposite part of the room and looks down into the corner.
Faces of a box that turn away from the camera are left out; whole parts are drawn from back to
front. Only the standard library.
"""

import math

WIDTH, HEIGHT = 1280, 720

# ---------------------------------------------------------------- camera

CAMERA = (520.0, 360.0, 250.0)
TARGET = (60.0, 150.0, 50.0)
FOCAL = 1350.0
# The centre of the projection lies right of the middle of the picture (a shifted lens), so that
# the corner of the room stands left of the middle, as from a camera in the opposite corner.
CENTRE_X, CENTRE_Y = WIDTH / 2 + 90, HEIGHT / 2
NEAR = 10.0


def sub(a, b):
    return tuple(x - y for x, y in zip(a, b))


def add(a, b):
    return tuple(x + y for x, y in zip(a, b))


def scale(a, k):
    return tuple(x * k for x in a)


def dot(a, b):
    return sum(x * y for x, y in zip(a, b))


def cross(a, b):
    return (a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])


def unit(a):
    length = math.sqrt(dot(a, a))
    return tuple(x / length for x in a)


FORWARD = unit(sub(TARGET, CAMERA))
RIGHT = unit(cross(FORWARD, (0.0, 0.0, 1.0)))
UP = cross(RIGHT, FORWARD)


def to_camera(p):
    d = sub(p, CAMERA)
    return (dot(d, RIGHT), dot(d, UP), dot(d, FORWARD))


def project_camera(c):
    x, y, z = c
    return (CENTRE_X + FOCAL * x / z, CENTRE_Y - FOCAL * y / z)


def project(p):
    return project_camera(to_camera(p))


def depth(p):
    return to_camera(p)[2]


def clip_near(points):
    """Cuts a polygon (camera space) at the near plane."""
    out = []
    for i, a in enumerate(points):
        b = points[(i + 1) % len(points)]
        a_in, b_in = a[2] >= NEAR, b[2] >= NEAR
        if a_in:
            out.append(a)
        if a_in != b_in:
            t = (NEAR - a[2]) / (b[2] - a[2])
            out.append(tuple(a[k] + (b[k] - a[k]) * t for k in range(3)))
    return out


def fmt(v):
    s = f"{v:.1f}"
    return s[:-2] if s.endswith(".0") else s


def points_attr(points3d):
    cam = clip_near([to_camera(p) for p in points3d])
    return " ".join(f"{fmt(x)},{fmt(y)}" for x, y in (project_camera(c) for c in cam))


def polyline(points3d, stroke, width):
    cam = [to_camera(p) for p in points3d]
    d = "L".join(f"{fmt(x)},{fmt(y)}" for x, y in (project_camera(c) for c in cam))
    return f'<path d="M{d}" fill="none" stroke="{stroke}" stroke-width="{width}" stroke-linejoin="round"/>'


def polygon(points3d, fill, extra=""):
    return f'<polygon points="{points_attr(points3d)}" fill="{fill}"{extra}/>'


def line(a, b, stroke, width, extra=""):
    (x1, y1), (x2, y2) = project(a), project(b)
    return f'<path d="M{fmt(x1)},{fmt(y1)}L{fmt(x2)},{fmt(y2)}" stroke="{stroke}" stroke-width="{width}"{extra}/>'


def ellipse_points(center, axis_a, axis_b, n=48):
    """A flat ellipse in 3D: centre plus cos * axis_a plus sin * axis_b."""
    return [add(center, add(scale(axis_a, math.cos(2 * math.pi * i / n)), scale(axis_b, math.sin(2 * math.pi * i / n))))
            for i in range(n)]


def hull(points):
    """Convex hull of 2D points (monotone chain)."""
    pts = sorted(set((round(x, 1), round(y, 1)) for x, y in points))
    if len(pts) < 3:
        return pts

    def half(seq):
        h = []
        for p in seq:
            while len(h) >= 2 and (h[-1][0] - h[-2][0]) * (p[1] - h[-2][1]) - (h[-1][1] - h[-2][1]) * (p[0] - h[-2][0]) <= 0:
                h.pop()
            h.append(p)
        return h

    lower, upper = half(pts), half(reversed(pts))
    return lower[:-1] + upper[:-1]


def hull_polygon(points3d, fill, extra=""):
    pts = hull([project(p) for p in points3d])
    return f'<polygon points="{" ".join(f"{fmt(x)},{fmt(y)}" for x, y in pts)}" fill="{fill}"{extra}/>'


# ---------------------------------------------------------------- boxes

class Box:
    """An axis-aligned box from lo to hi, with a colour per direction of its faces."""

    def __init__(self, lo, hi, colours):
        self.lo, self.hi, self.colours = lo, hi, colours

    def centre(self):
        return scale(add(self.lo, self.hi), 0.5)

    def faces(self):
        (x0, y0, z0), (x1, y1, z1) = self.lo, self.hi
        return [
            ("top", (0, 0, 1), [(x0, y0, z1), (x1, y0, z1), (x1, y1, z1), (x0, y1, z1)]),
            ("bottom", (0, 0, -1), [(x0, y0, z0), (x0, y1, z0), (x1, y1, z0), (x1, y0, z0)]),
            ("x", (1, 0, 0), [(x1, y0, z0), (x1, y1, z0), (x1, y1, z1), (x1, y0, z1)]),
            ("-x", (-1, 0, 0), [(x0, y0, z0), (x0, y0, z1), (x0, y1, z1), (x0, y1, z0)]),
            ("y", (0, 1, 0), [(x0, y1, z0), (x0, y1, z1), (x1, y1, z1), (x1, y1, z0)]),
            ("-y", (0, -1, 0), [(x0, y0, z0), (x1, y0, z0), (x1, y0, z1), (x0, y0, z1)]),
        ]

    def svg(self):
        out = []
        for name, normal, pts in self.faces():
            colour = self.colours.get(name)
            if colour is None:
                continue
            if dot(normal, sub(CAMERA, pts[0])) <= 0:
                continue
            out.append(polygon(pts, colour, f' stroke="{colour}" stroke-width="0.6" stroke-linejoin="round"'))
        return "".join(out)


def draw(boxes):
    """Boxes of one part, the farthest first."""
    return "\n".join(b.svg() for b in sorted(boxes, key=lambda b: -depth(b.centre())))


# ---------------------------------------------------------------- palette (that of the app icon)

WALL_COT = "#1B226C"
WALL_WINDOW = "#161C5E"
FLOOR = "#0F1446"
EDGE = "#0B0F38"
FRAME = "#2E3584"
SKY = "#090D36"
MOON = "#E8EAF6"
STAR = "#C5CAE9"
RUG = "#171D60"

WOOD = {"top": "#B4BBE6", "x": "#A3ABE0", "-x": "#8E97D3", "y": "#8C96D8", "-y": "#7C86C8"}
WOOD_BACK = {"top": "#6E78C2", "x": "#5A64B2", "-x": "#4F59A6", "y": "#4E58A8", "-y": "#46509E"}
MATTRESS = {"top": "#4651A8", "x": "#3A4497", "y": "#35408F", "-y": "#35408F"}
SHEET = {"top": "#5763B6", "x": "#48529F", "y": "#424C98", "-y": "#424C98"}
TABLE = {"top": "#3E479C", "x": "#2A3282", "y": "#323A8C", "-y": "#323A8C"}
SILL = {"top": "#3A4296", "x": "#2A3182", "y": "#30388A", "-y": "#30388A"}
AMBER = "#FFD180"
AMBER_DARK = "#C99A4E"
TOY = "#5D69BC"

# ---------------------------------------------------------------- the things in the room

# cot: outer size 77 x 146 cm, against the wall x = 0, starting 125 cm from the window wall
COT_X0, COT_X1 = 3.0, 80.0
COT_Y0, COT_Y1 = 125.0, 271.0
POST = 5.0
POST_TOP = 100.0
RAIL_TOP, RAIL_H = 95.0, 5.0
RAIL_LOW, RAIL_LOW_H = 26.0, 5.0
SLAT, SLAT_GAP = 2.4, 7.0
MATT_LO, MATT_HI = 33.0, 46.0

# night table against the window wall
TAB_X0, TAB_X1 = 118.0, 168.0
TAB_Y0, TAB_Y1 = 0.0, 42.0
TAB_H = 56.0
TAB_TOP = 3.5

LAMP = ((TAB_X0 + TAB_X1) / 2, (TAB_Y0 + TAB_Y1) / 2, TAB_H + TAB_TOP)
LAMP_R = 8.5
LIGHT = (LAMP[0], LAMP[1], LAMP[2] + 8)

# window in the wall y = 0
WIN_X0, WIN_X1 = 40.0, 196.0
WIN_Z0, WIN_Z1 = 76.0, 164.0
WIN_FRAME = 7.0

TOY_AT = (236.0, 104.0)


def cot_parts():
    """The cot as four groups, back to front: the side at the wall, the far end, the near end and
    the side in the room. Which end is far is up to the camera."""
    def post(x, y):
        return Box((x, y, 0), (x + POST, y + POST, POST_TOP), WOOD)

    def side(x0, x1, colours):
        """A long side (along y) between its two posts: two rails and the slats between them."""
        y0, y1 = COT_Y0 + POST, COT_Y1 - POST
        boxes = [Box((x0, y0, RAIL_TOP - RAIL_H), (x1, y1, RAIL_TOP), colours),
                 Box((x0, y0, RAIL_LOW), (x1, y1, RAIL_LOW + RAIL_LOW_H), colours)]
        n = int((y1 - y0 + SLAT_GAP) // (SLAT + SLAT_GAP))
        start = y0 + (y1 - y0 - (n * SLAT + (n - 1) * SLAT_GAP)) / 2
        mid = (x0 + x1) / 2
        for i in range(n):
            y = start + i * (SLAT + SLAT_GAP)
            boxes.append(Box((mid - 1.0, y, RAIL_LOW + RAIL_LOW_H), (mid + 1.0, y + SLAT, RAIL_TOP - RAIL_H), colours))
        return boxes

    def end(y0, y1, colours):
        """A short end (along x) between its two posts."""
        x0, x1 = COT_X0 + POST, COT_X1 - POST
        boxes = [Box((x0, y0, RAIL_TOP - RAIL_H), (x1, y1, RAIL_TOP), colours),
                 Box((x0, y0, RAIL_LOW), (x1, y1, RAIL_LOW + RAIL_LOW_H), colours)]
        n = int((x1 - x0 + SLAT_GAP) // (SLAT + SLAT_GAP))
        start = x0 + (x1 - x0 - (n * SLAT + (n - 1) * SLAT_GAP)) / 2
        mid = (y0 + y1) / 2
        for i in range(n):
            x = start + i * (SLAT + SLAT_GAP)
            boxes.append(Box((x, mid - 1.0, RAIL_LOW + RAIL_LOW_H), (x + SLAT, mid + 1.0, RAIL_TOP - RAIL_H), colours))
        return boxes

    wall_side = [post(COT_X0, COT_Y0), post(COT_X0, COT_Y1 - POST)] + side(COT_X0 + 1, COT_X0 + POST - 1, WOOD_BACK)
    room_side = [post(COT_X1 - POST, COT_Y0), post(COT_X1 - POST, COT_Y1 - POST)] + side(COT_X1 - POST + 1, COT_X1 - 1, WOOD)
    end_a = end(COT_Y0 + 1, COT_Y0 + POST - 1, WOOD)
    end_b = end(COT_Y1 - POST + 1, COT_Y1 - 1, WOOD)
    ends = sorted([end_a, end_b], key=lambda e: -depth(e[0].centre()))
    return wall_side, ends[0], ends[1], room_side


def bedding():
    out = []
    lo = (COT_X0 + POST, COT_Y0 + POST, MATT_LO)
    hi = (COT_X1 - POST, COT_Y1 - POST, MATT_HI)
    out.append(Box(lo, hi, MATTRESS).svg())
    # pillow at the end near the window, a soft cushion
    pc = ((lo[0] + hi[0]) / 2, lo[1] + 17, MATT_HI)
    cushion = ellipse_points(add(pc, (0, 0, 3)), (24, 0, 0), (0, 11, 0)) + ellipse_points(add(pc, (0, 0, 8)), (20, 0, 0), (0, 8.5, 0))
    out.append(hull_polygon(ellipse_points(pc, (25, 0, 0), (0, 12, 0)) + ellipse_points(add(pc, (0, 0, 6)), (22, 0, 0), (0, 10, 0)), "#B9C0EA"))
    out.append(hull_polygon(cushion, "#D6D9F0"))
    # blanket over the other two thirds, hanging a little over the mattress on the room side
    b_y0, b_y1 = lo[1] + 40, hi[1] - 2
    top = MATT_HI + 2.5
    cover = Box((lo[0] + 1, b_y0, MATT_HI - 4), (hi[0] + 1.5, b_y1, top), {"top": "#9FA8DA", "x": "#8A94D0", "y": "#8A94D0", "-y": "#AEB6E2"})
    out.append(cover.svg())
    # the turned-down edge
    out.append(Box((lo[0] + 1, b_y0, top), (hi[0] + 1.5, b_y0 + 9, top + 1.5), {"top": "#C5CAE9", "x": "#B4BBE4", "-y": "#C5CAE9", "y": "#C5CAE9"}).svg())
    # a soft rise in the blanket, nothing more
    mc = ((lo[0] + hi[0]) / 2 + 2, b_y0 + 40, top)
    rise = []
    for k, (h, ra, rb) in enumerate([(0, 22, 32), (4, 18, 27), (7, 13, 20), (8.5, 7, 12)]):
        rise += ellipse_points(add(mc, (0, 0, h)), (ra, 0, 0), (0, rb, 0), 32)
    out.append(hull_polygon(rise, "#A9B1DF"))
    ridge = []
    for h, ra, rb in [(7, 13, 20), (8.5, 7, 12)]:
        ridge += ellipse_points(add(mc, (0, 0, h)), (ra, 0, 0), (0, rb, 0), 32)
    out.append(hull_polygon(ridge, "#B8BFE6"))
    return "\n".join(out)


def mobile():
    """A mobile on a rod clamped to the rail on the wall side, near the window end."""
    out = []
    rod_x, rod_y = COT_X0 + POST / 2, COT_Y0 + 18
    top_z = 158.0
    hub = ((COT_X0 + COT_X1) / 2 + 4, (COT_Y0 + COT_Y1) / 2 + 6, top_z - 4)
    # clamp around the rail
    out.append(Box((rod_x - 3.5, rod_y - 3.5, RAIL_TOP - RAIL_H - 2), (rod_x + 3.5, rod_y + 3.5, RAIL_TOP + 3), WOOD).svg())
    rod = [(rod_x, rod_y, RAIL_TOP + 3), (rod_x, rod_y, top_z - 12)]
    # the bend over to the hub, as a quadratic curve in 3D, sampled
    bend = []
    p0, p1, p2 = (rod_x, rod_y, top_z - 12), (rod_x, rod_y, top_z + 2), hub
    for i in range(1, 17):
        t = i / 16
        bend.append(tuple((1 - t) ** 2 * a + 2 * (1 - t) * t * b + t * t * c for a, b, c in zip(p0, p1, p2)))
    path = [project(p) for p in rod + bend]
    out.append(f'<path d="M{" L".join(f"{fmt(x)},{fmt(y)}" for x, y in path)}" fill="none" stroke="#A3ABE0" stroke-width="6" stroke-linecap="round" stroke-linejoin="round"/>')
    # three arms from the hub, the toys hanging from their ends
    toys = []
    for i, angle in enumerate((330, 190, 90)):
        a = math.radians(angle)
        end = add(hub, (30 * math.cos(a), 30 * math.sin(a), -5))
        drop = (16, 24, 19)[i]
        out.append(line(add(hub, (0, 0, 0)), end, "#9FA8DA", 3.5, ' stroke-linecap="round"'))
        bottom = add(end, (0, 0, -drop))
        out.append(line(end, bottom, "#9FA8DA", 1.6))
        toys.append((i, bottom))
    out.append(line(hub, add(hub, (0, 0, 4)), "#9FA8DA", 3.5))
    for i, p in sorted(toys, key=lambda t: -depth(t[1])):
        x, y = project(p)
        k = FOCAL * 13.0 / 44.0 / depth(p)   # the toys are about 13 cm across (44 units of their paths)
        if i == 0:
            out.append(f'<path transform="translate({fmt(x)} {fmt(y + 20 * k)}) scale({k:.3f})" d="M0,-22L6,-7L22,-7L9,3L14,19L0,9L-14,19L-9,3L-22,-7L-6,-7Z" fill="{AMBER}" stroke="{AMBER}" stroke-width="3" stroke-linejoin="round"/>')
        elif i == 1:
            out.append(f'<path transform="translate({fmt(x)} {fmt(y + 22 * k)}) scale({k:.3f})" d="M8,-22A22,22 0 1,0 18,14A17,17 0 1,1 8,-22Z" fill="{MOON}"/>')
        else:
            out.append(f'<path transform="translate({fmt(x)} {fmt(y + 16 * k)}) scale({k:.3f})" d="M-24,10A11,11 0 0,1 -16,-8A14,14 0 0,1 10,-12A12,12 0 0,1 24,10Z" fill="{STAR}"/>')
    return "\n".join(out)


def window():
    out = ['<g id="window">']
    outer = [(WIN_X0, 0, WIN_Z0), (WIN_X1, 0, WIN_Z0), (WIN_X1, 0, WIN_Z1), (WIN_X0, 0, WIN_Z1)]
    inner = [(WIN_X0 + WIN_FRAME, 0.2, WIN_Z0 + WIN_FRAME), (WIN_X1 - WIN_FRAME, 0.2, WIN_Z0 + WIN_FRAME),
             (WIN_X1 - WIN_FRAME, 0.2, WIN_Z1 - WIN_FRAME), (WIN_X0 + WIN_FRAME, 0.2, WIN_Z1 - WIN_FRAME)]
    out.append(polygon(outer, FRAME))
    out.append(f'<clipPath id="glass"><polygon points="{points_attr(inner)}"/></clipPath>')
    out.append(polygon(inner, SKY))
    out.append('<g clip-path="url(#glass)">')
    # the moon and the stars are far away: drawn flat, at their places on the glass
    def on_glass(u, v):
        return project((WIN_X0 + (WIN_X1 - WIN_X0) * u, 0.2, WIN_Z0 + (WIN_Z1 - WIN_Z0) * v))
    mx, my = on_glass(0.3, 0.68)
    out.append(f'<circle cx="{fmt(mx)}" cy="{fmt(my)}" r="110" fill="url(#moonglow)"/>')
    out.append(f'<path transform="translate({fmt(mx)} {fmt(my)})" d="M-2,-26A30,30 0 1,0 18,24A24,24 0 1,1 -2,-26Z" fill="{MOON}"/>')
    stars = [(0.12, 0.8, 2.5), (0.58, 0.86, 2), (0.8, 0.55, 2.5), (0.2, 0.25, 2), (0.66, 0.2, 1.8), (0.9, 0.85, 1.8)]
    out.append(f'<g fill="{STAR}">' + "".join(
        f'<circle cx="{fmt(on_glass(u, v)[0])}" cy="{fmt(on_glass(u, v)[1])}" r="{r}"/>' for u, v, r in stars) + "</g>")
    out.append('</g>')
    xm, zm = (WIN_X0 + WIN_X1) / 2, (WIN_Z0 + WIN_Z1) / 2
    out.append(polygon([(xm - 2.5, 0.4, WIN_Z0), (xm + 2.5, 0.4, WIN_Z0), (xm + 2.5, 0.4, WIN_Z1), (xm - 2.5, 0.4, WIN_Z1)], FRAME))
    out.append(polygon([(WIN_X0, 0.4, zm - 2.5), (WIN_X1, 0.4, zm - 2.5), (WIN_X1, 0.4, zm + 2.5), (WIN_X0, 0.4, zm + 2.5)], FRAME))
    out.append(Box((WIN_X0 - 6, 0, WIN_Z0 - 5), (WIN_X1 + 6, 9, WIN_Z0), SILL).svg())
    out.append('</g>')
    return "\n".join(out)


def night_table():
    out = ['<g id="table">']
    out.append(Box((TAB_X0 + 1.5, TAB_Y0, 0), (TAB_X1 - 1.5, TAB_Y1 - 1.5, TAB_H), TABLE).svg())
    out.append(Box((TAB_X0, TAB_Y0, TAB_H), (TAB_X1, TAB_Y1, TAB_H + TAB_TOP), {"top": "#4A54A8", "x": "#3A4396", "y": "#3E479C", "-y": "#3E479C"}).svg())
    # drawer: a groove and a knob on the face towards the room (y = TAB_Y1 - 1.5)
    fy = TAB_Y1 - 1.5 + 0.3
    z_d = TAB_H - 16
    out.append(line((TAB_X0 + 5, fy, z_d), (TAB_X1 - 5, fy, z_d), "#232A74", 2.2, ' stroke-linecap="round"'))
    kx, ky = project(((TAB_X0 + TAB_X1) / 2, fy, z_d + 8))
    out.append(f'<ellipse cx="{fmt(kx)}" cy="{fmt(ky)}" rx="3.2" ry="2.6" fill="#5A64B2"/>')
    out.append('</g>')
    # lamp: a dome on a flat foot, in the middle of the top
    out.append('<g id="nightlight">')
    foot = ellipse_points(LAMP, (LAMP_R + 1.5, 0, 0), (0, LAMP_R + 1.5, 0)) + ellipse_points(add(LAMP, (0, 0, 1.6)), (LAMP_R + 1.5, 0, 0), (0, LAMP_R + 1.5, 0))
    out.append(hull_polygon(foot, AMBER_DARK))
    dome = []
    for i in range(0, 9):
        a = math.pi / 2 * i / 8
        dome += ellipse_points(add(LAMP, (0, 0, 1.6 + LAMP_R * 1.1 * math.sin(a))), (LAMP_R * math.cos(a), 0, 0), (0, LAMP_R * math.cos(a), 0), 32)
    out.append(hull_polygon(dome, AMBER))
    out.append('</g>')
    return "\n".join(out)


def shadow_of(points_on_floor, height, opacity):
    """The shadow on the floor of something standing at points_on_floor, height cm tall, cast by
    the lamp: each point is pushed away from the light along the floor."""
    lx, ly, lz = LIGHT
    out = []
    for x, y in points_on_floor:
        out.append((x, y, 0.2))
        k = min(height / max(lz - height, 1.0), 0.8)
        out.append((x + (x - lx) * k, y + (y - ly) * k, 0.2))
    return hull_polygon(out, "#05071F", f' opacity="{opacity}" filter="url(#soft)"')


def toy():
    """A small sitting bear, a flat silhouette facing the camera, standing on the floor."""
    x, y = TOY_AT
    base = (x, y, 0)
    bx, by = project(base)
    k = FOCAL * 26.0 / 100.0 / depth(base)   # 26 cm tall, 100 units of the drawing
    s = [f'<g id="toy" fill="{TOY}" transform="translate({fmt(bx)} {fmt(by)}) scale({k:.3f})">',
         '<ellipse cx="0" cy="-30" rx="32" ry="29"/><circle cx="0" cy="-70" r="23"/>',
         '<circle cx="-17" cy="-89" r="8.5"/><circle cx="17" cy="-89" r="8.5"/>',
         '<ellipse cx="-24" cy="-7" rx="12" ry="8.5"/><ellipse cx="24" cy="-7" rx="12" ry="8.5"/></g>']
    return "\n".join(s)


def svg():
    corner_top = (0, 0, 400)
    room = [
        polygon([(0, 0, 0), (0, 700, 0), (0, 700, 400), corner_top], WALL_COT),
        polygon([(0, 0, 0), corner_top, (700, 0, 400), (700, 0, 0)], WALL_WINDOW),
        polyline([(0, 700, 0), (0, 0, 0), (700, 0, 0)], EDGE, 4),
        line((0, 0, 0), corner_top, EDGE, 3),
    ]
    # the rug in front of the cot
    rug = ellipse_points((COT_X1 + 62, (COT_Y0 + COT_Y1) / 2 - 6, 0.1), (46, 0, 0), (0, 96, 0))
    lamp_x, lamp_y = project(add(LAMP, (0, 0, 6)))
    wall_side, far_end, near_end, room_side = cot_parts()
    cot_footprint = [(COT_X0, COT_Y0), (COT_X1, COT_Y0), (COT_X1, COT_Y1), (COT_X0, COT_Y1)]
    table_footprint = [(TAB_X0, TAB_Y1), (TAB_X1, TAB_Y1), (TAB_X1, TAB_Y0), (TAB_X0, TAB_Y0)]
    tx, ty = TOY_AT
    toy_footprint = [(tx - 7, ty - 7), (tx + 7, ty - 7), (tx + 7, ty + 7), (tx - 7, ty + 7)]
    parts = [
        f'<svg xmlns="http://www.w3.org/2000/svg" width="{WIDTH}" height="{HEIGHT}" viewBox="0 0 {WIDTH} {HEIGHT}">',
        "<!-- NapReceiver: the camera scene of the store screenshots (issue 161), a night nursery seen from a camera high in a corner. "
        "Original artwork, generated by scene.py from 3D coordinates; edit that script, not this file. -->",
        "<defs>",
        f'<radialGradient id="glow" cx="{fmt(lamp_x)}" cy="{fmt(lamp_y)}" r="560" gradientUnits="userSpaceOnUse">'
        '<stop offset="0" stop-color="#FFD180" stop-opacity="0.55"/><stop offset="0.22" stop-color="#FFB74D" stop-opacity="0.22"/>'
        '<stop offset="1" stop-color="#FFB74D" stop-opacity="0"/></radialGradient>',
        '<radialGradient id="vignette" cx="660" cy="380" r="820" gradientUnits="userSpaceOnUse">'
        '<stop offset="0.6" stop-color="#05071F" stop-opacity="0"/><stop offset="1" stop-color="#05071F" stop-opacity="0.6"/></radialGradient>',
        '<radialGradient id="moonglow">'
        '<stop offset="0" stop-color="#E8EAF6" stop-opacity="0.22"/><stop offset="1" stop-color="#E8EAF6" stop-opacity="0"/></radialGradient>',
        '<filter id="soft" x="-20%" y="-20%" width="140%" height="140%"><feGaussianBlur stdDeviation="9"/></filter>',
        "</defs>",
        f'<rect width="{WIDTH}" height="{HEIGHT}" fill="{FLOOR}"/>',
        *room,
        window(),
        hull_polygon(rug, RUG),
        shadow_of(table_footprint, TAB_H, 0.45),
        night_table(),
        shadow_of(cot_footprint, 60, 0.4),
        '<g id="cot">',
        draw(wall_side),
        draw(far_end),
        bedding(),
        draw(near_end),
        draw(room_side),
        "</g>",
        mobile(),
        shadow_of(toy_footprint, 14, 0.3),
        toy(),
        f'<rect width="{WIDTH}" height="{HEIGHT}" fill="url(#glow)"/>',
        f'<rect width="{WIDTH}" height="{HEIGHT}" fill="url(#vignette)"/>',
        "</svg>",
    ]
    return "\n".join(parts) + "\n"


if __name__ == "__main__":
    import sys
    with open(sys.argv[1], "w", encoding="utf-8", newline="\n") as out:
        out.write(svg())

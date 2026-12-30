#!/usr/bin/env python3
"""Writes the network devices: textures, block models, lamp models, block states and block items.

One function a device; each is complete and can be run alone. Coordinates are pixels, the model facing north.
Rules: a lamp's green, blue, amber and red mean the `lights` property and nothing else; a device's own facts
(links, load, clients, ...) show in other colours; parts and facts are multipart overlays of one property each.
Usage: gen_devices.py [device ...]
"""
import json
import sys

from devkit_casing import (Casing, GOLD_RAMP, SOCKET, crop, emblem, flat, metal, ramp, rectangles, seam, vent)
from devkit import (AMBER, ASSETS, Atlas, BLACK, DARK, FACT, FACT_D, GLASS, GOLD, GREEN, Model, ON,
                    ONTO, PINK, Pix, RADIO, RADIO_D, RED, SLATE, SLATE_D, STATES, STEEL_D, STEEL, TRIM, TURN, VIOLET,
                    WHITE, black, blink, add, blockstate, c, custom, dump, faced, gold, item, lamp,
                    lamp_model, painted, part, plain, radio, radio_d, slate, slate_d, status, status_parts,
                    steady, steel, steel_d, trim, vents)


# ---- shared details ----

JACK = c(9, 10, 14)      # the dark of the small ports of the older models

def socket(p, x, y, w=2, h=2, rim=None):
    """A recessed port: dark hole, lit lower lip, one gold contact."""
    if rim:
        p.rect(x - 1, y - 1, w + 2, h + 2, rim)
    p.rect(x, y, w, h, JACK)
    p.rect(x, y + h - 1, w, 1, c(58, 52, 34))
    p.set(x, y + h - 1, GOLD)


def port_plate(base, spots, size=(2, 2), rim=None):
    def paint(w, h):
        p = plain(base)(w, h)
        for x, y in spots:
            socket(p, x, y, *size, rim=rim)
        return p
    return paint


def screwed(mat, spots):
    def paint(w, h):
        p = mat(w, h)
        for x, y in spots:
            x, y = x if x >= 0 else w + x, y if y >= 0 else h + y
            p.set(x, y, c(52, 56, 66))
        return p
    return paint


def feet(m, x0, z0, x1, z1, height=1, mat=black):
    for x in (x0, x1 - 2):
        for z in (z0, z1 - 2):
            m.box(x, 0, z, x + 2, height, z + 2, mat)


def save(atlas, *models):
    for model in models:
        model.save()
    atlas.save()


def lit(prop, value):
    """The condition of a fact's lamp: the fact holds and the device is not dark."""
    return {prop: value, "lights": ON}


# ---- access point ----

def padlock(x, y, z, face="up"):
    """A padlock of 4x4, on top: the shackle towards the back, so that it reads from the front."""
    gold_ = steady(c(255, 222, 130))
    body = steady(c(226, 232, 244))
    return [lamp("up", x, y, z, x + 4, y, z + 2, body),
            lamp("up", x, y, z + 2, x + 1, y, z + 3, gold_), lamp("up", x + 3, y, z + 2, x + 4, y, z + 3, gold_),
            lamp("up", x + 1, y, z + 3, x + 3, y, z + 4, gold_)]


def access_point():
    name = "access_point"
    atlas = Atlas(name)
    # On the floor: a slim tabletop box with a sloped front and three antennas.
    floor = Model(atlas, name)
    feet(floor, 2, 5, 14, 14)
    floor.box(2, 1, 6, 14, 5, 14, radio, up=vents(RADIO, 2, True, 2), south=port_plate(RADIO_D, [(2, 1), (6, 1)]),
              west=vents(RADIO, 2, False, 2), east=vents(RADIO, 2, False, 2))
    slope = ("x", 22.5, (8, 1, 4))
    floor.box(2.02, 1, 4, 13.98, 5, 6, radio_d, rot=slope, north=painted(c(36, 41, 52), light=10, dark=-6))
    floor.box(1, 2, 8, 2, 4, 12, trim, tint="all", skip="east")
    floor.box(14, 2, 8, 15, 4, 12, trim, tint="all", skip="west")
    for x, angle in ((3, 22.5), (12, -22.5), (7.5, 0)):
        rot = ("z", angle, (x + 0.5, 5, 12.5)) if angle else None
        floor.box(x - 0.5, 4, 11.5, x + 1.5, 6, 13.5, black, rot=rot)
        floor.box(x, 6, 12, x + 1, 13, 13, plain(c(52, 57, 68), 10, -10), rot=rot)
        floor.box(x, 13, 12, x + 1, 15 if not angle else 14, 13, trim, tint="all", rot=rot)

    def on_slope(x0, y0, x1, y1, colour):
        return lamp("north", x0, y0, 4, x1, y1, 4, colour, rot=slope)

    dark = steady(DARK)
    status_name = f"{name}_floor"
    status(status_name, [("north", 11, 3, 4, 13, 4, 4)], [("north", 8, 3, 4, 10, 4, 4)])
    # lamps on the slope have to turn with it
    for state in STATES:
        path = ASSETS / f"models/block/lights/{status_name}_{state}.json"
        model = json.loads(path.read_text())
        for element in model["elements"]:
            element["rotation"] = {"axis": "x", "angle": 22.5, "origin": [8, 1, 4]}
        dump(path, model)
    bars = [(6, 1), (4, 2), (2, 3)]  # model x, height: rising towards the viewer's right
    for value, count in (("few", 2), ("many", 3)):
        lamp_model(f"{name}_floor_clients_{value}",
                   [on_slope(x, 2, x + 1, 2 + h if h < 3 else 5, steady(FACT)) for x, h in bars[:count]])
    lamp_model(f"{name}_floor_secured", padlock(3, 5, 7))

    # On a wall or ceiling: the flat unit, its face up here and turned onto the side.
    mount = Model(atlas, f"{name}_mount")
    mount.box(4, 0, 3, 12, 2, 13, radio_d)
    mount.box(3, 0, 4, 4, 2, 12, radio_d, skip="east")
    mount.box(12, 0, 4, 13, 2, 12, radio_d, skip="west")
    # the flat pale cover, with the Wi-Fi arcs in the accent colour (the dot towards the status light, which
    # is below when the unit is on a wall): no dark middle, or it reads as a camera or a screen
    mount.box(4, 2, 3, 12, 3, 13, radio, skip="down")
    mount.box(3, 2, 4, 4, 3, 12, radio, skip="down east")
    mount.box(12, 2, 4, 13, 3, 12, radio, skip="down west")
    arcs = [(7, 6, 9, 7), (6, 8, 10, 9), (5, 7, 6, 8), (10, 7, 11, 8),
            (5, 10, 11, 11), (4, 9, 5, 10), (11, 9, 12, 10)]
    for x0, z0, x1, z1 in arcs:
        mount.box(x0, 3, z0, x1, 3.05, z1, trim, tint="all", skip="down north south east west")
    status(f"{name}_mount", [("up", 5, 3, 3, 7, 3, 4)], [])
    for value, count in (("few", 2), ("many", 3)):
        lamp_model(f"{name}_mount_clients_{value}",
                   [lamp("up", x, 3, 12, x + 1, 3, 13, steady(FACT_D)) for x in (5, 7, 9)[:count]])
    ink = steady(SLATE)
    lamp_model(f"{name}_mount_secured",
               [lamp("up", x0, 3, z0, x1, 3, z1, ink)
                for x0, z0, x1, z1 in ((9, 3, 12, 5), (9, 5, 10, 6), (11, 5, 12, 6), (9, 6, 12, 7))])
    save(atlas, floor, mount)

    parts = faced_floor = []
    for facing, turn in TURN.items():
        when = {"face": "down", "facing": facing}
        items = [(name, {}), *[(f"lights/{name}_floor_{s}", {"lights": s}) for s in STATES],
                 *[(f"lights/{name}_floor_clients_{v}", lit("clients", v)) for v in ("few", "many")],
                 (f"lights/{name}_floor_secured", lit("secured", "true"))]
        parts += [part(model, {**when, **extra}, {"y": turn}) for model, extra in items]
    for face, turn in ONTO.items():
        if face == "down":
            continue
        items = [(f"{name}_mount", {}), *[(f"lights/{name}_mount_{s}", {"lights": s}) for s in STATES],
                 *[(f"lights/{name}_mount_clients_{v}", lit("clients", v)) for v in ("few", "many")],
                 (f"lights/{name}_mount_secured", lit("secured", "true"))]
        parts += [part(model, {"face": face, **extra}, turn) for model, extra in items]
    blockstate(name, parts)
    item(name, name, 0.75, 0.5)


# ---- network interface ----

# ---- the full-block devices: one casing (devkit_casing), features in the face pictures ----

def fresh(name):
    """A new atlas and model; the device's old sheets go, so that none stays behind unused."""
    for old in (ASSETS / "textures/block/device").glob(f"{name}_[0-9]*.png"):
        old.unlink()
    atlas = Atlas(name)
    return atlas, Model(atlas, name)


def steel_ramp():
    return ramp(c(176, 180, 188))


def on_disc(case, face, cells, d0=0, d1=1):
    """A raised flush part of any outline (cells of the face picture)."""
    for rect in rectangles(cells):
        case.slab(face, *rect, d0, d1, wall=flat(case.frame_tones, 1))


def octagon(u, v, size, cut):
    return {(u + i, v + j) for i in range(size) for j in range(size)
            if min(i, size - 1 - i) + min(j, size - 1 - j) >= cut}


def slot(pix, u, v, w, tones):
    """A quiet vent slot: the sides are background."""
    pix.rect(u, v, w, 1, tones[0])
    pix.rect(u, v + 1, w, 1, tones[3])


def two_tone(case, face, rows, u, v, light, line=None, d=1, lift=0.02):
    """An emblem of two parts: W in its own colour, o in `line` or else tinted with the device's accent."""
    case.decal(face, emblem(rows, {"W": light}), u, v, d=d, lift=lift)
    if any("o" in row for row in rows):
        if line:
            case.decal(face, emblem(rows, {"o": line}), u, v, d=d, lift=lift + 0.012)
        else:
            case.decal(face, emblem(rows, {"o": c(240, 240, 240)}), u, v, d=d, lift=lift + 0.012, tint="all")


# ---- router and switch: sisters ----

ROUTER_EMBLEM = (".....WW.....",
                 "..o.WWWW.o..",
                 ".oo..WW..oo.",
                 ".....WW.....",
                 ".W...WW...W.",
                 "WWWWWWWWWWWW",
                 "WWWWWWWWWWWW",
                 ".W...WW...W.",
                 ".....WW.....",
                 ".oo..WW..oo.",
                 "..o.WWWW.o..",
                 ".....WW.....")
SWITCH_EMBLEM = ("......W...",
                 "......WW..",
                 "WWWWWWWWW.",
                 "......WW..",
                 "......W...",
                 "...W......",
                 "..WW......",
                 ".WWWWWWWWW",
                 "..WW......",
                 "...W......")
PORTS = (2, 5, 9, 12)               # u of each 2 px port on the front, from the viewer's left
TIERS = ("advanced", "enterprise", "carrier")
TIER_COLOURS = {"advanced": (c(150, 106, 30), c(236, 184, 52), c(255, 228, 130)),
                "enterprise": (c(40, 130, 160), c(100, 220, 236), c(190, 250, 255)),
                "carrier": (c(96, 52, 150), c(178, 108, 236), c(222, 180, 255))}


def brackets(colours):
    """The corners of a tier, one picture for a whole face, on the 1 px frame only."""
    pix = Pix(16, 16, (0, 0, 0, 0))
    for flip_x in (False, True):
        for flip_y in (False, True):
            for i in range(5):
                for x, y in ((i, 0), (0, i)):
                    pix.set(15 - x if flip_x else x, 15 - y if flip_y else y,
                            colours[2] if i < 2 else colours[1])
    return pix


def case_tiers(name, atlas, frame, panel, rows, u, v):
    """The tier's metal on the corners and the emblem in the tier's light tone."""
    for tier, colours in TIER_COLOURS.items():
        m = Model(atlas, f"{name}_tier_{tier}")
        case = Casing(m, frame, name, panel)
        corner = brackets(colours)
        for face in ("north", "south", "west", "east", "up"):
            case.decal(face, corner, 0, 0, d=0, lift=0.03)
        case.decal("up", emblem(rows, {"W": colours[2], "o": colours[1]}), u, v, d=1, lift=0.05)
        m.save()
    stale = [ASSETS / f"{kind}/block/lights/{name}_carrier_bar{end}"
             for kind, end in (("models", ".json"), ("textures", ".png"))]
    for path in stale:
        path.unlink(missing_ok=True)


def tier_states(name):
    return [(f"{name}_tier_{tier}", {"tier": tier}) for tier in TIERS]


def corner_marks(case):
    """The accent: a small angle in each corner of the top, round the emblem."""
    marks = Pix(12, 12, (0, 0, 0, 0))
    for x, y, dx, dy in ((0, 0, 1, 1), (11, 0, -1, 1), (0, 11, 1, -1), (11, 11, -1, -1)):
        for i in range(3):
            marks.set(x + dx * i, y, c(240, 240, 240))
            marks.set(x, y + dy * i, c(240, 240, 240))
    case.decal("up", marks, 2, 2, d=1, tint="all", lift=0.065)


def vented_sides(case):
    """Sides and back: the cable plate between two rows of quiet vents."""
    for face in ("south", "west", "east"):
        for v in (2, 12):
            for u in (3, 7, 11):
                slot(case.pics[face], u, v, 2, case.panel_tones)
    for face in ("south", "west", "east", "down"):
        case.plate(face)


def faceplate(pix, top, height):
    """The flat dark gunmetal plate of router and switch, the whole width of the panel. Returns its ramp."""
    gun = ramp(c(70, 75, 86))
    pix.rect(1, top, 14, height, gun[2])
    pix.rect(1, top, 14, 1, gun[3])
    pix.rect(1, top + height - 1, 14, 1, gun[1])
    return gun


def port(pix, u, v):
    """An RJ45 jack 2 x 2: black inside, gold contacts on top."""
    pix.rect(u, v, 2, 2, SOCKET)
    pix.set(u, v, GOLD_RAMP[3])
    pix.set(u + 1, v, GOLD_RAMP[2])
    pix.rect(u, v + 2, 2, 1, c(108, 114, 128))


def front_labels(front, gun, v):
    """The nameplate, and the places of the padlock and the two status lamps, along one row of the plate."""
    steel_t = steel_ramp()
    front.rect(2, v, 4, 2, steel_t[3])
    front.rect(2, v, 4, 1, steel_t[4])
    front.rect(2, v + 1, 4, 1, steel_t[2])
    front.rect(7, v + 1, 2, 1, gun[1])
    front.rect(10, v, 1, 2, gun[0])
    front.rect(12, v, 2, 2, gun[0])


def padlock_lamp(name, case, v):
    """A small padlock: a shackle above its body."""
    lamp_model(f"{name}_secured", [lamp(*case.rect("north", 7, v, 1, 1), steady(c(255, 214, 90))),
                                   lamp(*case.rect("north", 7, v + 1, 2, 1), steady(c(226, 232, 244)))])


def hardware_states(name):
    parts = [(name, None)] + status_parts(name) + tier_states(name)
    parts += [(f"lights/{name}_links{n}", lit("links", str(n))) for n in range(1, 5)]
    parts.append((f"lights/{name}_secured", lit("secured", "true")))
    blockstate(name, faced(parts))
    item(name, name)


def router():
    name = "router"
    atlas, m = fresh(name)
    frame, panel = ramp(c(94, 112, 148)), ramp(c(80, 96, 128))
    case = Casing(m, frame, name, panel)

    # front: one plate with a link lamp above each of four jacks, nameplate and status lamps below
    front = case.pics["north"]
    gun = faceplate(front, 3, 9)
    for u in PORTS:
        front.rect(u, 4, 2, 1, gun[0])
        port(front, u, 5)
    front_labels(front, gun, 9)

    top = case.pics["up"]
    for u in (2, 12):
        top.rect(u, 14, 2, 1, SOCKET)

    case.frame()
    vented_sides(case)
    for face in ("north", "south", "west", "east", "up", "down"):
        case.panel(face)
    two_tone(case, "up", ROUTER_EMBLEM, 2, 2, c(216, 252, 252))

    status(name, [case.rect("north", 12, 9, 2, 2), case.rect("up", 12, 14, 2, 1)],
           [case.rect("north", 10, 9, 1, 2), case.rect("up", 2, 14, 2, 1)])
    for links in range(1, 5):
        lamp_model(f"{name}_links{links}",
                   [lamp(*case.rect("north", u, 4, 2, 1), steady(FACT)) for u in PORTS[:links]])
    padlock_lamp(name, case, 9)
    save(atlas, m)
    case_tiers(name, atlas, frame, panel, ROUTER_EMBLEM, 2, 2)
    atlas.save()
    hardware_states(name)


def network_switch():
    name = "network_switch"
    atlas, m = fresh(name)
    frame, panel = ramp(c(60, 112, 200)), ramp(c(50, 94, 172))
    case = Casing(m, frame, name, panel)

    # front: one plate, two rows of four jacks, lamps above the upper and below the lower row
    front = case.pics["north"]
    gun = faceplate(front, 1, 12)
    for lamp_v, port_v in ((2, 3), (8, 6)):
        for u in PORTS:
            front.rect(u, lamp_v, 2, 1, gun[0])
            port(front, u, port_v)
    front_labels(front, gun, 10)

    top = case.pics["up"]
    for u in (2, 12):
        top.rect(u, 14, 2, 1, SOCKET)

    case.frame()
    vented_sides(case)
    for face in ("north", "south", "west", "east", "up", "down"):
        case.panel(face)
    case.decal("up", emblem(SWITCH_EMBLEM, {"W": c(236, 244, 255)}), 3, 3, d=1)
    corner_marks(case)

    status(name, [case.rect("north", 12, 10, 2, 2), case.rect("up", 12, 14, 2, 1)],
           [case.rect("north", 10, 10, 1, 2), case.rect("up", 2, 14, 2, 1)])
    # a level of 1 to 4 lights the ports two by two, left to right, upper then lower
    spots = [(u, v) for u in PORTS for v in (2, 8)]
    for links in range(1, 5):
        lamp_model(f"{name}_links{links}",
                   [lamp(*case.rect("north", u, v, 2, 1), steady(FACT)) for u, v in spots[:2 * links]])
    padlock_lamp(name, case, 10)
    save(atlas, m)
    case_tiers(name, atlas, frame, panel, SWITCH_EMBLEM, 3, 3)
    atlas.save()
    hardware_states(name)


# ---- network interface ----

SOCKET_HOLES = [(6, 3, 4, 2), (4, 5, 8, 7)]        # the latch notch and the opening below it


def socket_floor(holes):
    """What is seen at the bottom of a big socket: gold contacts hanging from above."""
    (nu, nv, nw, nh), (u0, v0, w, h) = holes
    p = Pix(16, 16, c(16, 17, 23))
    p.rect(nu, nv, nw, nh, c(30, 32, 42))
    for u in range(u0 + 1, u0 + w - 1, 2):
        p.rect(u, v0, 1, 4, GOLD_RAMP[3])
        p.rect(u, v0, 1, 1, GOLD_RAMP[1])
        p.rect(u, v0 + 2, 1, 1, GOLD_RAMP[4])
    p.rect(u0, v0 + h - 2, w, 1, c(46, 48, 62))
    return p


def socket_collar(pix, tones, holes):
    """The edge round the opening: dark above and to the left, lit below."""
    (nu, nv, nw, nh), (u, v, w, h) = holes
    pix.rect(nu - 1, nv - 1, nw + 2, 1, tones[0])
    pix.rect(nu - 1, nv, 1, nh, tones[0])
    pix.rect(nu + nw, nv, 1, nh, tones[4])
    pix.rect(u - 1, v - 1, nu - u + 1, 1, tones[0])
    pix.rect(nu + nw, v - 1, u + w - nu - nw + 1, 1, tones[0])
    pix.rect(u - 1, v, 1, h, tones[0])
    pix.rect(u + w, v, 1, h, tones[4])
    pix.rect(u - 1, v + h, w + 2, 1, tones[4])


def network_interface():
    name = "network_interface"
    atlas, m = fresh(name)
    frame, panel = ramp(c(172, 167, 156)), ramp(c(152, 148, 140))
    case = Casing(m, frame, name, panel)
    sides = ("north", "south", "west", "east")
    ring = Pix(12, 12, (0, 0, 0, 0))               # the accent: a line round the socket
    for u, v, w, h in ((0, 0, 12, 1), (0, 1, 1, 9), (11, 1, 1, 9)):
        ring.rect(u, v, w, h, c(225, 225, 225))
    for face in sides:
        socket_collar(case.pics[face], panel, SOCKET_HOLES)
        for u in (2, 12):
            case.pics[face].rect(u, 13, 2, 1, SOCKET)
    top = case.pics["up"]
    # the socket's sign, upright for somebody standing at the front: the latch notch lies towards the back
    top.rect(3, 4, 10, 9, panel[3])
    for u, v, w, h in ((6, 10, 3, 2), (4, 5, 7, 5)):
        top.rect(u, v, w, h, SOCKET)
    for u in (5, 7, 9):
        top.rect(u, 7, 1, 3, GOLD_RAMP[3])
    for u in (2, 12):
        top.rect(u, 2, 2, 2, SOCKET)

    case.frame()
    # the body is one piece with a shaft cut into each side: a floor, a ceiling and four corner posts, which are
    # wider beside the latch notch
    wall = flat(ramp(c(52, 52, 56)))
    case.solid((1, 1, 1, 15, 4, 15), wall).solid((1, 13, 1, 15, 15, 15), wall)
    for x in (0, 1):
        for z in (0, 1):
            for width, y0, y1 in ((3, 4, 11), (5, 11, 13)):
                xa, za = 1 if not x else 15 - width, 1 if not z else 15 - width
                case.solid((xa, y0, za, xa + width, y1, za + width), wall)
    for face in sides:
        case.decal(face, ring, 2, 2, d=1, tint="all")
    case.plate("down")
    case.core({face: socket_floor(SOCKET_HOLES) for face in sides})

    status(name, [case.rect("north", 2, 13, 2, 1), case.rect("up", 2, 2, 2, 2)],
           [case.rect("north", 2, 13, 2, 1), case.rect("up", 2, 2, 2, 2)])
    lamp_model(f"{name}_computer", [lamp(*case.rect(face, 12, 13, 2, 1), steady(FACT)) for face in sides]
               + [lamp(*case.rect("up", 12, 2, 2, 2), steady(FACT))])
    save(atlas, m)
    blockstate(name, faced([(name, None)] + status_parts(name) + [(f"lights/{name}_computer",
                                                                    lit("computer", "true"))]))
    item(name, name)


# ---- registry node ----

GLOBE = ("...WWWW...",
         ".WW.oo.WW.",
         ".W.o..o.W.",
         "WooooooooW",
         "W..o..o..W",
         "W..o..o..W",
         "WooooooooW",
         ".W.o..o.W.",
         ".WW.oo.WW.",
         "...WWWW...")
CARDS = (2, 6, 10)                                  # v of each label card, 9 x 3 from u 2
NAMES = (((3, 2), (6, 1), (8, 2)), ((3, 1), (5, 3), (9, 1)), ((3, 3), (7, 2)))   # (u, width) of the letters


def registry_node():
    name = "registry_node"
    atlas, m = fresh(name)
    frame, panel = ramp(c(132, 88, 164)), ramp(c(100, 64, 130))
    case = Casing(m, frame, name, panel)
    paper, ink, rim = c(246, 242, 252), c(62, 38, 88), c(208, 198, 224)

    front = case.pics["north"]
    for n, v in enumerate(CARDS):
        front.rect(2, v, 9, 3, paper)
        front.rect(2, v + 2, 9, 1, rim)
        for u, width in NAMES[n]:
            front.rect(u, v + 1, width, 1, ink)
        front.rect(12, v + 1, 2, 1, SOCKET)
    top = case.pics["up"]
    for u in (2, 12):
        top.rect(u, 14, 2, 1, SOCKET)

    for face in ("south", "west", "east"):
        p = case.pics[face]
        metal(p, 1, 1, 14, 14, panel, f"{name}/{face}", edges=False)
        p.rect(1, 1, 14, 1, panel[1])
        p.rect(1, 14, 14, 1, panel[3])
        for u in (2, 13):                           # two panel seams
            seam(p, u - (u > 8), 1, 1, 14, panel)
    case.frame()
    vented_sides(case)
    for face in ("north", "south", "west", "east", "up", "down"):
        case.panel(face)
    two_tone(case, "up", GLOBE, 3, 3, c(248, 242, 255), line=c(212, 188, 244))
    corner_marks(case)

    status(name, [case.rect("north", 12, 3, 2, 1), case.rect("up", 12, 14, 2, 1)],
           [case.rect("north", 12, 7, 2, 1), case.rect("up", 2, 14, 2, 1)])
    # busy: one card after the other is looked up and lights up, its letters standing on it
    busy = []
    for n, v in enumerate(CARDS):
        def card(frame, n=n):
            return c(206, 150, 255) if frame % 3 == n else c(226, 220, 236)

        def letter(frame):
            return ink
        busy.append(lamp(*case.rect("north", 2, v, 9, 2), card))
        busy += [lamp(*case.rect("north", u, v + 1, width, 1, 0.95), letter) for u, width in NAMES[n]]
    lamp_model(f"{name}_index", busy, 3, 6)
    lamp_model(f"{name}_index_still", [lamp(*case.rect("north", 12, 11, 2, 1), steady(VIOLET))])
    save(atlas, m)
    blockstate(name, faced([(name, None)] + status_parts(name) + [
        (f"lights/{name}_index", {"lights": "busy"}), (f"lights/{name}_index_still", {"lights": "setup|idle"})]))
    item(name, name)


# ---- server rack ----

UNITS = (1, 5, 9, 13)                               # v of each 3 px server, top to bottom


def server_face(pix, v):
    """One server: flat light steel, a handle pixel at each end, three bays, the places of its two lamps. The lowest
    one is a pixel flatter: the frame takes its lower edge."""
    t = steel_ramp()
    pix.rect(2, v, 12, 3 if v + 3 <= 15 else 2, t[3])
    pix.rect(2, v, 12, 1, t[4])
    if v + 3 <= 15:
        pix.rect(2, v + 2, 12, 1, t[2])
    for u in (2, 13):
        pix.set(u, v + 1, t[0])
    for u in (3, 6, 9):
        pix.rect(u, v + 1, 2, 1, t[0])
    pix.rect(11, v + 1, 2, 1, SOCKET)


def fan(pix, u, v, tones):
    """A round fan, 5 x 5, quiet: a graphite rim little lighter than the panel, dim blades and a grey hub."""
    rows = (" ooo ", "o.#.o", "o#@#o", "o.#.o", " ooo ")
    colours = {"o": tones[3], "#": tones[1], "@": c(126, 132, 146), ".": tones[0]}
    for y, row in enumerate(rows):
        for x, key in enumerate(row):
            if key != " ":
                pix.set(u + x, v + y, colours[key])


def low_plate(case, face):
    """The cable plate a pixel lower than usual, under the fans; the lead still ends on it."""
    p, t = case.pics[face], case.panel_tones
    p.rect(5, 6, 6, 6, t[1])
    p.rect(5, 6, 6, 1, t[3])
    p.rect(5, 11, 6, 1, t[0])
    p.rect(7, 8, 2, 2, SOCKET)
    case.slab(face, 5, 6, 6, 6, 0, 1, wall=flat(t))


def server_rack():
    name = "server_rack"
    atlas, m = fresh(name)
    frame, panel = ramp(c(84, 90, 104)), ramp(c(72, 78, 92))
    case = Casing(m, frame, name, panel)
    gap = c(26, 28, 38)

    front = case.pics["north"]
    front.rect(1, 1, 14, 14, gap)
    for v in UNITS:
        server_face(front, v)
    for face in ("west", "east"):
        for v in (12,):
            for u in (3, 7, 11):
                slot(case.pics[face], u, v, 2, panel)
    back = case.pics["south"]
    fan(back, 2, 1, panel)
    fan(back, 9, 1, panel)
    for u in (3, 7, 11):
        slot(back, u, 12, 2, panel)
    top = case.pics["up"]
    for v in (4, 7, 10):
        slot(top, 4, v, 8, panel)
    for u in (2, 12):
        top.rect(u, 2, 2, 1, SOCKET)

    case.frame()
    for face in ("north", "south", "west", "east", "up", "down"):
        case.panel(face)
    for face in ("west", "east", "down"):
        case.plate(face)
    low_plate(case, "south")
    mark = Pix(6, 1, (0, 0, 0, 0))                  # the accent: a label above each side's plate
    mark.rect(0, 0, 6, 1, c(236, 236, 236))
    for face in ("west", "east"):
        case.decal(face, mark, 5, 3, d=1, tint="all")

    status(name, [case.rect("north", 12, 4, 2, 1), case.rect("up", 12, 2, 2, 1)],
           [case.rect("north", 9, 4, 2, 1), case.rect("up", 2, 2, 2, 1)])
    for load in range(1, 5):
        lamps = []
        for i, v in enumerate(reversed(UNITS[4 - load:])):
            flicker = blink(["1111111011111101", "1101111111111110", "1111111111011011", "1110111101111111"][i],
                            c(90, 180, 255), c(40, 80, 130))
            lamps += [lamp(*case.rect("north", 11, v + 1, 1, 1), steady(GREEN)),
                      lamp(*case.rect("north", 12, v + 1, 1, 1), flicker)]
        lamp_model(f"{name}_load{load}", lamps, 16, 4)
    save(atlas, m)
    parts = [(name, None)] + status_parts(name)
    parts += [(f"lights/{name}_load{n}", lit("load", str(n))) for n in range(1, 5)]
    blockstate(name, faced(parts))
    item(name, name)


# ---- backbone terminal ----

LONG_LINE = ("....oooo....",
             "..oo....oo..",
             ".o........o.",
             "o..........o",
             "WWoooWWoooWW",
             "WW...WW...WW",
             "o..........o",
             ".o........o.",
             "..oo....oo..",
             "....oooo....")
LENS = sorted(octagon(4, 4, 8, 1))                  # the optical port's glass


def lens_floor():
    """The glass at the bottom of the port: dark, the lower half faintly lit."""
    p = Pix(16, 16, c(12, 30, 36))
    for u, v in octagon(4, 4, 8, 2):
        if v >= 8:
            p.set(u, v, c(20, 62, 70))
    p.rect(5, 6, 2, 1, c(110, 164, 172))
    p.rect(5, 7, 1, 1, c(110, 164, 172))
    p.rect(7, 7, 2, 2, c(6, 16, 20))
    return p


def backbone_terminal():
    name = "backbone_terminal"
    atlas, m = fresh(name)
    frame, panel = ramp(c(44, 138, 132)), ramp(c(36, 112, 110))
    case = Casing(m, frame, name, panel)
    steel_t = steel_ramp()

    front = case.pics["north"]
    for u, v in octagon(2, 2, 12, 4) - set(LENS):   # the port's collar
        front.set(u, v, steel_t[3] if v < 8 else steel_t[1])
    for u in (2, 12):
        front.rect(u, 14, 2, 1, SOCKET)
    for face in ("west", "east"):
        for u in (2, 13):                           # cooling ribs, inside the frame
            p = case.pics[face]
            p.rect(u, 2, 1, 12, frame[4])
            p.rect(u, 13, 1, 1, frame[2])
    for v in (2, 13):
        for u in (3, 7, 11):
            slot(case.pics["south"], u, v - (v > 8), 2, panel)
    top = case.pics["up"]
    for u in (2, 12):
        top.rect(u, 14, 2, 1, SOCKET)

    case.frame()
    case.panel("north", holes=rectangles(LENS), wall=flat(ramp(c(40, 46, 54))))
    case.core({"north": lens_floor()})
    for face in ("south", "west", "east", "up", "down"):
        case.panel(face)
    for face in ("south", "west", "east", "down"):
        case.plate(face)
    for face in ("west", "east"):
        for u in (2, 13):                           # two of the ribs stand up to the frame, two are painted
            case.slab(face, u, 2, 1, 12, 0, 1, wall=flat(frame, 1))
    two_tone(case, "up", LONG_LINE, 2, 3, c(228, 250, 248), line=c(140, 214, 206))
    collar = Pix(12, 2, (0, 0, 0, 0))               # the accent: a mark above and below the port
    collar.rect(4, 0, 4, 1, c(255, 255, 255))
    case.decal("north", collar, 2, 1, d=1, tint="all")

    status(name, [case.rect("north", 12, 14, 2, 1), case.rect("up", 12, 14, 2, 1)],
           [case.rect("north", 2, 14, 2, 1), case.rect("up", 2, 14, 2, 1)])

    def glass(u, v, colour):
        return lamp(*case.rect("north", u, v, 1, 1, 3), colour)

    dim = c(44, 132, 148)
    disc = sorted(octagon(4, 4, 8, 2))
    lamp_model(f"{name}_paired", [glass(u, v, steady(FACT if (u in (7, 8) and v in (7, 8)) else dim))
                                  for u, v in disc if v >= 8 or (u in (7, 8) and v == 7)]
               + [lamp(*case.rect("up", 7, 7, 2, 2), steady(dim))])
    # up: all of the glass, a bright core and a gleam which goes round
    ring = [(6, 4), (7, 4), (8, 4), (9, 4), (10, 5), (11, 6), (11, 7), (11, 8), (11, 9), (10, 10), (9, 11),
            (8, 11), (7, 11), (6, 11), (5, 10), (4, 9), (4, 8), (4, 7), (4, 6), (5, 5)]
    lamps = [glass(u, v, (lambda i: lambda f: WHITE if (i - f) % 20 < 3 else FACT)(i))
             for i, (u, v) in enumerate(ring)]
    lamps += [glass(u, v, steady(WHITE if u in (7, 8) and v in (7, 8) else FACT_D))
              for u, v in disc if (u, v) not in ring]
    lamps += [lamp(*case.rect("up", u, 7, 2, 2), steady(FACT)) for u in (2, 7, 12)]
    lamp_model(f"{name}_up", lamps, 20, 2)
    save(atlas, m)
    blockstate(name, faced([(name, None)] + status_parts(name) + [
        (f"lights/{name}_paired", lit("link", "paired")), (f"lights/{name}_up", lit("link", "up"))]))
    item(name, name)


# ---- radio tower and mast ----

# five tones each, warmer in the light and cooler in the shade
MAST_RED = (c(106, 30, 40), c(146, 40, 38), c(188, 56, 40), c(216, 86, 52), c(240, 130, 82))
MAST_WHITE = (c(122, 128, 154), c(164, 170, 190), c(204, 208, 216), c(232, 232, 230), c(252, 248, 236))
IRON = (c(28, 30, 42), c(42, 46, 60), c(62, 66, 80), c(88, 92, 102), c(128, 130, 132))
CLEAR = (0, 0, 0, 0)


def leg(ramp):
    """A tube of two pixels, lit from the left, with a bolted flange at the foot of each section."""
    def paint(w, h):
        p = Pix(w, h, ramp[2])
        p.rect(0, 0, 1, h, ramp[3])
        p.rect(0, h - 1, w, 1, ramp[1])
        p.set(0, h - 1, ramp[2])
        if h > 4:
            p.set(0, 1, ramp[4])
        return p
    return paint


def brace(bands):
    """The lattice between two legs: in each band (ramp, rows) from the top a rung and two crossed struts.
    Clear in between, so the mast is seen through."""
    def paint(w, h):
        p = Pix(w, h, CLEAR)
        y = 0
        for ramp, rows in bands:
            p.rect(0, y, w, 1, ramp[3])
            for r in range(1, rows):
                x = round((r - 1) * (w - 1) / max(1, rows - 2))
                p.set(w - 1 - x, y + r, ramp[1])
                p.set(x, y + r, ramp[2])
            y += rows
        return p
    return paint


# the dish's outline, 10x10 in slabs (left, right, top, bottom on the face as it is seen)
DISH = ((3, 7, 0, 10), (1, 3, 1, 9), (7, 9, 1, 9), (0, 1, 3, 7), (9, 10, 3, 7))


def disc(px, py):
    """The dish's face, painted by where a slab lies on it (px, py): an unbroken bright rim, inside it a bowl in
    shade at the upper left and in light at the lower right."""
    inside = {(x, y) for x0, x1, y0, y1 in DISH for x in range(x0, x1) for y in range(y0, y1)}

    def paint(w, h):
        p = Pix(w, h, MAST_WHITE[2])
        for y in range(h):
            for x in range(w):
                u, v = x + px, y + py
                if any((u + i, v + j) not in inside for i in (-1, 0, 1) for j in (-1, 0, 1)):
                    tone = 4 if u + v < 10 else 3
                else:
                    tone = 1 if u + v < 8 else 2 if u + v < 11 else 3
                p.set(x, y, MAST_WHITE[tone])
        return p
    return paint


def radome(w, h):
    """The face of a sector antenna: white, one seam, bolts, a red type plate."""
    p = Pix(w, h, MAST_WHITE[3])
    p.rect(0, 0, w, 1, MAST_WHITE[4])
    p.rect(0, h - 1, w, 1, MAST_WHITE[1])
    p.rect(0, 1, 1, h - 2, MAST_WHITE[4])
    p.rect(w - 1, 1, 1, h - 2, MAST_WHITE[2])
    if w > 3:
        p.rect(1, h // 3, w - 2, 1, MAST_WHITE[2])
        p.rect(1, h // 3 + 1, w - 2, 1, MAST_WHITE[4])
        p.rect(1, h - 3, w - 2, 1, MAST_WHITE[1])
        for x in (1, w - 2):
            for y in (1, h - 2):
                p.set(x, y, MAST_WHITE[1])
    return p


def grating(w, h):
    p = Pix(w, h, IRON[3])
    for y in range(1, h - 1, 2):
        p.rect(1, y, w - 2, 1, IRON[2])
    p.rect(0, 0, w, 1, IRON[4])
    p.rect(0, 0, 1, h, IRON[4])
    p.rect(w - 1, 0, 1, h, IRON[2])
    p.rect(0, h - 1, w, 1, IRON[2])
    for x in (1, w - 2):
        for y in (1, h - 2):
            p.set(x, y, IRON[1])
    return p


def iron(w, h):
    p = Pix(w, h, IRON[2])
    p.rect(0, 0, w, 1, IRON[3])
    p.rect(0, h - 1, w, 1, IRON[1])
    return p


def feeder(w, h):
    """The black feeder cable with a clamp every four pixels."""
    p = Pix(w, h, IRON[0])
    p.rect(0, 0, 1, h, IRON[1])
    for y in range(2, h - 1, 4):
        p.rect(0, y, w, 1, IRON[4])
    return p


def lattice(m, y0, bands):
    """Four legs from y0 up, with braces on all sides. bands: (ramp, pixels) from the bottom."""
    y = y0
    for ramp, rows in bands:
        for x in (3, 11):
            for z in (3, 11):
                m.box(x, y, z, x + 2, y + rows, z + 2, leg(ramp), up=plain(ramp[3], 14, -14, 1),
                      down=plain(ramp[1], 8, -8, 1))
        y += rows
    net = brace([(ramp, rows) for ramp, rows in reversed(bands)])
    for z in (3.5, 11.5):
        m.box(5, y0, z, 11, y, z + 1, net, skip="up down west east")
    for x in (3.5, 11.5):
        m.box(x, y0, 5, x + 1, y, 11, net, skip="up down north south")
    m.box(7, y0, 7, 9, y, 9, feeder, skip="down" if y0 else "")


def head(m):
    """The antennas of a tower, on its top mast only: a dish to the north, a sector panel on each other side, a
    grated cap and the warning lamp's socket."""
    py, cap = 2, 16
    side = painted(MAST_WHITE[2], light=18, dark=-24)
    m.box(1, py, 6, 2, py + 12, 10, side, west=radome, east=radome)
    m.box(14, py, 6, 15, py + 12, 10, side, west=radome, east=radome)
    m.box(6, py, 14, 10, py + 12, 15, side, south=radome, north=radome)
    for y in (py + 2, py + 9):
        m.box(2, y, 7, 3.5, y + 1, 9, iron, skip="west")
        m.box(12.5, y, 7, 14, y + 1, 9, iron, skip="east")
        m.box(7, y, 12.5, 9, y + 1, 14, iron, skip="south")
    # the dish: a round face of five slabs, its feed in front of the centre, its arm behind
    rim = painted(MAST_WHITE[2], light=20, dark=-30)
    top = py + 11
    for u0, u1, v0, v1 in DISH:
        m.box(13 - u1, top - v1, 1, 13 - u0, top - v0, 2.5, rim, north=disc(u0, v0), south=iron)
    m.box(7, py + 5, 0, 9, py + 7, 1, painted(IRON[1], (0, 0, 2, 1, IRON[4])), skip="south")
    m.box(7, py + 5, 2.5, 9, py + 7, 3.5, iron, skip="north")
    m.box(4, cap, 4, 12, cap + 1, 12, iron, up=grating, down=grating)
    m.box(6.5, cap + 1, 6.5, 9.5, cap + 2, 9.5, iron)
    m.box(7, cap + 2, 7, 9, cap + 4, 9, painted(MAST_RED[1], (0, 0, 1, 1, MAST_RED[4])))


def aviation(name):
    """The warning lamp at the top of a head."""
    glow = blink("10", RED, c(74, 24, 22))
    y0, y1 = 18, 20
    lamp_model(name, [lamp(face, x0, a, z0, x1, b, z1, glow) for face, x0, a, z0, x1, b, z1 in (
        ("north", 7, y0, 7, 9, y1, 7), ("south", 7, y0, 9, 9, y1, 9), ("west", 7, y0, 7, 7, y1, 9),
        ("east", 9, y0, 7, 9, y1, 9), ("up", 7, y1, 7, 9, y1, 9))], 2, 20)


def hazard(case, face):
    """The warning band: even slanted stripes, two pixels white and two red, over the whole width of a side, so
    that they run on round the corners (the period divides the 16 of a side). The red is in the accent."""
    pic = case.pics[face]
    red = Pix(16, 4, (0, 0, 0, 0))
    for x in range(16):
        for y in range(4):
            if (x + y) % 4 < 2:
                red.set(x, y, c(255, 255, 255))
            else:
                pic.set(x, 2 + y, MAST_WHITE[4])
    case.decal(face, red, 0, 2, d=0, tint="all")


def radio_tower():
    """The foot of a tower: one plain graphite cube, so that nothing on it looks stuck on. Sockets, the mast's plate
    and the frame are painted flat; only the plug of a connected cable stands out of it."""
    name = "radio_tower"
    atlas = Atlas(name)
    m = Model(atlas, name)
    case = Casing(m, ramp(c(82, 86, 102)), name, ramp(c(100, 104, 118)))
    tones = case.panel_tones
    # where a cable arrives: a dark hole in a thin rim
    for face in ("north", "south", "west", "east", "down"):
        case.pics[face].rect(6, 6, 4, 4, tones[0])
        case.pics[face].rect(7, 7, 2, 2, SOCKET)
    for u in (6, 9):
        case.pics["north"].set(u, 12, SOCKET)  # the places of the two status lamps
    # the roof: the flat plate of the mast, a bolt where each leg stands
    roof = case.pics["up"]
    steel_ = ramp(c(138, 144, 158))
    roof.rect(3, 3, 10, 10, steel_[2])
    roof.rect(3, 3, 10, 1, steel_[3])
    roof.rect(3, 3, 1, 10, steel_[3])
    roof.rect(3, 12, 10, 1, steel_[1])
    roof.rect(12, 4, 1, 9, steel_[1])
    for x in (4, 11):
        for y in (4, 11):
            roof.set(x, y, steel_[0])
    roof.rect(7, 7, 2, 2, SOCKET)
    for face in ("north", "south", "west", "east"):
        hazard(case, face)
    m.box(0, 0, 0, 16, 16, 16, flat(tones), **{face: crop(case.pics[face], 0, 0) for face in case.pics})

    # one row under the front socket: clients, power, activity, secured
    def on_front(u, v, w, h=1):
        return case.rect("north", u, v, w, h, 0)

    status(name, [on_front(6, 12, 1)], [on_front(9, 12, 1)])
    for value, count in (("few", 2), ("many", 3)):
        lamp_model(f"{name}_clients_{value}", [lamp(*on_front(2, 12, count), steady(FACT))])
    gold_ = steady(c(255, 206, 90))
    lamp_model(f"{name}_secured", [lamp(*on_front(11, 12, 3), gold_)])
    save(atlas, m)
    parts = [(name, None)] + status_parts(name)
    parts += [(f"lights/{name}_clients_{v}", lit("clients", v)) for v in ("few", "many")]
    parts.append((f"lights/{name}_secured", lit("secured", "true")))
    blockstate(name, faced(parts))
    item(name, name, 0.625, 0)


def tower_mast():
    name = "tower_mast"
    atlas = Atlas(name)
    m = Model(atlas, name)
    lattice(m, 0, [(MAST_WHITE, 8), (MAST_RED, 8)])
    top = Model(atlas, f"{name}_top")
    head(top)
    aviation(f"{name}_aviation")
    save(atlas, m, top)
    blockstate(name, [part(name), part(f"{name}_top", {"top": "true"}),
                      part(f"lights/{name}_aviation", {"top": "true", "lights": ON})])
    item(name, name)


# ---- the new devices ----

SIDES = ("north", "south", "west", "east", "up", "down")


def cells(w, h, spots, colour):
    """A cut-out picture w x h with these pixels painted."""
    pix = Pix(w, h, (0, 0, 0, 0))
    for x, y in spots:
        pix.set(x, y, colour)
    return pix


def cable_tap():
    """Safety yellow with black hazard corners; the copper goes straight through a window in the front, held by a
    clamp, and an eye on the roof says that it listens. A cable from above arrives in the eye's iris."""
    name = "cable_tap"
    atlas = Atlas(name)
    m = Model(atlas, name)
    case = Casing(m, ramp(c(208, 160, 38)), name, ramp(c(226, 180, 52)))
    tones = case.panel_tones
    for face in SIDES:
        pic = case.pics[face]
        for u in range(16):
            for v in range(16):
                d = min(u, 15 - u) + min(v, 15 - v)
                if d < (3 if face == "up" else 5):
                    pic.set(u, v, c(36, 32, 36) if d else c(58, 52, 56))
    front = case.pics["north"]
    front.rect(3, 5, 10, 6, c(24, 28, 40))
    for u, v in ((4, 6), (5, 5), (11, 10), (12, 9)):
        front.set(u, v, c(58, 70, 92))  # the glint of the pane
    front.rect(2, 4, 12, 1, tones[0])
    front.rect(2, 11, 12, 1, tones[4])
    for u in (5, 10):
        front.set(u, 12, SOCKET)  # the places of the two status lamps
    # the eye on the roof: an almond of white round the plate, which is its iris
    roof = case.pics["up"]
    line, white = c(52, 40, 30), c(244, 238, 218)
    for v, (left, right) in {4: (6, 10), 5: (4, 12), 6: (3, 13), 7: (2, 14), 8: (2, 14), 9: (3, 13), 10: (4, 12),
                             11: (6, 10)}.items():
        roof.rect(left, v, right - left, 1, line)
        if 4 < v < 11:
            roof.rect(left + 1, v, right - left - 2, 1, white)
    roof.rect(5, 5, 6, 6, white)
    roof.rect(7, 7, 2, 2, SOCKET)
    case.frame()
    case.panel("north", holes=[(3, 5, 10, 6)])
    for face in ("south", "west", "east", "down"):
        case.panel(face)
    case.slab("up", 1, 1, 14, 14, 0, 1)
    case.core(floors={"north": front})
    for face in ("south", "west", "east", "down"):
        case.plate(face)
    iris = [(x, y) for x in range(6) for y in range(6)
            if (x, y) not in ((0, 0), (5, 0), (0, 5), (5, 5), (2, 2), (3, 2), (2, 3), (3, 3))]
    case.decal("up", cells(6, 6, iris, c(122, 122, 122)), 5, 5, d=0, tint="all")
    case.decal("up", cells(1, 1, [(0, 0)], c(255, 255, 255)), 6, 6, d=0, lift=0.04)

    def copper(w, h):
        p = Pix(w, h, c(204, 112, 56))
        p.rect(0, 0, w, 1, c(246, 166, 94))
        p.rect(0, h - 1, w, 1, c(146, 72, 40))
        for x in range(2, w - 1, 3):
            p.set(x, h // 2, c(230, 138, 72))
        return p

    steel_ = ramp(c(146, 152, 166))

    def jaw(w, h):
        p = Pix(w, h, steel_[2])
        p.rect(0, 0, w, 1, steel_[4])
        if h > 1:
            p.rect(0, h - 1, w, 1, steel_[1])
        if w >= 4 and h > 1:
            p.set(1, h // 2, steel_[0])
            p.set(w - 2, h // 2, steel_[0])
        return p

    m.box(3, 7, 1, 13, 9, 3, copper)
    for y in (9, 5):
        m.box(6, y, 1, 10, y + 2, 3, jaw)

    status(name, [case.rect("north", 5, 12, 1, 1)], [case.rect("north", 10, 12, 1, 1)])
    # busy: it is copying. The iris glows and marks run along the top of the window.
    lamps = [lamp(*case.rect("up", 7, 7, 2, 2, 0), blink("1100", AMBER, SOCKET))]
    for i, u in enumerate((5, 7, 9, 11)):
        lamps.append(lamp(*case.rect("north", u - 1, 3, 2, 1), (lambda i: lambda f: AMBER if f % 4 == i else DARK)(i)))
    lamp_model(f"{name}_copying", lamps, 4, 3)
    save(atlas, m)
    blockstate(name, faced([(name, None)] + status_parts(name) + [(f"lights/{name}_copying", {"lights": "busy"})]))
    item(name, name)


def network_relay():
    """A redstone machine in a stone frame: a redstone socket on each of the six faces (which is also where a cable
    arrives), its dust running to the frame, and on the front a small screen and the status lamp."""
    name = "network_relay"
    atlas = Atlas(name)
    m = Model(atlas, name)
    case = Casing(m, ramp(c(132, 126, 122)), name, ramp(c(132, 74, 62)))
    ring = ramp(c(62, 44, 46))
    for face in SIDES:
        pic = case.pics[face]
        pic.rect(5, 5, 6, 6, ring[2])
        pic.rect(5, 5, 6, 1, ring[4])
        pic.rect(5, 10, 6, 1, ring[0])
        pic.rect(6, 6, 4, 4, ring[0])
        pic.rect(7, 7, 2, 2, c(128, 30, 26))
        pic.set(7, 7, c(168, 48, 38))
    front = case.pics["north"]
    front.rect(3, 1, 10, 4, ring[1])
    front.rect(4, 2, 8, 2, c(18, 34, 38))
    front.rect(5, 2, 3, 1, c(96, 204, 188))
    front.rect(9, 2, 2, 1, c(96, 204, 188))
    front.rect(5, 3, 5, 1, c(58, 132, 124))
    for u in (5, 10):
        front.set(u, 12, SOCKET)
    case.frame()
    for face in SIDES:
        case.panel(face)
        case.slab(face, 5, 5, 6, 6, 0, 1, wall=flat(ring))
    dust = {"up": [(u, v) for u in (7, 8) for v in (2, 3, 4)], "down": [(u, v) for u in (7, 8) for v in (11, 12, 13)],
            "left": [(u, v) for u in (2, 3, 4) for v in (7, 8)], "right": [(u, v) for u in (11, 12, 13) for v in (7, 8)]}
    for face in SIDES:
        ways = ("left", "right", "down") if face == "north" else ("up", "down", "left", "right")
        spots = sorted({spot for way in ways for spot in dust[way]})
        case.decal(face, cells(16, 16, spots, c(236, 236, 236)), 0, 0, tint="all")

    status(name, [case.rect("north", 5, 12, 1, 1)], [case.rect("north", 10, 12, 1, 1)])
    # powered: the red cores glow
    red, hot = steady(c(255, 84, 52)), steady(c(255, 196, 150))
    core = [[hot, red], [red, red]]
    lamp_model(f"{name}_powered", [lamp(*case.rect(face, 7, 7, 2, 2, 0), core) for face in SIDES])
    save(atlas, m)
    blockstate(name, faced([(name, None)] + status_parts(name) + [(f"lights/{name}_powered",
                                                                   lit("powered", "true"))]))
    item(name, name)


def signal_lamp():
    """A warning lamp: a squat iron base, a tall coloured glass dome with a highlight and a thin cage over it."""
    name = "signal_lamp"
    atlas = Atlas(name)
    m = Model(atlas, name)
    iron_ = ramp(c(96, 100, 114))

    def side(w, h):
        p = Pix(w, h, iron_[2])
        p.rect(0, 0, w, 1, iron_[4])
        p.rect(0, h - 1, w, 1, iron_[0])
        for x in (1, w - 2):
            p.set(x, h // 2, iron_[0])
        return p

    def deck(w, h):
        p = Pix(w, h, iron_[3])
        p.rect(0, 0, w, 1, iron_[4])
        p.rect(0, 0, 1, h, iron_[4])
        p.rect(0, h - 1, w, 1, iron_[1])
        p.rect(w - 1, 0, 1, h, iron_[1])
        p.rect(2, 2, w - 4, h - 4, iron_[0])
        for x in (1, w - 2):
            for y in (1, h - 2):
                p.set(x, y, iron_[0])
        return p

    base_colour = c(150, 156, 168)
    glass = plain(base_colour, 30, -30, 1)
    bright = painted(base_colour, (1, 1, 1, 5, c(236, 240, 248)), (2, 1, 1, 1, c(214, 220, 232)), light=30, dark=-30)
    m.box(3, 0, 3, 13, 3, 13, side, up=deck, down=deck)
    m.box(5, 3, 5, 11, 10, 11, glass, north=bright, west=bright)
    bar = steel_d
    for x, z in ((4, 4), (11, 4), (4, 11), (11, 11)):
        m.box(x, 3, z, x + 1, 11, z + 1, bar)
    m.box(5, 10, 4, 11, 11, 5, bar)
    m.box(5, 10, 11, 11, 11, 12, bar)
    m.box(4, 10, 5, 5, 11, 11, bar)
    m.box(11, 10, 5, 12, 11, 11, bar)
    model = m.json()
    for element in model["elements"]:
        if element["from"] == [5, 3, 5]:
            for face in element["faces"].values():
                face["tintindex"] = 2
    dump(ASSETS / f"models/block/{name}.json", model)
    atlas.save()

    # The lit glass: the same shape a hair larger, greyscale, tinted by the lamp's colour.
    def dome(level):
        def colour(frame):
            v = level(frame)
            return c(v, v, v)
        return colour

    shapes = [((4.97, 3, 4.97), (11.03, 10.02, 11.03))]
    patterns = {
        "steady": (1, 1, False, lambda f: 255),
        "blink": (2, 10, False, lambda f: 255 if f == 0 else 96),
        "pulse": (8, 5, True, lambda f: (96, 128, 176, 224, 255, 224, 176, 128)[f % 8]),
        "alarm": (8, 2, False, lambda f: 255 if f in (0, 2) else 70),
    }
    for pattern, (frames, time, interpolate, level) in patterns.items():
        colour = dome(level)
        lamp_model(f"{name}_{pattern}", [lamp("box", *f, *t, colour, gloss=True) for f, t in shapes], frames, time,
                   interpolate, tint=2)
    parts = []
    for face, turn in ONTO.items():
        parts.append(part(name, {"face": face}, turn))
        parts += [part(f"lights/{name}_{p}", {"face": face, "pattern": p}, turn) for p in patterns]
    blockstate(name, parts)
    item(name, name, 1.0, 2)


DEVICES = (router, network_switch, access_point, network_interface, server_rack, registry_node, backbone_terminal,
           radio_tower, tower_mast, cable_tap, network_relay, signal_lamp)

if __name__ == "__main__":
    for device in DEVICES:
        if len(sys.argv) == 1 or device.__name__ in sys.argv[1:]:
            device()

#!/usr/bin/env python3
"""The desk telephone and its receiver: textures, block models, lamps, block state and item models.
Usage: gen_phone_art.py

The wall phone is the same phone stood upright, its back on the wall (z 16).

Facing north, the player looks south at it: the receiver lies on the player's left (high x), keys and screen on
the sloped deck to the right, and the strip in front (z below 4) is where the receiver lies during a call. The case itself is a wedge from z 4 to
16, low in front and high at the back, ivory, with the accent line (tintindex 1) along its front.
"""
import json
import random

from gen_end_lib import (ASSETS, DARK, RED, STATES, art, box, facing_states, lamp_model, on_face, paint, rgb,
                         save, solid, status_textures, write_model)

LIFT = 0.06
# The deck: a slab whose top rises from 2.5 at the front to 7 at the back. Everything on it is placed flat, at
# y = DECK and z = FRONT + how far up the slope it sits, and turned with the slab.
FRONT, DECK, SLOPE = 4, 2.5, 12
TILT = ("x", -22.5, [8, DECK, FRONT])

IVORY = (0x78705F, 0x9E947E, 0xC2B89D, 0xD6CDB4, 0xEDE6D2)      # darkest to lightest
CHARCOAL = (0x1E2129, 0x2C303A, 0x3B404D, 0x50576A, 0x6E768C)


def ramp(values, i):
    return rgb(values[i])


def speckle(picture, seed, colours, count):
    """Soft clusters of two or three texels."""
    rnd = random.Random(seed)
    for _ in range(count):
        width = rnd.choice((2, 2, 3))
        paint(picture, rnd.randrange(0, 17 - width), rnd.randrange(0, 16), width, 1, rnd.choice(colours))
    return picture


def textures():
    # the case: ivory, darker towards the table
    shell = speckle(solid(ramp(IVORY, 2)), 3, [rgb(0xBEB499), rgb(0xC6BEA4)], 8)
    save("block/phone_shell", shell)
    # the sloped top: it lies on u = x (1..14), v = 4..16 from the front to the back
    deck = speckle(solid(ramp(IVORY, 3)), 11, [rgb(0xCFC6AC), rgb(0xDCD4BC)], 18)
    paint(deck, 1, 4, 13, 1, ramp(IVORY, 4))                     # the front lip catches the light
    paint(deck, 1, 4, 1, 12, ramp(IVORY, 4))
    paint(deck, 13, 4, 1, 12, ramp(IVORY, 2))
    paint(deck, 1, 15, 13, 1, ramp(IVORY, 2))
    save("block/phone_deck", deck)
    back = speckle(solid(ramp(IVORY, 1)), 5, [ramp(IVORY, 2)], 10)
    for x in range(3, 12, 2):
        paint(back, x, 11, 1, 3, ramp(IVORY, 0))                 # vent slots in the back
    paint(back, 0, 10, 16, 1, ramp(IVORY, 2))
    save("block/phone_back", back)
    plate = speckle(solid(rgb(0x6B6353)), 9, [rgb(0x625B4C), rgb(0x746B5A)], 14)
    save("block/phone_plate", plate)
    save("block/phone_receiver", speckle(solid(ramp(CHARCOAL, 2)), 4, [rgb(0x353A46), rgb(0x424857)], 16))
    top = speckle(solid(ramp(CHARCOAL, 3)), 8, [rgb(0x565D71), rgb(0x4A5163)], 16)
    save("block/phone_receiver_top", top)
    edge = solid(ramp(CHARCOAL, 3))                              # the handset item's upper edge, lit
    paint(edge, 0, 0, 16, 1, rgb(0xB9C1D6))
    save("block/phone_handset_edge", edge)
    cup = solid(ramp(CHARCOAL, 2))
    for v in range(0, 16, 4):
        paint(cup, 0, v, 16, 1, ramp(CHARCOAL, 4))
        paint(cup, 0, v + 3, 16, 1, ramp(CHARCOAL, 1))
    save("block/phone_cup", cup)
    holes = solid(ramp(CHARCOAL, 1))
    for v in range(16):
        for u in range(16):
            if (u + v) % 2 == 0:
                holes[v][u] = rgb(0x0C0E12)
    save("block/phone_holes", holes)
    trim = solid(rgb(0xDCDCDC))                                  # greyscale: tintindex 1
    for v in range(0, 16, 2):
        paint(trim, 0, v, 16, 1, rgb(0xF6F6F6))
    save("block/phone_trim", trim)
    key = solid(rgb(0xF4F1E6))                                   # clean caps, a shade along their lower edge
    for v in range(0, 16, 2):
        paint(key, 0, v + 1, 16, 1, rgb(0xE9E5D8))
    save("block/phone_key", key)
    screen = solid(rgb(0x1F3A2C))
    paint(screen, 0, 0, 14, 1, rgb(0x3A5C48))
    save("block/phone_screen_dark", screen)
    cord = solid(ramp(CHARCOAL, 2))
    for v in range(0, 16, 2):
        paint(cord, 0, v, 16, 1, ramp(CHARCOAL, 3))
    for u in range(1, 16, 3):
        paint(cord, u, 0, 1, 16, ramp(CHARCOAL, 2))
    save("block/phone_cord", cord)


BLOCK_TEXTURES = {"particle": "block/phone_shell", "shell": "block/phone_shell", "deck": "block/phone_deck",
                  "back": "block/phone_back", "plate": "block/phone_plate",
                  "receiver": "block/phone_receiver", "top": "block/phone_receiver_top", "cup": "block/phone_cup",
                  "holes": "block/phone_holes", "edge": "block/phone_handset_edge", "trim": "block/phone_trim", "key": "block/phone_key",
                  "screen": "block/phone_screen_dark", "cord": "block/phone_cord"}


def on_deck(x0, x1, t0, t1, up0, up1, texture, **kw):
    """A box on the sloped top: from t0 to t1 up the slope, from up0 to up1 above it."""
    return box([x0, DECK + up0, FRONT + t0], [x1, DECK + up1, FRONT + t1], texture, rot=TILT, **kw)


SIDES = ("up", "north", "south", "west", "east")
# (x, t) of the twelve keys, each KEY_W by KEY_D
KEY_W, KEY_D = 1.75, 1.25
KEYS = [(x, t) for t in (0.75, 2.5, 4.25, 6.0) for x in (2.25, 4.5, 6.75)]
SCREEN = (2, 9, 7.9, 10.6)          # x0, x1, t0, t1
STATUS, NOTICE = (2.25, 4.25), (6.75, 8.75)
LAMP_T = (11, 11.75)


def body():
    e = [box([1.02, 0, FRONT + 0.25], [13.98, 2, 15.75], "back"),
         on_deck(1, 14, 0, SLOPE, -2, 0, "shell", per={"up": "deck"}),
         box([1.02, 2, 8], [13.98, 3.4, 11], "shell", faces=("west", "east", "north", "south")),
         box([1.02, 2, 11], [13.98, 5.3, 16], "shell", faces=("west", "east", "south", "up"), per={"south": "back"}),
         # the accent line along the front, in the device's colour
         box([1.5, 0.75, FRONT], [13.5, 1.75, FRONT + 0.25], "trim", faces=("north", "up", "down", "west", "east"),
             tint=1)]
    e.append(on_deck(1.75, 9.25, 0.25, 7.5, 0, 0.25, "plate", faces=SIDES))
    for x, t in KEYS:
        e.append(on_deck(x, x + KEY_W, t, t + KEY_D, 0.25, 0.75, "key", faces=SIDES))
    x0, x1, t0, t1 = SCREEN
    e.append(on_deck(x0 - 0.25, x1 + 0.25, t0 - 0.25, t1 + 0.25, 0, 0.4, "receiver", faces=SIDES))
    e.append(on_deck(x0, x1, t0, t1, 0.4, 0.45, "screen", faces=("up",), uv={"up": [14, 6, 0, 0]}))
    for a, b in (STATUS, NOTICE):                                 # the two lamp windows
        e.append(on_deck(a - 0.25, b + 0.25, LAMP_T[0] - 0.25, LAMP_T[1] + 0.25, 0, 0.2, "receiver",
                         faces=SIDES))
    # the cradle: a dark bed with a saddle for each end of the handset, and the two hook buttons
    e.append(on_deck(9.5, 13.75, 0.5, 11.75, 0, 0.15, "plate", faces=SIDES))
    for t in (0.25, 8.25):
        e.append(on_deck(9.4, 9.9, t, t + 3.75, 0, 1, "shell", faces=SIDES))
    for t in (4.75, 6.5):
        e.append(on_deck(11, 12.25, t, t + 1, 0.15, 0.55, "receiver", faces=SIDES))
    return e


def receiver(place, stripe=True):
    """A handset 11.5 long (a), 4 wide (b), 3 high (y): a thick ear end and mouth end and a slimmer grip bowed
    over them. place(a0, a1, b0, b1, y0, y1) gives the box's corners."""
    def b(a0, a1, b0, b1, y0, y1, texture, **kw):
        start, end = place(a0, a1, b0, b1, y0, y1)
        return box(start, end, texture, **kw)

    e = []
    for a in (0, 7.75):
        e.append(b(a, a + 3.75, 0, 4, 0.5, 2.25, "cup", per={"up": "top"}))
        e.append(b(a + 0.5, a + 3.25, 0.5, 3.5, 0, 0.5, "cup", per={"down": "holes"},
                   faces=("down", "north", "south", "west", "east")))
        e.append(b(a + 0.4, a + 3.35, 0.4, 3.6, 2.25, 2.75, "top", faces=("up", "north", "south", "west", "east")))
    e.append(b(3.5, 8, 1, 3, 1.5, 2.6, "receiver", per={"up": "top"}))
    if stripe:
        e.append(b(4.25, 7.25, 1.5, 2.5, 2.6, 2.85, "trim", tint=1, faces=("up", "north", "south", "west", "east")))
    return e


def coil(axis, start, stop, at, y=0):
    """A coiled cord a pixel thick running along one axis: pixel-long turns, set alternately half a pixel to
    either side. at: the other level coordinate (or x and z for an upright run, axis "y")."""
    e, turn, low = [], 0, start
    while low < stop - 0.01:
        high = min(low + 1, stop)
        off = 0.5 if turn % 2 else 0
        if axis == "z":
            e.append(box([at + off, y, low], [at + off + 1, y + 1, high], "cord"))
        elif axis == "x":
            e.append(box([low, y, at + off], [high, y + 1, at + off + 1], "cord"))
        else:
            e.append(box([at[0] + off, low, at[1]], [at[0] + off + 1, high, at[1] + 1], "cord"))
        low, turn = high, turn + 1
    return e


def into_case(front):
    """The run along the handset's side from z = front to the back, and its end in the side of the case."""
    return coil("z", front, 11.4, 14.25) + [box([13.98, 0, 11.4], [15.25, 1, 12.4], "cord")]


def on_cradle():
    e = receiver(lambda a0, a1, b0, b1, y0, y1: ([9.75 + b0, DECK + 0.3 + y0, FRONT + 0.4 + a0],
                                                 [9.75 + b1, DECK + 0.3 + y1, FRONT + 0.4 + a1]))
    for element in e:
        element["rotation"] = {"axis": TILT[0], "angle": TILT[1], "origin": list(TILT[2])}
        for data in element["faces"].values():
            data.pop("cullface", None)
    # out of the side of the mouth end, coiling down to the table and along it into the case
    e.append(box([13.75, 3.9, 4.4], [14.25, 4.9, 5.4], "cord"))
    e.append(box([14.25, 3.9, 4.4], [15.25, 4.9, 5.4], "cord"))
    return e + coil("y", 1, 3.9, (14.25, 4.4)) + into_case(4.4)


def off_cradle():
    """The handset lies on its side on the table in front of the phone, the cord running from its end into the
    case."""
    e = receiver(lambda a0, a1, b0, b1, y0, y1: ([0.75 + a0, y0 * 0.9, b0 * 0.9], [0.75 + a1, y1 * 0.9, b1 * 0.9]))
    return e + coil("x", 12.25, 14.25, 1.25) + into_case(1.25)


def screen_lamp(name, frames, frametime, keys=False):
    """The screen (uv 0,0..14,6, two texels a pixel) and, while ringing, every key (uv 15,0) lit."""
    save(f"block/lights/{name}", frames, frametime)
    x0, x1, t0, t1 = SCREEN
    y = DECK + 0.45 + LIFT
    elements = [on_face("up", [x0, y, FRONT + t0], [x1, y, FRONT + t1], [14, 6, 0, 0], rot=TILT)]
    if keys:
        y = DECK + 0.75 + LIFT
        elements += [on_face("up", [x, y, FRONT + t], [x + KEY_W, y, FRONT + t + KEY_D], [15, 0, 16, 1], rot=TILT)
                     for x, t in KEYS]
    lamp_model(name, name, elements)


def screen_frame(back, pixels=(), key=None):
    picture = solid((0, 0, 0, 0))
    paint(picture, 0, 0, 14, 6, back)
    for u, v, colour in pixels:
        picture[v][u] = colour
    if key:
        picture[0][15] = key
    return picture


def rows(art_rows, colour):
    return [(u, v, colour) for v, row in enumerate(art_rows) for u, c in enumerate(row) if c == "#"]


def lamp_face(x_range, up):
    y = DECK + up + LIFT
    return [x_range[0], y, FRONT + LAMP_T[0]], [x_range[1], y, FRONT + LAMP_T[1]]


def lamps():
    ink, green = rgb(0x0E3A20), rgb(0x7CD894)
    # 12 of the display's 14 columns, so one is left clear at each side
    clock = [".###...#.#..#.", ".#.#.#.#.#.##.", ".###...###..#.", "...#.#...#..#.", ".###.....#..#.",
             ".............."]
    screen_lamp("phone_screen", screen_frame(green, rows(clock, ink)), None)
    bright, dim, brown = rgb(0xFFE070), rgb(0xC8901C), rgb(0x2E1C02)
    # a handset which shakes, a stroke of the ringing on either side; a bell does not fit six rows
    handset = ["..######..", ".########.", "###....###", "###....###"]
    ringing = []
    # ten columns wide, swinging one column either side of the middle: it never reaches the display's edge
    for swing, back, key in ((1, bright, rgb(0xFFF4C0)), (3, dim, rgb(0xB0B4BC))):
        pixels = [(swing + u, v + 1, brown if back == bright else bright) for v, row in enumerate(handset)
                  for u, c in enumerate(row) if c == "#"]
        ringing.append(screen_frame(back, pixels, key))
    screen_lamp("phone_ringing", ringing, 8, keys=True)
    heights = ((2, 4, 5, 3, 4, 1), (3, 5, 2, 4, 2, 3), (4, 2, 4, 1, 5, 3), (2, 3, 1, 5, 3, 4))
    # six bars in two threes, a column clear at each side of the display
    screen_lamp("phone_active", [screen_frame(green, [(u, 5 - v, ink) for u, h in zip((1, 3, 5, 8, 10, 12), levels)
                                                      for v in range(h)])
                                 for levels in heights], 6)

    dot = solid((0, 0, 0, 0))
    paint(dot, 0, 0, 2, 1, RED)
    low = solid((0, 0, 0, 0))
    paint(low, 0, 0, 2, 1, rgb(0x6A2420))
    save("block/lights/phone_notice", [dot, low], 30, interpolate=True)       # one breath in three seconds
    start, end = lamp_face(NOTICE, 0.2)
    lamp_model("phone_notice", "phone_notice", [on_face("up", start, end, [2, 1, 0, 0], rot=TILT)])

    status_textures("phone", [(0, 0), (1, 0)], [(0, 0), (1, 0)])
    start, end = lamp_face(STATUS, 0.2)
    for state in STATES:
        lamp_model(f"phone_{state}", f"phone_{state}",
                   [on_face("up", start, end, [0, 0, 2, 1], rot=TILT),
                    on_face("north", [2, 0.75, FRONT - LIFT], [4, 1.75, FRONT - LIFT], [0, 0, 2, 1])])


# ---- the wall phone: the desk phone's parts, stood upright against the wall ----

WALL_Y, WALL_Z = 3.5, 12.5          # where the deck's t = 0 is, and the front of the case


def on_wall(x0, x1, t0, t1, out0, out1, texture, **kw):
    """As on_deck: from t0 to t1 up the front, standing out from out0 to out1."""
    return box([x0, WALL_Y + t0, WALL_Z - out1], [x1, WALL_Y + t1, WALL_Z - out0], texture, **kw)


FRONTS = ("north", "up", "down", "west", "east")


def wall_body():
    e = [box([1, WALL_Y, WALL_Z], [14, WALL_Y + SLOPE, 14], "shell",
             per={"north": ("deck", [1, 4, 14, 16])}),
         box([1.02, WALL_Y + 0.25, 14], [13.98, WALL_Y + SLOPE - 0.25, 16], "back"),
         on_wall(1.5, 9.25, -0.5, 0, -1.25, 0.25, "trim", faces=("north", "up", "down", "west", "east"), tint=1),
         on_wall(1.75, 9.25, 0.25, 7.5, 0, 0.25, "plate", faces=FRONTS)]
    for x, t in KEYS:
        e.append(on_wall(x, x + KEY_W, t, t + KEY_D, 0.25, 0.75, "key", faces=FRONTS))
    x0, x1, t0, t1 = SCREEN
    e.append(on_wall(x0 - 0.25, x1 + 0.25, t0 - 0.25, t1 + 0.25, 0, 0.4, "receiver", faces=FRONTS))
    e.append(on_wall(x0, x1, t0, t1, 0.4, 0.45, "screen", faces=("north",), uv={"north": [0, 0, 14, 6]}))
    for a, b in (STATUS, NOTICE):
        e.append(on_wall(a - 0.25, b + 0.25, LAMP_T[0] - 0.25, LAMP_T[1] + 0.25, 0, 0.2, "receiver",
                         faces=FRONTS))
    # the cradle: the bed, the two saddles, the ledge the mouth end stands on and the hook buttons
    e.append(on_wall(9.5, 13.75, 0.5, 11.75, 0, 0.15, "plate", faces=FRONTS))
    for t in (0.25, 8.25):
        e.append(on_wall(9.4, 9.9, t, t + 3.75, 0, 1, "shell", faces=FRONTS))
    e.append(on_wall(9.9, 13.75, 0, 0.4, 0, 1.5, "shell", faces=FRONTS))
    for t in (4.75, 6.5):
        e.append(on_wall(11, 12.25, t, t + 1, 0.15, 0.55, "receiver", faces=FRONTS))
    return e


def upright(x, y, z):
    """The handset stood up with its cups towards the wall: its length up from y, its back at z."""
    turned_faces = {"up": "north", "down": "south", "north": "down", "south": "up", "west": "west",
                    "east": "east"}
    out = []
    for element in receiver(lambda a0, a1, b0, b1, y0, y1: ([b0, y0, a0], [b1, y1, a1])):
        low, high = element["from"], element["to"]
        out.append({"from": [x + low[0], y + low[2], z - high[1]], "to": [x + high[0], y + high[2], z - low[1]],
                    "faces": {turned_faces[face]: {k: v for k, v in data.items() if k not in ("cullface", "uv")}
                              for face, data in element["faces"].items()}})
    return out


CORD_Z = 11.4


def cord_u(x, bottom):
    """The simple U under the phone: down from the handset's lower end at x, along, and up into the case."""
    e = coil("y", 1, bottom, (x, CORD_Z)) if bottom > 1 else []
    e += coil("x", 6, x + 1.5, CORD_Z)
    return e + coil("y", 1, WALL_Y - 0.5, (5, CORD_Z)) + [box([5, 2, CORD_Z + 1], [6, WALL_Y - 0.5, 13], "cord")]


def wall_on_hook():
    return upright(9.75, WALL_Y + 0.4, WALL_Z - 0.3) + cord_u(11, WALL_Y)


def wall_off_hook():
    """Somebody is talking: the handset hangs low and to the side on its cord, and the cradle is bare."""
    return upright(11.75, 1, WALL_Z - 0.3) + cord_u(13, 1)


def wall_lamp(model, texture, elements):
    path = f"block/lights/{texture}"
    write_model(f"block/lights/{model}", {"particle": path, "lamp": path}, elements)


def wall_models():
    """Writes the wall models and gives their (model, condition) pairs for the block state."""
    write_model("block/phone_wall", BLOCK_TEXTURES, wall_body())
    write_model("block/phone_wall_handset_on", BLOCK_TEXTURES, wall_on_hook())
    write_model("block/phone_wall_handset_off", BLOCK_TEXTURES, wall_off_hook())

    def face(x0, x1, t0, t1, out, uv):
        z = WALL_Z - out - LIFT
        return on_face("north", [x0, WALL_Y + t0, z], [x1, WALL_Y + t1, z], uv)

    x0, x1, t0, t1 = SCREEN
    for name in ("ringing", "screen", "active"):
        elements = [face(x0, x1, t0, t1, 0.45, [0, 0, 14, 6])]
        if name == "ringing":
            elements += [face(x, x + KEY_W, t, t + KEY_D, 0.75, [15, 0, 16, 1]) for x, t in KEYS]
        wall_lamp(f"phone_wall_{name}", f"phone_{name}", elements)
    wall_lamp("phone_wall_notice", "phone_notice", [face(*NOTICE, *LAMP_T, 0.2, [0, 0, 2, 1])])
    for state in STATES:
        wall_lamp(f"phone_wall_{state}", f"phone_{state}", [face(*STATUS, *LAMP_T, 0.2, [0, 0, 2, 1])])
    choices = [("phone_wall", {}), ("phone_wall_handset_on", {"call": "idle|ringing"}),
               ("phone_wall_handset_off", {"call": "active"}),
               ("lights/phone_wall_ringing", {"call": "ringing"}),
               ("lights/phone_wall_screen", {"call": "idle", "lights": "idle|busy"}),
               ("lights/phone_wall_active", {"call": "active", "lights": "idle|busy"}),
               ("lights/phone_wall_notice", {"notice": "true"})]
    return choices + [(f"lights/phone_wall_{state}", {"lights": state}) for state in STATES]


# ---- items ----

def handset_elements():
    """The handset alone and a little exaggerated, as a picture of one: big round ear and mouth pieces and a grip
    bowed over them. Its length runs along x, the cups down, and the middle of its grip is the model's middle."""
    e = []
    for a, inner in ((1.5, 2.75), (10, 10)):
        e.append(box([a, 4.25, 5.5], [a + 4.5, 6.75, 10.5], "cup", per={"up": "top", "south": "cup"}))
        e.append(box([a + 0.5, 3.5, 6], [a + 4, 4.25, 10], "cup", per={"down": "holes"},
                     faces=("down", "north", "south", "west", "east")))
        e.append(box([inner, 6.75, 6.25], [inner + 3.25, 7.5, 9.75], "receiver",
                     faces=("north", "south", "west", "east", "up"), per={"south": "top"}))
    e.append(box([3.25, 7.5, 6.5], [12.75, 9.5, 9.5], "receiver", per={"up": "top", "south": "top"}))
    for element in e:
        if element["to"][1] in (6.75, 9.5):                      # the two ends and the grip over them
            lit_edge(element)
    e.append(box([5.5, 9.5, 7.5], [10.5, 9.75, 8.5], "trim", tint=1, faces=("up", "north", "south", "west", "east")))
    return e


def lit_edge(element):
    """The south face takes the lit texture, its light row along the face's upper side."""
    (x0, y0), (x1, y1) = element["from"][:2], element["to"][:2]
    element["faces"]["south"] = {"texture": "#edge", "uv": [0, 0, x1 - x0, y1 - y0]}


def gui(rotation, scale, translation):
    return {"rotation": rotation, "scale": [scale] * 3, "translation": translation}


def item_models():
    silent = [e for e in on_cradle() if "#cord" not in str(e["faces"])]
    write_model("item/phone", {**BLOCK_TEXTURES, "screen": "block/lights/phone_screen"}, body() + silent,
                display={"gui": gui([30, 205, 0], 0.75, [0, 2.25, 0])})
    write_model("item/handset", BLOCK_TEXTURES, handset_elements(), parent="minecraft:block/block", display={
        "gui": gui([10, -12, 45], 1.15, [0, 0, 0]),
        "ground": gui([0, 0, 0], 0.55, [0, 2, 0]),
        "fixed": gui([0, 180, 45], 1.0, [0, 0, 0]),
        # by the grip in the fist, the ends showing above and below it, the cups towards the body
        "thirdperson_righthand": {"rotation": [40, 0, 90], "translation": [0, -1.5, 2], "scale": [0.55] * 3},
        "firstperson_righthand": {"rotation": [0, -25, 55], "translation": [0, 3.5, 0], "scale": [0.45] * 3},
        "head": gui([0, 90, 0], 1.0, [6, 0, 0])})
    path = ASSETS / "models/item/handset.json"          # lit from the front, as a picture in a slot is
    path.write_text(json.dumps({"gui_light": "front", **json.loads(path.read_text())}, indent=1) + "\n")


def main():
    textures()
    write_model("block/phone", BLOCK_TEXTURES, body())
    write_model("block/phone_handset_on", BLOCK_TEXTURES, on_cradle())
    write_model("block/phone_handset_off", BLOCK_TEXTURES, off_cradle())
    lamps()
    item_models()
    choices = [("phone", {}), ("phone_handset_on", {"call": "idle|ringing"}),
               ("phone_handset_off", {"call": "active"}),
               ("lights/phone_ringing", {"call": "ringing"}),
               ("lights/phone_screen", {"call": "idle", "lights": "idle|busy"}),
               ("lights/phone_active", {"call": "active", "lights": "idle|busy"}),
               ("lights/phone_notice", {"notice": "true"})]
    choices += [(f"lights/phone_{state}", {"lights": state}) for state in STATES]
    facing_states("phone", [(model, {"wall": "false", **when}) for model, when in choices]
                  + [(model, {"wall": "true", **when}) for model, when in wall_models()])
    for stale in ("models/block/phone_ringing.json", "textures/block/phone_top.png",
                  "textures/block/phone_top_ringing.png", "textures/block/phone_side.png",
                  "textures/block/phone_handset.png", "textures/item/handset.png"):
        (ASSETS / stale).unlink(missing_ok=True)


if __name__ == "__main__":
    main()

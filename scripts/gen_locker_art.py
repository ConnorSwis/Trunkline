#!/usr/bin/env python3
"""The pickup locker: six doors in two rows, numbered 1 to 6, one lamp per door. Usage: gen_locker_art.py

Facing north. Door 1 is at the top on the player's left (high x). The doors sit back in their frame, each with a
handle, a number plate and a lamp above it in the frame; the status lamp is in the bottom rail.
"""
from gen_end_lib import (ASSETS, STATES, box, facing_states, lamp_model, on_face, paint, rgb, save, solid,
                         status_textures, write_model)

LIFT = 0.06
# (x0, y0) of each 4 by 6 door, in the order of the slots.
DOORS = [(x, y) for y in (8, 1) for x in (11, 6, 1)]
DIGITS = {1: (".#.", "##.", ".#.", ".#.", "###"), 2: ("##.", "..#", ".#.", "#..", "###"),
          3: ("##.", "..#", ".#.", "..#", "##."), 4: ("#.#", "#.#", "###", "..#", "..#"),
          5: ("###", "#..", "##.", "..#", "##."), 6: (".##", "#..", "###", "#.#", "###")}


def plate_uv(number):
    u, v = (number - 1) % 3 * 5, (number - 1) // 3 * 7
    return [u, v, u + 5, v + 7]


def sheet_metal():
    picture = solid(rgb(0x7F899A))
    for i, colour in ((0, rgb(0x99A3B4)), (15, rgb(0x4A5262))):
        paint(picture, 0, i, 16, 1, colour)
    return picture


def recess(picture, u, v, width, height):
    """A panel pressed into the metal: shadow along its top and left, light along its bottom and right."""
    paint(picture, u, v, width, height, rgb(0x6D7788))
    paint(picture, u, v, width, 1, rgb(0x474F5E))
    paint(picture, u, v, 1, height, rgb(0x525A6A))
    paint(picture, u, v + height - 1, width, 1, rgb(0xA6B0C2))
    paint(picture, u + width - 1, v + 1, 1, height - 1, rgb(0x97A1B3))


def rivet(picture, u, v):
    picture[v][u] = rgb(0xC2CBDA)
    if v < 15:
        picture[v + 1][u] = rgb(0x474F5E)


def textures():
    # Sides: 15 columns are seen, column 0 at the front. A hinge line there, then a pressed-in panel.
    side = sheet_metal()
    paint(side, 1, 1, 1, 14, rgb(0x4A5262))
    for v in (2, 7, 11):
        paint(side, 1, v, 1, 3, rgb(0xB4BECF))
        paint(side, 1, v + 2, 1, 1, rgb(0x2F3541))
    recess(side, 3, 2, 10, 12)
    for v in (5, 7, 9):
        paint(side, 5, v, 6, 1, rgb(0x3E4554))
        paint(side, 5, v + 1, 6, 1, rgb(0x8B95A7))
    save("block/locker_side", side)

    back = sheet_metal()
    recess(back, 2, 2, 12, 5)
    recess(back, 2, 9, 12, 5)
    for u, v in ((1, 1), (14, 1), (1, 8), (14, 8), (1, 14), (14, 14)):
        rivet(back, u, v)
    paint(back, 6, 11, 4, 1, rgb(0x2F3541))                    # the line socket
    save("block/locker_back", back)

    top = sheet_metal()
    recess(top, 3, 3, 10, 10)
    for u, v in ((1, 1), (14, 1), (1, 14), (14, 14), (7, 1), (7, 14)):
        rivet(top, u, v)
    save("block/locker_top", top)

    # The frame's front, texel for pixel: u = 16 - x, v = 16 - y. The dark sockets of the lamps are painted on.
    frame = solid(rgb(0x4C5464))
    paint(frame, 0, 15, 16, 1, rgb(0x353C49))
    for x, y in DOORS:
        paint(frame, 16 - x - 3, 16 - (y + 7), 2, 1, rgb(0x161A21))
    paint(frame, 7, 15, 2, 1, rgb(0x161A21))
    save("block/locker_frame", frame)

    door = solid(rgb(0xDADADA))                                # greyscale: tintindex 1
    paint(door, 0, 0, 4, 1, rgb(0xF4F4F4))
    paint(door, 0, 0, 1, 6, rgb(0xEEEEEE))
    paint(door, 3, 0, 1, 6, rgb(0xC4C4C4))
    paint(door, 1, 5, 2, 1, rgb(0x70747A))                     # an air slit under the plate
    save("block/locker_door", door)

    trim = solid(rgb(0xE4E4E4))
    save("block/locker_trim", trim)
    handle = solid(rgb(0xE6EAF0))
    save("block/locker_handle", handle)

    plates = solid(rgb(0xF2F0E6))
    for number, rows in DIGITS.items():
        u, v = plate_uv(number)[:2]
        for j, row in enumerate(rows):
            for i, mark in enumerate(row):
                if mark == "#":
                    plates[v + 1 + j][u + 1 + i] = rgb(0x1B1F27)
    save("block/locker_plates", plates)


TEXTURES = {"particle": "block/locker_side", "side": "block/locker_side", "back": "block/locker_back", "top": "block/locker_top",
            "frame": "block/locker_frame", "door": "block/locker_door",
            "handle": "block/locker_handle", "trim": "block/locker_trim", "plates": "block/locker_plates"}


def body():
    e = [box([0, 0, 1], [16, 16, 16], "side", per={"up": "top", "down": "top", "north": "frame", "south": "back",
                                                  "west": ("side", [0, 0, 15, 16]), "east": ("side", [15, 0, 0, 16])})]
    # the frame: three rails and, between them, four posts per row of doors
    for y0, y1 in ((0, 1), (7, 8), (14, 15)):
        e.append(box([0, y0, 0], [16, y1, 1], "frame", faces=("up", "down", "north", "west", "east")))
    e.append(box([0, 15, 0], [16, 16, 1], "trim", faces=("up", "north", "west", "east"), tint=1))
    for y0 in (1, 8):
        for x0 in (0, 5, 10, 15):
            e.append(box([x0, y0, 0], [x0 + 1, y0 + 6, 1], "frame", faces=("north", "west", "east")))
    for number, (x, y) in enumerate(DOORS, 1):
        e.append(box([x, y, 0.6], [x + 4, y + 6, 1], "door", faces=("north",), tint=1,
                     uv={"north": [0, 0, 4, 6]}))
        e.append(box([x + 1.25, y + 1.75, 0.55], [x + 3.75, y + 5.25, 0.6], "plates", faces=("north",),
                     uv={"north": plate_uv(number)}))
        e.append(box([x + 0.25, y + 1.75, 0], [x + 0.75, y + 4.25, 0.6], "handle",
                     faces=("up", "down", "north", "west", "east")))
    return e


def lamps():
    used = solid((0, 0, 0, 0))
    paint(used, 0, 0, 2, 1, rgb(0x8CF0FF))
    save("block/lights/pickup_locker_used", used)
    for number, (x, y) in enumerate(DOORS, 1):
        lamp_model(f"pickup_locker_s{number}", "pickup_locker_used",
                   [on_face("north", [x + 1, y + 6, -LIFT], [x + 3, y + 7, -LIFT], [0, 0, 2, 1])])
    status_textures("pickup_locker", [(0, 0), (1, 0)], [(0, 0), (1, 0)])
    for state in STATES:
        lamp_model(f"pickup_locker_{state}", f"pickup_locker_{state}",
                   [on_face("north", [7, 0, -LIFT], [9, 1, -LIFT], [0, 0, 2, 1])])


def main():
    textures()
    write_model("block/pickup_locker", TEXTURES, body())
    lamps()
    write_model("item/pickup_locker", TEXTURES, body())
    choices = [("pickup_locker", {})]
    choices += [(f"lights/pickup_locker_s{n}", {f"s{n}": "true"}) for n in range(1, 7)]
    choices += [(f"lights/pickup_locker_{state}", {"lights": state}) for state in STATES]
    facing_states("pickup_locker", choices)
    (ASSETS / "textures/block/locker_front.png").unlink(missing_ok=True)


if __name__ == "__main__":
    main()

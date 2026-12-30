#!/usr/bin/env python3
"""The fax machine: textures, block models, lamps, block state and item model. Usage: gen_fax_art.py

Facing north: the output tray sticks out in front, the paper feed stands at the back.
"""
from gen_end_lib import (ASSETS, GREEN, STATES, box, facing_states, lamp_model, on_face, paint, rgb, save, solid,
                         status_textures, write_model)

LIFT = 0.06
TILT = ("x", 22.5, [8, 7, 13])
SIDES = ("up", "north", "south", "west", "east")


def textures():
    shell = solid(rgb(0xC3C6CC))
    paint(shell, 0, 11, 16, 1, rgb(0x9CA1AB))                 # the seam between lid and body (y = 4..5)
    save("block/fax_shell", shell)
    lid = solid(rgb(0xD5D8DD))
    save("block/fax_lid", lid)
    dark = solid(rgb(0x39404E))
    paint(dark, 0, 15, 16, 1, rgb(0x2A2F3A))
    save("block/fax_base", dark)
    panel = solid(rgb(0x4A5363))
    save("block/fax_panel", panel)
    save("block/fax_slot", solid(rgb(0x14161C)))
    key = solid(rgb(0xE8EBF0))
    save("block/fax_key", key)
    screen = solid(rgb(0x10262A))
    save("block/fax_screen", screen)
    trim = solid(rgb(0xD8D8D8))                                # greyscale: tintindex 1
    paint(trim, 0, 11, 16, 1, rgb(0xEEEEEE))
    save("block/fax_trim", trim)
    paper = solid(rgb(0xF6F4EC))
    save("block/fax_paper", paper)
    printed = solid(rgb(0xF6F4EC))
    for v, width in ((1, 6), (3, 7), (5, 5), (7, 7), (9, 6), (11, 4), (13, 7)):
        paint(printed, 5, v, width, 1, rgb(0x6E6C66))
    paint(printed, 5, 1, 3, 1, rgb(0x3068B0))
    save("block/fax_printed", printed)


TEXTURES = {"particle": "block/fax_shell", "shell": "block/fax_shell", "lid": "block/fax_lid",
            "base": "block/fax_base", "panel": "block/fax_panel", "slot": "block/fax_slot", "key": "block/fax_key",
            "screen": "block/fax_screen", "trim": "block/fax_trim", "paper": "block/fax_paper",
            "printed": "block/fax_printed"}


def key_places():
    return [(x, z) for z in (5.5, 7, 8.5) for x in (2.5, 4, 5.5)]


def body():
    e = [box([1, 0, 4], [15, 2, 15], "base"),
         box([1, 2, 4], [15, 5, 15], "shell", per={"up": "lid"}, faces=("up", "north", "south", "west", "east")),
         box([1, 3.75, 3.75], [15, 4.25, 4], "trim", faces=("north", "up", "down", "west", "east"), tint=1),
         # where the pages come out
         box([3.5, 2.25, 3.9], [12.5, 3.25, 4], "slot", faces=("north", "up", "down", "west", "east"))]
    # cooling slits and the line socket at the back
    for y in (3, 4):
        e.append(box([7, y, 15], [13, y + 0.5, 15.1], "slot", faces=("south", "up", "down", "west", "east")))
    e.append(box([2.5, 2.5, 15], [4.5, 4.5, 15.1], "slot", faces=("south", "up", "down", "west", "east")))
    # the output tray
    e.append(box([3, 1.25, 0], [13, 1.75, 4], "panel"))
    for x in (3, 12.5):
        e.append(box([x, 1.75, 0], [x + 0.5, 2.5, 3.75], "base"))
    e.append(box([3.5, 1.75, 0], [12.5, 2.25, 0.5], "base"))
    # the lid's raised back with the feed slot, and the paper rest behind it
    e.append(box([1, 5, 10.5], [15, 7, 15], "lid", per={"north": "shell"}))
    e.append(box([3.5, 7, 12.25], [12.5, 7.25, 13.25], "slot", faces=SIDES))
    e.append(box([4, 7, 13.75], [12, 12, 14.25], "base", rot=TILT))
    e.append(box([3.25, 7, 13], [4, 8.5, 14.25], "base", rot=TILT))
    e.append(box([12, 7, 13], [12.75, 8.5, 14.25], "base", rot=TILT))
    # key panel on the right, display on the left, the start key in the machine's colour
    e.append(box([2, 5, 5], [7, 5.25, 10], "panel", faces=SIDES))
    for x, z in key_places():
        e.append(box([x, 5.25, z], [x + 1, 5.75, z + 1], "key", faces=SIDES))
    e.append(box([8, 5, 5.5], [14, 5.5, 9], "panel", faces=SIDES))
    e.append(box([8.5, 5.5, 6], [13.5, 5.55, 7.5], "screen", faces=("up",), uv={"up": [0, 0, 5, 2]}))
    e.append(box([8.5, 5.5, 7.75], [11, 5.9, 8.75], "trim", faces=SIDES, tint=1))
    e.append(box([11.75, 5.5, 7.75], [13.5, 5.75, 8.75], "key", faces=SIDES))
    return e


def paper():
    """Blank paper standing in the feed."""
    return [box([4.5, 7, 13.25], [11.5, 14, 13.7], "paper", rot=TILT)]


def tray():
    """A printed page lying in the output tray, its end still in the slot."""
    return [box([4, 1.75, 0.75], [12, 2.1, 3.9], "paper", faces=("up", "north", "south", "west", "east"),
                per={"up": ("printed", [4, 0, 12, 3.15])}),
            box([4, 2.1, 2.75], [12, 2.3, 3.9], "paper", faces=("up", "north", "west", "east"),
                per={"up": ("printed", [4, 5, 12, 6.15])})]


def lamps():
    ink, teal = rgb(0x14433C), rgb(0x7FE0C8)

    def screen(text):
        picture = solid((0, 0, 0, 0))
        paint(picture, 0, 0, 5, 2, teal)
        for u, v in text:
            picture[v][u] = ink
        return picture

    def display(name, frames, frametime):
        save(f"block/lights/{name}", frames, frametime)
        lamp_model(name, name, [on_face("up", [8.5, 5.55 + LIFT, 6], [13.5, 5.55 + LIFT, 7.5], [0, 0, 5, 2])])

    display("fax_ready", [screen([(0, 0), (1, 0), (2, 0), (4, 0), (0, 1), (1, 1)])], None)
    # a bar running across the display while a page moves
    display("fax_working", [screen([(u, 1) for u in range(n + 1)] + [(0, 0), (2, 0), (4, 0)])
                            for n in range(5)], 5)

    status_textures("fax_machine", [(0, 0), (1, 0)], [(0, 0), (1, 0)])
    for state in STATES:
        lamp_model(f"fax_machine_{state}", f"fax_machine_{state}",
                   [on_face("up", [11.5, 7 + LIFT, 11], [13.5, 7 + LIFT, 12], [0, 0, 2, 1]),
                    on_face("north", [12, 2.25, 4 - LIFT], [14, 3.25, 4 - LIFT], [0, 0, 2, 1])])

    # the tray's own lamp: a page is waiting
    ready = solid((0, 0, 0, 0))
    paint(ready, 0, 0, 1, 1, GREEN)
    save("block/lights/fax_waiting", ready)
    lamp_model("fax_waiting", "fax_waiting",
               [on_face("north", [2, 2.25, 4 - LIFT], [3, 3.25, 4 - LIFT], [0, 0, 1, 1])])


def main():
    textures()
    write_model("block/fax_machine", TEXTURES, body())
    write_model("block/fax_machine_paper", TEXTURES, paper())
    write_model("block/fax_machine_tray", TEXTURES, tray())
    lamps()
    write_model("item/fax_machine", TEXTURES, body() + paper(),
                display={"gui": {"rotation": [30, 205, 0], "translation": [0, 1, 0], "scale": [0.66] * 3}})
    choices = [("fax_machine", {}), ("fax_machine_paper", {"paper": "true"}),
               ("fax_machine_tray", {"tray": "true"}), ("lights/fax_waiting", {"tray": "true"}),
               ("lights/fax_ready", {"lights": "idle"}), ("lights/fax_working", {"lights": "busy"})]
    choices += [(f"lights/fax_machine_{state}", {"lights": state}) for state in STATES]
    facing_states("fax_machine", choices)
    for stale in ("textures/block/fax_top.png", "textures/block/fax_side.png"):
        (ASSETS / stale).unlink(missing_ok=True)


if __name__ == "__main__":
    main()

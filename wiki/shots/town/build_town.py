"""The town behind the wiki's and website's pictures: ground, streets, buildings, furniture, lights and trees of the
showcase town of an earlier version, without its network blocks (each picture places today's). `build(place)` only
places blocks. Coordinates: +x east, +z south, y=-1 the ground, y=0 the first air. Not part of the mod.
"""
import json
import random

# Signs which name a place are kept; the others (passwords, numbers, prices of the old demonstration) are not.
NAMES = ("Maple Town", "Coppertree Bank", "Bell Telephone", "Skyline Internet", "Maple Town Hall", "Lantern Shop",
         "Inkwell", "The Harbor Cafe", "Alice's home", "Bob's home", "Town Square")


# ---------------------------------------------------------------------------- helpers

class Town:
    def __init__(self, place):
        self.place = place

    def set(self, x, y, z, block):
        self.place(x, y, z, block)

    def box(self, x1, y1, z1, x2, y2, z2, block):
        self.place(x1, y1, z1, block, (x2, y2, z2))

    def walls(self, x1, z1, x2, z2, y1, y2, block):
        self.box(x1, y1, z1, x2, y2, z1, block)
        self.box(x1, y1, z2, x2, y2, z2, block)
        self.box(x1, y1, z1, x1, y2, z2, block)
        self.box(x2, y1, z1, x2, y2, z2, block)

    # Panes, bars and fences do not connect by themselves when set by command, so the sides are given.
    def row(self, x1, x2, y1, y2, z, block):
        self.box(x1, y1, z, x2, y2, z, f"{block}[east=true,west=true]")

    def column(self, x, y1, y2, z1, z2, block):
        self.box(x, y1, z1, x, y2, z2, f"{block}[north=true,south=true]")

    def sign(self, x, y, z, facing, lines, wood="dark_oak", color="white", glow=True):
        if not any(line in NAMES for line in lines):
            return
        messages = [json.dumps({"text": line}) for line in (list(lines) + [""] * 4)[:4]]
        inner = ",".join("'" + m.replace("\\", "\\\\").replace("'", "\\'") + "'" for m in messages)
        self.set(x, y, z, f"minecraft:{wood}_wall_sign[facing={facing}]"
                          f"{{front_text:{{has_glowing_text:{int(glow)}b,color:\"{color}\",messages:[{inner}]}},is_waxed:1b}}")

    def door(self, x, z, wood, facing):
        for y, half in ((0, "lower"), (1, "upper")):
            self.set(x, y, z, f"minecraft:{wood}_door[half={half},facing={facing},hinge=left]")

    def lantern(self, x, y, z, hanging=True):
        self.set(x, y, z, f"minecraft:lantern[hanging={'true' if hanging else 'false'}]")

    def pot(self, x, y, z, plant):
        self.set(x, y, z, f"minecraft:potted_{plant}")

    def table(self, x, z, top="minecraft:spruce_pressure_plate", leg="minecraft:spruce_fence", y=0):
        self.set(x, y, z, leg)
        self.set(x, y + 1, z, top)

    def chair(self, x, z, back, wood="spruce", y=0):
        """A stair whose back is towards `back`."""
        self.set(x, y, z, f"minecraft:{wood}_stairs[facing={back}]")

    def lamp(self, x, z):
        self.set(x, 0, z, "minecraft:polished_blackstone_wall")
        self.box(x, 1, z, x, 2, z, "minecraft:dark_oak_fence")
        self.lantern(x, 3, z, hanging=False)

    def tree(self, x, z, height=4, kind="oak"):
        top = height - 1
        leaves = f"minecraft:{kind}_leaves[persistent=true]"
        self.box(x - 2, top - 1, z - 1, x + 2, top, z + 1, leaves)
        self.box(x - 1, top - 1, z - 2, x + 1, top, z + 2, leaves)
        self.box(x - 1, top + 1, z - 1, x + 1, top + 1, z + 1, leaves)
        self.box(x, top + 2, z - 1, x, top + 2, z + 1, leaves)
        self.box(x - 1, top + 2, z, x + 1, top + 2, z, leaves)
        log = "cherry_log" if kind == "cherry" else f"{kind}_log"
        self.box(x, -1, z, x, top + 1, z, f"minecraft:{log}")
        self.set(x, -1, z, "minecraft:rooted_dirt")

    def bush(self, x, z, kind="azalea"):
        self.set(x, 0, z, f"minecraft:{kind}_leaves[persistent=true]")

    def flowers(self, cells):
        kinds = ("poppy", "cornflower", "oxeye_daisy", "allium", "azure_bluet", "dandelion", "red_tulip")
        for x, z in cells:
            self.set(x, 0, z, f"minecraft:{kinds[(x * 3 + z * 5) % len(kinds)]}")

    def gable_front(self, x1, x2, z1, z2, roof, gable, ridge):
        """A roof whose gables face north and south; overhangs by one block at both gables."""
        half = (x2 - x1) // 2
        for i in range(half + 1):
            y = 4 + i
            if x1 + i < x2 - i:
                self.box(x1 + i, y, z1 - 1, x1 + i, y, z2 + 1, f"minecraft:{roof}_stairs[facing=east]")
                self.box(x2 - i, y, z1 - 1, x2 - i, y, z2 + 1, f"minecraft:{roof}_stairs[facing=west]")
                if x2 - x1 - 2 * i > 1 and i:
                    for z in (z1, z2):
                        self.box(x1 + i + 1, y, z, x2 - i - 1, y, z, gable)
            else:
                self.box(x1 + i, y, z1 - 1, x1 + i, y, z2 + 1, ridge)

    def gable_side(self, x1, x2, z1, z2, roof, gable, ridge):
        """A roof whose ridge runs east to west, gables on the side walls; overhangs front and back."""
        low, high = z1 - 1, z2 + 1
        i = 0
        while low + i <= high - i:
            y = 4 + i
            if low + i < high - i:
                self.box(x1, y, low + i, x2, y, low + i, f"minecraft:{roof}_stairs[facing=south]")
                self.box(x1, y, high - i, x2, y, high - i, f"minecraft:{roof}_stairs[facing=north]")
                if high - low - 2 * i > 1 and i:
                    for x in (x1, x2):
                        self.box(x, y, low + i + 1, x, y, high - i - 1, gable)
            else:
                self.box(x1, y, low + i, x2, y, low + i, ridge)
            i += 1

    def shell(self, x1, z1, x2, z2, wall, floor, ceiling, base=None, corner=None):
        self.box(x1, -1, z1, x2, -1, z2, floor)
        self.walls(x1, z1, x2, z2, 0, 3, wall)
        if base:
            self.walls(x1, z1, x2, z2, 0, 0, base)
        self.box(x1, 4, z1, x2, 4, z2, ceiling)
        if corner:
            for x in (x1, x2):
                for z in (z1, z2):
                    self.box(x, 0, z, x, 4, z, corner)

    def ceiling_lights(self, xs, zs, block="minecraft:ochre_froglight"):
        for x in xs:
            for z in zs:
                self.set(x, 4, z, block)


# ---------------------------------------------------------------------------- ground and street

def ground(t):
    # Road, sidewalks and the dashed centre line.
    t.box(-6, -1, 18, 94, -1, 22, "minecraft:gray_concrete")
    for x in range(-6, 93, 5):
        t.box(x, -1, 20, x + 2, -1, 20, "minecraft:yellow_concrete")
    for z in (17, 23):
        t.box(-6, -1, z, 94, -1, z, "minecraft:polished_andesite")
    # Crossings in front of the busy doors.
    for x in (23, 37, 56):
        for z in (18, 20, 22):
            t.box(x, -1, z, x + 1, -1, z, "minecraft:white_concrete")
    # Lanes between the plots, with a gravel path behind each row.
    for x in (14, 15, 29, 50, 51, 64, 65, 70, 71):
        if x in (14, 15):
            t.box(x, -1, 4, x, -1, 16, "minecraft:dirt_path")
    t.box(49, -1, 4, 50, -1, 16, "minecraft:dirt_path")
    t.box(63, -1, 24, 64, -1, 37, "minecraft:dirt_path")
    t.box(46, -1, 24, 47, -1, 38, "minecraft:dirt_path")
    t.box(0, -1, 2, 71, -1, 2, "minecraft:dirt_path")


def street_furniture(t):
    for x in (-2, 14, 31, 49, 70, 89):
        t.lamp(x, 17)
    for x in (0, 15, 29, 46, 64, 80, 90):
        t.lamp(x, 23)
    for x in (33, 47, 82):
        t.set(x, 0, 23, "minecraft:spruce_stairs[facing=south]")
    # Welcome boards at both ends of the street.
    for x, facing in ((-5, "west"), (93, "east")):
        t.box(x, 0, 24, x, 1, 24, "minecraft:stripped_dark_oak_log")
        t.sign(x - 1 if facing == "west" else x + 1, 1, 24, facing, ["", "Maple Town", "on Trunkline"])


# ---------------------------------------------------------------------------- north row

def bank(t):
    t.shell(2, 4, 12, 16, "minecraft:smooth_sandstone", "minecraft:polished_diorite", "minecraft:smooth_quartz",
            base="minecraft:polished_andesite", corner="minecraft:quartz_pillar")
    for x in range(3, 12):
        for z in range(11, 16):
            if (x + z) % 2:
                t.set(x, -1, z, "minecraft:polished_andesite")
    # Portico: columns on the pavement, a frieze and the copper gable.
    for x in (2, 4, 8, 10, 12):
        t.set(x, 0, 17, "minecraft:smooth_quartz")
        t.box(x, 1, 17, x, 2, 17, "minecraft:quartz_pillar")
        t.set(x, 3, 17, "minecraft:chiseled_quartz_block")
    t.box(2, 4, 17, 12, 4, 17, "minecraft:smooth_quartz")
    t.gable_front(2, 12, 4, 16, "waxed_oxidized_cut_copper", "minecraft:smooth_sandstone",
                  "minecraft:waxed_oxidized_cut_copper")
    t.set(7, 6, 16, "minecraft:emerald_block")
    for x, y in ((6, 6), (8, 6), (7, 7), (7, 5)):
        t.set(x, y, 16, "minecraft:chiseled_quartz_block")
    t.door(6, 16, "dark_oak", "south")
    t.sign(6, 2, 17, "south", ["", "Coppertree Bank", "emeralds"])
    for x in (3, 9, 10, 11):
        t.row(x, x, 1, 2, 16, "minecraft:glass_pane")
    for x in (3, 9, 11):
        t.set(x, 0, 17, "minecraft:flowering_azalea_leaves[persistent=true]")
    for z in (7, 12):
        for x in (2, 12):
            t.column(x, 1, 2, z, z + 1, "minecraft:glass_pane")
    # The teller's counter with bars, open where the computer is.
    t.box(3, 0, 10, 11, 0, 10, "minecraft:quartz_slab")
    for x1, x2 in ((3, 5), (9, 11)):
        t.box(x1, 0, 10, x2, 0, 10, "minecraft:smooth_quartz")
        t.row(x1, x2, 1, 2, 10, "minecraft:iron_bars")
    for x in (5, 9):
        t.box(x, 0, 10, x, 3, 10, "minecraft:quartz_pillar")
    t.box(6, 3, 10, 8, 3, 10, "minecraft:quartz_slab[type=top]")
    # The vault behind it.
    t.box(3, -1, 5, 11, -1, 9, "minecraft:polished_deepslate")
    t.walls(2, 4, 12, 10, -1, -1, "minecraft:deepslate_tiles")
    t.box(3, 0, 4, 11, 2, 4, "minecraft:polished_deepslate")
    t.box(9, 0, 5, 9, 3, 5, "minecraft:gilded_blackstone")
    t.box(10, 0, 6, 11, 0, 7, "minecraft:emerald_block")
    t.set(11, 1, 6, "minecraft:emerald_block")
    t.box(11, 0, 8, 11, 0, 9, "minecraft:gold_block")
    t.set(11, 1, 8, "minecraft:gold_block")
    for z in (6, 7):
        t.set(3, 0, z, "minecraft:barrel[facing=up]")
    t.set(3, 1, 6, "minecraft:barrel[facing=east]")
    # Lobby: rug, waiting bench, plants, deposit slips desk.
    t.box(5, 0, 12, 7, 0, 15, "minecraft:green_carpet")
    for z in (12, 13, 14):
        t.chair(11, z, "east", "dark_oak")
    t.pot(3, 1, 15, "fern")
    t.set(3, 0, 15, "minecraft:smooth_quartz")
    t.pot(11, 1, 15, "fern")
    t.set(11, 0, 15, "minecraft:smooth_quartz")
    t.set(3, 0, 12, "minecraft:lectern[facing=east]")
    t.ceiling_lights((4, 10), (6, 9, 13), "minecraft:pearlescent_froglight")
    t.ceiling_lights((7,), (8, 11, 14), "minecraft:pearlescent_froglight")
    for x in (5, 9):
        t.lantern(x, 2, 17)


def bell(t):
    t.shell(16, 4, 30, 16, "minecraft:bricks", "minecraft:birch_planks", "minecraft:smooth_stone",
            base="minecraft:stone_bricks", corner="minecraft:polished_andesite")
    # Piers on the street face and a stone cornice.
    for x in (16, 21, 25, 30):
        t.box(x, 0, 17, x, 0, 17, "minecraft:stone_bricks")
        t.box(x, 1, 17, x, 3, 17, "minecraft:brick_wall[up=true]")
    t.box(16, 4, 17, 30, 4, 17, "minecraft:stone_brick_stairs[facing=north,half=top]")
    t.walls(16, 4, 30, 16, 4, 4, "minecraft:stone_bricks")
    # Parapet.
    for z in (4, 16):
        t.box(16, 5, z, 30, 5, z, "minecraft:brick_wall[east=low,west=low,up=true]")
    for x in (16, 30):
        t.box(x, 5, 5, x, 5, 15, "minecraft:brick_wall[north=low,south=low,up=true]")
    for x in (16, 23, 30):
        t.set(x, 5, 16, "minecraft:polished_andesite")
        t.lantern(x, 6, 16, hanging=False)
    # Name board on the roof line.
    for x, word in ((22, "BELL"), (23, "TELEPHONE"), (24, "COMPANY")):
        t.set(x, 5, 16, "minecraft:blue_concrete")
        t.sign(x, 5, 17, "south", ["", word])
    # Arched windows.
    for x1 in (18, 26):
        t.row(x1, x1 + 2, 1, 2, 16, "minecraft:glass_pane")
        t.set(x1, 3, 16, "minecraft:stone_brick_stairs[facing=west,half=top]")
        t.set(x1 + 1, 3, 16, "minecraft:glass")
        t.set(x1 + 2, 3, 16, "minecraft:stone_brick_stairs[facing=east,half=top]")
        t.box(x1, 0, 17, x1 + 2, 0, 17, "minecraft:stone_brick_slab[type=top]")
    for z in (6, 11):
        for x in (16, 30):
            t.column(x, 1, 2, z, z + 2, "minecraft:glass_pane")
    t.door(23, 16, "spruce", "south")
    t.sign(23, 2, 17, "south", ["", "Bell Telephone"])
    t.lantern(22, 3, 17)
    t.lantern(24, 3, 17)
    # Exchange room: dark backboard with patch panels behind the machines.
    t.box(17, 0, 5, 25, 3, 5, "minecraft:polished_deepslate")
    for x in (19, 21, 23):
        t.box(x, 1, 5, x, 2, 5, "minecraft:chiseled_bookshelf[facing=south,slot_0_occupied=true,slot_2_occupied=true,"
                                "slot_4_occupied=true]")
    t.box(17, -1, 6, 25, -1, 9, "minecraft:gray_concrete")
    t.sign(17, 2, 6, "south", ["Exchange room", "DNS  web", "mail  PBX", ""], color="yellow")
    # Lobby with the public phone.
    t.box(27, 0, 13, 28, 0, 14, "minecraft:red_carpet")
    t.sign(29, 2, 15, "north", ["Public phone", "number 100", "dial 200", "for Bob"])
    for z in (13, 14):
        t.chair(17, z, "west", "spruce")
    t.table(17, 15)
    t.pot(17, 1, 12, "red_tulip")
    t.set(17, 0, 12, "minecraft:barrel[facing=up]")
    t.box(17, 0, 10, 17, 0, 11, "minecraft:spruce_slab[type=top]")
    t.lantern(17, 1, 10, hanging=False)
    t.ceiling_lights((19, 23, 27), (7, 13))
    t.ceiling_lights((21,), (10,))


def tower_dressing(t):
    """Lattice legs around the radio mast on Bell's roof; only corners, so the radio keeps free sides."""
    for x in (27, 29):
        for z in (7, 9):
            t.box(x, 5, z, x, 6, z, "minecraft:iron_bars")
            t.lantern(x, 7, z, hanging=False)
    t.box(17, 5, 6, 19, 5, 8, "minecraft:smooth_stone_slab")


def skyline(t):
    t.shell(32, 4, 48, 16, "minecraft:white_concrete", "minecraft:light_gray_concrete", "minecraft:white_concrete",
            base="minecraft:gray_concrete", corner="minecraft:gray_concrete")
    t.walls(32, 4, 48, 16, 4, 4, "minecraft:gray_concrete")
    for x in (32, 41, 43, 48):
        t.box(x, 0, 17, x, 0, 17, "minecraft:gray_concrete")
    # The gallery window, one glass front, and tall blue glass beside the door.
    t.box(33, 0, 16, 40, 2, 16, "minecraft:glass")
    t.box(33, 3, 16, 40, 3, 16, "minecraft:blue_concrete")
    t.box(44, 0, 16, 46, 3, 16, "minecraft:light_blue_stained_glass")
    t.door(42, 16, "iron", "south")
    t.set(43, 1, 17, "minecraft:stone_button[face=wall,facing=south]")
    t.set(41, 1, 15, "minecraft:stone_button[face=wall,facing=north]")
    t.sign(42, 2, 17, "south", ["", "Skyline Internet"], color="light_blue")
    for y, word in ((0, "copper"), (1, "fibre"), (2, "patch")):
        t.sign(41, y, 17, "south", ["", word, "<<<"], color="yellow")
    t.sign(44, 2, 17, "south", ["", "Skyline", "Wi-Fi plans"], color="light_blue")
    # A canopy over the pavement.
    t.box(32, 4, 17, 48, 4, 17, "minecraft:smooth_quartz_slab[type=top]")
    for z in (6, 10):
        for x in (32, 48):
            t.column(x, 1, 2, z, z + 2, "minecraft:light_blue_stained_glass_pane")
    t.row(36, 44, 1, 2, 4, "minecraft:light_blue_stained_glass_pane")
    # Roof: parapet, a band of skylight, air units and a dish.
    for z in (4, 16):
        t.box(32, 5, z, 48, 5, z, "minecraft:smooth_quartz_slab")
    for x in (32, 48):
        t.box(x, 5, 4, x, 5, 16, "minecraft:smooth_quartz_slab")
    t.box(36, 4, 12, 44, 4, 13, "minecraft:light_blue_stained_glass")
    for x in (34, 37):
        t.box(x, 5, 6, x + 1, 5, 7, "minecraft:light_gray_concrete")
        t.box(x, 6, 6, x + 1, 6, 7, "minecraft:iron_trapdoor[half=bottom]")
    t.box(45, 5, 7, 45, 6, 7, "minecraft:iron_bars")
    t.box(44, 7, 6, 46, 7, 8, "minecraft:smooth_quartz_slab")
    for x, z in ((43, 7), (47, 7), (45, 5), (45, 9)):
        t.set(x, 8, z, "minecraft:smooth_quartz_slab")
    t.set(45, 8, 7, "minecraft:lightning_rod")
    # Gallery behind the front window: a dark backboard and side cheeks, lamps above the runs.
    t.box(33, 0, 13, 40, 3, 13, "minecraft:deepslate_tiles")
    for x in (33, 40):
        t.box(x, 0, 14, x, 3, 15, "minecraft:deepslate_tiles")
    t.box(34, 3, 15, 39, 3, 15, "minecraft:deepslate_tiles")
    for x in (35, 36, 37, 38):
        t.set(x, 4, 14, "minecraft:sea_lantern")
        t.set(x, 4, 15, "minecraft:sea_lantern")
    # Core room furniture: a desk line and plants.
    for x in (33, 47):
        t.set(x, 0, 5, "minecraft:smooth_quartz")
        t.pot(x, 1, 5, "bamboo")
    t.box(46, 0, 9, 47, 0, 9, "minecraft:smooth_quartz_slab[type=top]")
    t.box(46, 1, 9, 46, 1, 9, "minecraft:flower_pot")
    t.chair(46, 10, "south", "birch")
    t.sign(47, 2, 14, "west", ["Core routers", "A north", "P paid Wi-Fi", "B south"], color="yellow")
    t.ceiling_lights((34, 40, 46), (6, 9), "minecraft:sea_lantern")
    t.ceiling_lights((46,), (14,), "minecraft:sea_lantern")


def town_hall(t):
    t.shell(52, 4, 68, 16, "minecraft:calcite", "minecraft:dark_oak_planks", "minecraft:spruce_planks",
            base="minecraft:stone_bricks", corner="minecraft:stripped_dark_oak_log")
    # Timber frame.
    for x in (55, 59, 61, 65):
        for z in (4, 16):
            t.box(x, 0, z, x, 3, z, "minecraft:stripped_dark_oak_log")
    for z in (8, 12):
        for x in (52, 68):
            t.box(x, 0, z, x, 3, z, "minecraft:stripped_dark_oak_log")
    for x in (52, 55, 59, 61, 65, 68):
        t.set(x, 0, 17, "minecraft:stone_bricks")
        t.box(x, 1, 17, x, 3, 17, "minecraft:dark_oak_fence")
    t.box(52, 4, 17, 68, 4, 17, "minecraft:dark_oak_slab[type=top]")
    t.gable_front(52, 68, 4, 16, "deepslate_tile", "minecraft:calcite", "minecraft:deepslate_tiles")
    # The gable: beams and a round window.
    for y in (5, 6, 7, 8, 9):
        t.set(60, y, 16, "minecraft:stripped_dark_oak_log")
    t.box(56, 6, 16, 64, 6, 16, "minecraft:stripped_dark_oak_log[axis=x]")
    t.box(59, 8, 16, 61, 9, 16, "minecraft:yellow_stained_glass")
    # Bell cupola on the ridge.
    t.box(59, 13, 9, 61, 13, 11, "minecraft:dark_oak_planks")
    for x in (59, 61):
        for z in (9, 11):
            t.box(x, 14, z, x, 15, z, "minecraft:dark_oak_fence")
    t.set(60, 15, 10, "minecraft:bell[attachment=ceiling]")
    t.box(59, 16, 9, 61, 16, 11, "minecraft:deepslate_tile_slab")
    t.set(60, 16, 10, "minecraft:deepslate_tiles")
    t.set(60, 17, 10, "minecraft:lightning_rod")
    t.set(60, 14, 10, "minecraft:air")
    # Door and windows.
    t.door(56, 16, "dark_oak", "south")
    t.sign(56, 2, 17, "south", ["", "Maple Town Hall"])
    t.lantern(56, 3, 17)
    for x1, x2 in ((53, 54), (57, 58), (62, 64), (66, 67)):
        t.row(x1, x2, 1, 2, 16, "minecraft:glass_pane")
        t.box(x1, 0, 17, x2, 0, 17, "minecraft:flowering_azalea_leaves[persistent=true]")
    for z in (6, 10, 14):
        for x in (52, 68):
            t.column(x, 1, 2, z - 1, z, "minecraft:glass_pane")
    # Records wall behind the servers, with a board over the desk line.
    t.box(53, 0, 5, 67, 2, 5, "minecraft:bookshelf")
    t.box(59, 0, 5, 63, 3, 5, "minecraft:stripped_dark_oak_log[axis=x]")
    t.sign(61, 2, 6, "south", ["Town records", "library  search", "board screen"], wood="spruce")
    t.box(53, -1, 6, 67, -1, 9, "minecraft:polished_andesite")
    # Members' desk, benches and banners.
    t.box(59, -1, 10, 61, -1, 15, "minecraft:red_wool")
    t.box(53, 0, 12, 54, 0, 12, "minecraft:dark_oak_slab[type=top]")
    t.lantern(53, 1, 12, hanging=False)
    t.chair(53, 11, "north", "dark_oak")
    t.set(55, 0, 12, "minecraft:lectern[facing=south]")
    for z in (13, 14):
        t.box(63, 0, z, 63, 0, z, "minecraft:air")
    for x in (62, 63, 64):
        t.chair(x, 14, "south", "spruce")
    t.sign(57, 2, 15, "north", ["Visitors:", "sign in as", "alice /", "maplewood1"], color="yellow")
    t.sign(64, 2, 15, "north", ["Town hall fax", "number 150", "Inkwell: 250"], wood="spruce")
    t.pot(67, 1, 15, "oxeye_daisy")
    t.set(67, 0, 15, "minecraft:barrel[facing=up]")
    t.pot(53, 1, 15, "cornflower")
    t.set(53, 0, 15, "minecraft:barrel[facing=up]")
    for x in (55, 65):
        t.set(x, 2, 6, "minecraft:red_wall_banner[facing=south]")
    t.ceiling_lights((55, 60, 65), (7, 10, 13))


def square(t):
    t.box(72, -1, 4, 86, -1, 16, "minecraft:stone_bricks")
    for x in range(72, 87):
        for z in range(4, 17):
            if (x in (74, 84) or z in (6, 14)):
                t.set(x, -1, z, "minecraft:polished_andesite")
    # Fountain. Its east wall stops short of the supplies chest (80, 12), which is opened from the south.
    t.box(75, 0, 9, 79, 0, 13, "minecraft:stone_bricks")
    t.box(76, 0, 10, 78, 0, 12, "minecraft:water")
    for x in (75, 79):
        for z in (9, 13):
            t.lantern(x, 1, z, hanging=False)
    t.box(77, 0, 11, 77, 1, 11, "minecraft:chiseled_stone_bricks")
    t.set(77, 2, 11, "minecraft:stone_brick_wall")
    t.set(77, 3, 11, "minecraft:sea_lantern")
    # Trees in planters, benches, the supplies and the Wi-Fi post.
    for x, z, kind in ((73, 5, "oak"), (73, 15, "birch"), (85, 15, "cherry")):
        for dx, dz in ((-1, 0), (1, 0), (0, -1), (0, 1)):
            t.set(x + dx, 0, z + dz, "minecraft:spruce_trapdoor[half=bottom]")
        t.tree(x, z, 5, kind)
    for x in (77, 78, 79):
        t.chair(x, 15, "south", "oak")
        t.chair(x, 7, "north", "oak")
    t.chair(83, 11, "east", "oak")
    t.chair(83, 12, "east", "oak")
    t.set(80, 0, 12, "minecraft:air")
    t.flowers([(x, 4) for x in range(76, 83)])
    t.sign(83, 1, 8, "west", ["Wi-Fi", "Maple Wi-Fi", "(free to join)"], color="light_blue")
    t.sign(83, 0, 8, "west", ["Mobile", "Maple Cell", "tower on Bell"], color="light_blue")
    # A gateway arch on the pavement side.
    for x in (75, 81):
        t.box(x, 0, 16, x, 2, 16, "minecraft:stripped_oak_log")
    t.box(75, 3, 16, 81, 3, 16, "minecraft:stripped_oak_log[axis=x]")
    for x in (76, 80):
        t.lantern(x, 2, 16)
    t.sign(78, 3, 17, "south", ["", "Town Square"])


def supplies(t):
    """After the square's trees and posts, so the chest stands on its own slab."""
    t.set(80, -1, 12, "minecraft:chiseled_stone_bricks")
    t.set(81, 0, 14, "minecraft:barrel[facing=up]")
    t.sign(81, 1, 15, "south", ["Visitor", "supplies", "in the chest"], wood="oak", color="black", glow=False)
    t.box(81, 1, 14, 81, 1, 14, "minecraft:stripped_oak_log")


# ---------------------------------------------------------------------------- south row

def shop(t):
    t.shell(2, 24, 14, 36, "minecraft:spruce_planks", "minecraft:oak_planks", "minecraft:spruce_planks",
            base="minecraft:cobblestone", corner="minecraft:stripped_spruce_log")
    t.gable_side(2, 14, 24, 36, "mangrove", "minecraft:spruce_planks", "minecraft:mangrove_planks")
    # Striped awning over the window.
    for x in range(2, 15):
        colour = "red" if x % 2 == 0 else "white"
        t.set(x, 3, 23, f"minecraft:{colour}_wool")
        t.set(x, 2, 23, f"minecraft:{colour}_wall_banner[facing=north]")
    t.door(5, 24, "spruce", "north")
    t.set(5, 2, 23, "minecraft:air")
    t.sign(5, 2, 23, "north", ["", "Lantern Shop"])
    t.row(7, 12, 1, 2, 24, "minecraft:glass_pane")
    for x in (3, 9, 11):
        t.set(x, 0, 23, "minecraft:barrel[facing=up]")
    t.lantern(9, 1, 23, hanging=False)
    t.pot(3, 1, 23, "dandelion")
    # The west wall stays solid where the item frames hang.
    for x, z in ((2, 32), (14, 27), (14, 32)):
        t.column(x, 1, 2, z, z + 1, "minecraft:glass_pane")
    # Counter and shelves.
    t.box(9, 0, 28, 13, 0, 28, "minecraft:stripped_spruce_log[axis=x]")
    t.box(9, 1, 28, 9, 1, 28, "minecraft:lantern[hanging=false]")
    t.pot(13, 1, 28, "azalea_bush")
    t.box(3, 0, 35, 4, 2, 35, "minecraft:barrel[facing=north]")
    t.box(11, 0, 35, 13, 2, 35, "minecraft:bookshelf")
    t.set(3, 0, 33, "minecraft:barrel[facing=east]")
    for z in (30, 31, 33):
        t.set(13, 0, z, "minecraft:barrel[facing=west]")
    t.set(13, 1, 33, "minecraft:pumpkin")
    t.set(13, 1, 31, "minecraft:hay_block")
    t.box(5, 0, 26, 7, 0, 29, "minecraft:red_carpet")
    t.sign(5, 2, 35, "north", ["Lantern Shop", "pick up orders", "at the chest"], color="yellow")
    for x in (4, 8, 12):
        t.lantern(x, 3, 26)
        t.lantern(x, 3, 33)
    t.ceiling_lights((5, 11), (30,))


def inkwell(t):
    t.shell(16, 24, 28, 36, "minecraft:cyan_terracotta", "minecraft:smooth_stone", "minecraft:dark_oak_planks",
            base="minecraft:deepslate_bricks", corner="minecraft:dark_oak_log")
    # Mansard roof: two steep courses, a flat top with a rim, dormers on the street side.
    for i, y in enumerate((4, 5)):
        t.box(16 + i, y, 23 + i, 28 - i, y, 23 + i, "minecraft:deepslate_brick_stairs[facing=south]")
        t.box(16 + i, y, 37 - i, 28 - i, y, 37 - i, "minecraft:deepslate_brick_stairs[facing=north]")
        t.box(16 + i, y, 24 + i, 16 + i, y, 36 - i, "minecraft:deepslate_brick_stairs[facing=east]")
        t.box(28 - i, y, 24 + i, 28 - i, y, 36 - i, "minecraft:deepslate_brick_stairs[facing=west]")
    t.box(17, 6, 25, 27, 6, 35, "minecraft:deepslate_tile_slab")
    for x in (19, 25):
        t.set(x, 5, 24, "minecraft:glass")
        t.set(x, 6, 24, "minecraft:dark_oak_slab")
        t.set(x, 6, 25, "minecraft:dark_oak_slab")
    t.box(17, 5, 33, 18, 7, 34, "minecraft:bricks")
    # Shop front: a bay of glass with a dark frame.
    t.box(16, 3, 23, 28, 3, 23, "minecraft:dark_oak_slab[type=top]")
    for x in (16, 21, 23, 28):
        t.set(x, 0, 23, "minecraft:dark_oak_planks")
        t.box(x, 1, 23, x, 2, 23, "minecraft:dark_oak_fence")
    t.door(22, 24, "dark_oak", "north")
    t.sign(22, 2, 23, "north", ["", "Inkwell", "Print & Fax"])
    for x1, x2 in ((17, 20), (24, 27)):
        t.row(x1, x2, 1, 2, 24, "minecraft:glass_pane")
        t.box(x1, 0, 23, x2, 0, 23, "minecraft:flowering_azalea_leaves[persistent=true]")
    for x in (16, 28):
        t.column(x, 1, 2, 28, 29, "minecraft:glass_pane")
    # Paper shelves, a proof table, ink barrels.
    t.box(17, 0, 35, 23, 2, 35, "minecraft:bookshelf")
    t.sign(21, 2, 34, "north", ["Printing", "2 emeralds", "a page", "inkwell.craft"], wood="spruce")
    t.box(23, 0, 29, 25, 0, 29, "minecraft:stripped_dark_oak_log[axis=x]")
    t.set(26, 0, 29, "minecraft:barrel[facing=up]")
    t.box(17, 0, 27, 18, 0, 28, "minecraft:dark_oak_slab[type=top]")
    t.lantern(17, 1, 27, hanging=False)
    t.set(17, 0, 30, "minecraft:cartography_table")
    t.set(17, 0, 31, "minecraft:loom[facing=east]")
    t.set(27, 0, 27, "minecraft:composter")
    t.set(27, 0, 28, "minecraft:barrel[facing=up]")
    t.pot(27, 1, 28, "cornflower")
    t.box(21, 0, 26, 22, 0, 29, "minecraft:cyan_carpet")
    t.sign(27, 2, 35, "north", ["FAXES come", "out of the fax", "machine >>>", "number 250"], wood="spruce")
    t.ceiling_lights((19, 25), (27, 31, 34))
    t.lantern(21, 2, 23)
    t.lantern(23, 2, 23)


def cafe(t):
    t.shell(30, 24, 42, 36, "minecraft:white_terracotta", "minecraft:birch_planks", "minecraft:birch_planks",
            base="minecraft:blue_concrete", corner="minecraft:stripped_birch_log")
    # Blue band, striped awning, terrace on the flat roof.
    t.walls(30, 24, 42, 36, 4, 4, "minecraft:blue_concrete")
    for x in range(30, 43):
        colour = "blue" if x % 2 == 0 else "white"
        t.set(x, 3, 23, f"minecraft:{colour}_wool")
    for z in (24, 36):
        t.row(30, 42, 5, 5, z, "minecraft:birch_fence")
    for x in (30, 42):
        t.column(x, 5, 5, 25, 35, "minecraft:birch_fence")
    for x in (30, 42):
        for z in (24, 36):
            t.set(x, 5, z, "minecraft:stripped_birch_log")
            t.lantern(x, 6, z, hanging=False)
    for x, z, colour in ((33, 27, "red"), (39, 29, "blue"), (33, 33, "yellow")):
        t.box(x, 5, z, x, 6, z, "minecraft:birch_fence")
        t.box(x - 1, 7, z - 1, x + 1, 7, z + 1, f"minecraft:{colour}_carpet")
        t.set(x, 7, z, f"minecraft:{colour}_wool")
        t.chair(x - 1, z, "west", "birch", y=5)
        t.chair(x + 1, z, "east", "birch", y=5)
    t.door(37, 24, "birch", "north")
    t.sign(37, 2, 23, "north", ["", "The Harbor Cafe"])
    for x1, x2 in ((31, 35), (39, 41)):
        t.row(x1, x2, 1, 2, 24, "minecraft:glass_pane")
        t.box(x1, 0, 23, x2, 0, 23, "minecraft:spruce_trapdoor[half=top]")
    t.pot(31, 1, 23, "red_tulip")
    t.pot(41, 1, 23, "oxeye_daisy")
    t.lantern(36, 2, 23)
    t.lantern(38, 2, 23)
    # Back windows over the harbor.
    for x1 in (31, 38):
        t.row(x1, x1 + 2, 1, 2, 36, "minecraft:glass_pane")
    for x in (30, 42):
        t.column(x, 1, 2, 26, 28, "minecraft:glass_pane")
    # Tables.
    for x, z in ((32, 26), (34, 28), (40, 26)):
        t.table(x, z, "minecraft:white_carpet", "minecraft:birch_fence")
        t.chair(x - 1, z, "west", "birch")
        t.chair(x + 1, z, "east", "birch")
    # Counter in front of the back room, open at its east end.
    t.box(31, 0, 30, 33, 0, 30, "minecraft:stripped_birch_log[axis=x]")
    t.pot(31, 1, 30, "azure_bluet")
    t.set(32, 1, 30, "minecraft:cake")
    t.lantern(33, 1, 30, hanging=False)
    t.box(31, 0, 35, 32, 0, 35, "minecraft:smoker[facing=north]")
    t.box(33, 0, 35, 35, 0, 35, "minecraft:barrel[facing=north]")
    t.box(36, 0, 35, 37, 1, 35, "minecraft:bookshelf")
    t.sign(36, 2, 25, "south", ["Wi-Fi", "Harbor Cafe", "open network"], color="light_blue")
    t.sign(31, 2, 35, "north", ["Sign the", "guestbook at", "harbor.craft"], color="yellow")
    t.sign(38, 2, 25, "south", ["Free:", "harbor.craft", "and Inkwell", "Print"], color="yellow")
    t.sign(38, 1, 25, "south", ["Everything else", "needs sign-up:", "tap Sign up"], color="yellow")
    t.ceiling_lights((33, 39), (27, 30, 33))


def harbor(t):
    """Water behind the cafe, with a pier and posts."""
    t.box(19, -2, 39, 45, -1, 51, "minecraft:water")
    t.box(23, -2, 52, 41, -1, 53, "minecraft:water")
    for x in range(18, 47):
        t.set(x, -1, 38, "minecraft:stone_bricks")
    t.box(30, -1, 37, 42, -1, 38, "minecraft:spruce_planks")
    t.box(35, -1, 39, 37, -1, 47, "minecraft:spruce_planks")
    t.box(32, -1, 47, 40, -1, 49, "minecraft:spruce_planks")
    for x, z in ((32, 49), (40, 49), (32, 47), (40, 47), (35, 42), (37, 42)):
        t.box(x, -2, z, x, -1, z, "minecraft:spruce_log")
        t.set(x, 0, z, "minecraft:spruce_fence")
        t.lantern(x, 1, z, hanging=False)
    for x, z in ((22, 41), (26, 44), (43, 43), (28, 50)):
        t.set(x, 0, z, "minecraft:lily_pad")
    t.set(39, 0, 48, "minecraft:barrel[facing=up]")
    t.chair(34, 49, "south", "spruce")


def home(t, x1, x2, wall, floor, corner, roof, gable, ridge, door_x, door_wood, name, bed):
    t.shell(x1, 24, x2, 36, wall, floor, "minecraft:spruce_planks", base="minecraft:cobblestone", corner=corner)
    t.gable_side(x1, x2, 24, 36, roof, gable, ridge)
    t.door(door_x, 24, door_wood, "north")
    t.sign(door_x, 2, 23, "north", ["", name])
    t.lantern(door_x - 1, 2, 23)
    t.lantern(door_x + 1, 2, 23)
    for x in (door_x - 1, door_x + 1):
        t.set(x, 3, 23, f"minecraft:{door_wood}_slab[type=top]")
    t.set(door_x, 3, 23, f"minecraft:{door_wood}_slab[type=top]")
    # The first window moves right where it would take the door's place (Bob's house).
    left = x1 + 2 if door_x > x1 + 4 else door_x + 2
    windows = ((left, left + 1), (x2 - 4, x2 - 2))
    for a, b in windows:
        t.row(a, b, 1, 2, 24, "minecraft:glass_pane")
        for x in range(a, b + 1):
            t.set(x, 0, 23, "minecraft:spruce_trapdoor[half=top]")
        for x in (a - 1, b + 1):
            if abs(x - door_x) > 1:
                t.box(x, 1, 23, x, 2, 23, "minecraft:spruce_trapdoor[facing=north,open=true,half=bottom]")
    for x in (x1, x2):
        t.column(x, 1, 2, 28, 30, "minecraft:glass_pane")
    t.row(x1 + 3, x1 + 4, 1, 2, 36, "minecraft:glass_pane")
    # Bed, wardrobe, kitchen corner, rug.
    t.set(x1 + 1, 0, 34, f"minecraft:{bed}_bed[part=head,facing=south]")
    t.set(x1 + 1, 0, 33, f"minecraft:{bed}_bed[part=foot,facing=south]")
    t.set(x1 + 1, 0, 35, "minecraft:bookshelf")
    t.lantern(x1 + 1, 1, 35, hanging=False)
    t.box(x1 + 1, 0, 26, x1 + 1, 0, 27, "minecraft:barrel[facing=up]")
    t.set(x1 + 1, 0, 25, "minecraft:smoker[facing=east]")
    t.set(x1 + 1, 0, 28, "minecraft:cauldron")
    t.box(x1 + 3, 0, 27, x1 + 6, 0, 29, f"minecraft:{bed}_carpet")
    t.table(x2 - 2, 26)
    t.chair(x2 - 3, 26, "west")
    t.chair(x2 - 2, 27, "south")
    computer = 54 if x1 == 50 else 70
    for x in (computer - 1, computer + 1):
        t.set(x, 0, 31, f"minecraft:{door_wood}_slab[type=top]")
    t.lantern(computer - 1, 1, 31, hanging=False)
    t.pot(computer + 1, 1, 31, "fern")
    for x in range(x1 + 5, x1 + 9):
        t.set(x, 2, 35, "minecraft:spruce_trapdoor[facing=north,half=top]")
    t.pot(x1 + 5, 3, 35, "azalea_bush")
    t.pot(x1 + 8, 3, 35, "poppy")
    t.box(x2 - 1, 0, 33, x2 - 1, 0, 34, f"minecraft:{door_wood}_stairs[facing=east]")
    t.ceiling_lights((x1 + 3, x2 - 3), (27, 33))
    t.lantern(x1 + 6, 3, 30)


def alice_home(t):
    home(t, 50, 62, "minecraft:cherry_planks", "minecraft:birch_planks", "minecraft:stripped_cherry_log",
         "brick", "minecraft:cherry_planks", "minecraft:bricks", 56, "cherry", "Alice's home", "pink")
    t.box(51, 4, 33, 51, 11, 33, "minecraft:bricks")
    t.set(51, 12, 33, "minecraft:flower_pot")
    t.box(52, 0, 35, 53, 2, 35, "minecraft:bookshelf")
    t.pot(61, 1, 35, "allium")
    t.set(61, 0, 35, "minecraft:barrel[facing=up]")
    t.sign(59, 2, 35, "north", ["Home Wi-Fi", "Alice Home", "key:", "alicehome1"], wood="cherry", color="black", glow=False)


def bob_home(t):
    home(t, 66, 78, "minecraft:stripped_spruce_wood", "minecraft:birch_planks", "minecraft:dark_oak_log",
         "dark_oak", "minecraft:spruce_planks", "minecraft:dark_oak_planks", 69, "spruce", "Bob's home", "blue")
    t.sign(76, 2, 35, "north", ["Desk phone", "number 200", "dial 100", "for Bell"], wood="spruce")
    t.set(77, 0, 35, "minecraft:barrel[facing=up]")
    t.lantern(77, 1, 35, hanging=False)
    t.set(77, 0, 32, "minecraft:crafting_table")
    t.set(77, 0, 31, "minecraft:bookshelf")


# ---------------------------------------------------------------------------- surroundings

def surroundings(t):
    # A belt of trees behind the north row.
    for i, x in enumerate(range(-4, 93, 6)):
        kind = ("oak", "birch", "dark_oak", "oak", "spruce")[i % 5]
        t.tree(x, -3 - (i * 2) % 4, 5 + i % 3, "oak" if kind == "dark_oak" else kind)
        if i % 2:
            t.tree(x + 3, -9, 6, "spruce")
    # Trees at both ends and beside the south row.
    for x, z, h, kind in ((-3, 8, 6, "oak"), (-4, 14, 5, "birch"), (91, 7, 5, "oak"), (92, 13, 6, "birch"),
                          (-2, 27, 5, "oak"), (-4, 36, 6, "birch"), (8, 42, 5, "cherry"), (14, 47, 6, "oak"),
                          (50, 42, 5, "cherry"), (60, 45, 6, "oak"), (72, 42, 5, "birch"), (83, 30, 5, "cherry"),
                          (88, 37, 6, "oak"), (82, 46, 5, "oak"), (2, 49, 5, "birch"), (69, 0, 5, "cherry")):
        t.tree(x, z, h, kind)
    # Gardens with fences behind the homes.
    for x1, x2 in ((50, 62), (66, 78)):
        t.row(x1, x2, 0, 0, 41, "minecraft:spruce_fence")
        for x in (x1, x2):
            t.column(x, 0, 0, 38, 40, "minecraft:spruce_fence")
            t.set(x, 0, 41, "minecraft:spruce_log")
            t.lantern(x, 1, 41, hanging=False)
        t.flowers([(x, z) for x in range(x1 + 2, x2 - 1) for z in (38, 40) if (x + z) % 3])
    # Flower beds, bushes and grass in the lanes.
    t.flowers([(x, 3) for x in range(3, 71, 2)])
    t.flowers([(15, z) for z in (5, 7, 9, 11, 13)] + [(31, z) for z in (5, 7, 9, 11)])
    t.flowers([(x, z) for x in range(82, 90) for z in (26, 27) if (x + z) % 2])
    for x, z in ((0, 15), (0, 5), (13, 15), (31, 15), (49, 3), (66, 3), (70, 15), (70, 5), (88, 15), (0, 25),
                 (15, 36), (29, 36), (44, 25), (44, 36), (64, 25), (80, 25), (80, 35)):
        t.bush(x, z, "flowering_azalea")
    for x in range(-2, 90, 3):
        z = 55 + (x * 7) % 4
        t.set(x, 0, z, "minecraft:short_grass")
        t.set(x + 1, 0, -1, "minecraft:short_grass")
    # A small park east of Bob's home.
    t.box(80, -1, 24, 81, -1, 40, "minecraft:dirt_path")
    t.lamp(82, 33)
    t.lamp(48, 33)
    t.chair(82, 29, "east", "oak")
    t.chair(82, 30, "east", "oak")


def build(place):
    t = Town(place)
    for part in (ground, surroundings, harbor, bank, bell, skyline, town_hall, square, supplies, shop, inkwell,
                 cafe, alice_home, bob_home, street_furniture, tower_dressing):
        part(t)


def backdrop(command):
    """What closes the view around the town, so that no picture ends in an empty flat world: rising banks of grass,
    trees on them and tufts and flowers below."""
    rnd = random.Random(7)
    x1, x2, z1, z2 = -22, 112, -20, 68
    trees = ["oak", "oak", "spruce", "spruce", "birch", "fancy_oak"]
    for i in range(6):
        near, far = i * 3, i * 3 + 2
        for a, b in (((x1 - far, z1 - far), (x2 + far, z1 - near)), ((x1 - far, z2 + near), (x2 + far, z2 + far)),
                     ((x1 - far, z1 - near), (x1 - near, z2 + near)), ((x2 + near, z1 - near), (x2 + far, z2 + near))):
            command(f"fill ~{a[0]} ~0 ~{a[1]} ~{b[0]} ~{i} ~{b[1]} minecraft:dirt")
            command(f"fill ~{a[0]} ~{i} ~{a[1]} ~{b[0]} ~{i} ~{b[1]} minecraft:grass_block")
        for side in range(4):
            along = -far
            while along < (x2 - x1 if side < 2 else z2 - z1) + far:
                x, z = ((x1 + along, z1 - near - 1), (x1 + along, z2 + near + 1), (x1 - near - 1, z1 + along),
                        (x2 + near + 1, z1 + along))[side]
                command(f"place feature minecraft:{rnd.choice(trees)} ~{x} ~{i + 1} ~{z}")
                along += rnd.randrange(4, 7)
    plants = ["short_grass"] * 6 + ["fern", "poppy", "dandelion", "oxeye_daisy", "cornflower"]
    for _ in range(420):
        x, z = rnd.randrange(x1, x2), rnd.choice([rnd.randrange(z1, 3), rnd.randrange(42, z2)])
        command(f"setblock ~{x} ~0 ~{z} minecraft:{rnd.choice(plants)} keep")

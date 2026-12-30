#!/usr/bin/env python3
"""Draws the flat item icons, one family: a dark outline, light from the top left, one shared palette.

The block items and the telephone receiver are 3D models (gen_phone_art.py, gen_cellphone_art.py and friends). Usage: gen_item_art.py
"""
import json
import pathlib

from gen_icons import png

ASSETS = pathlib.Path(__file__).resolve().parents[1] / "common/src/main/resources/assets/trunkline"


def rgb(value, alpha=255):
    return (value >> 16 & 255, value >> 8 & 255, value & 255, alpha)


PALETTE = {
    ".": (0, 0, 0, 0),
    "o": rgb(0x14171D),                                                            # outline
    "s": rgb(0x2C323C), "S": rgb(0x424A57), "T": rgb(0x626C7C), "U": rgb(0x8A96A8),  # slate
    "m": rgb(0x969EAA), "M": rgb(0xC4CAD4), "W": rgb(0xECF0F5),                     # metal
    "G": rgb(0xA67820), "g": rgb(0xE8B83C), "y": rgb(0xFFDE78),                     # gold
    "p": rgb(0x1E6242), "P": rgb(0x2C885A), "q": rgb(0x50B27A),                     # green board
    "b": rgb(0x204884), "B": rgb(0x3068B0), "c": rgb(0x60A0E4),                     # blue board
    "v": rgb(0x4A2A78), "V": rgb(0x7648B0), "w": rgb(0xB286E8),                     # purple board
    "k": rgb(0x12282C), "e": rgb(0x34B8B0), "E": rgb(0x96FAEC),                     # screen
    "r": rgb(0xB84038), "R": rgb(0xE86858),                                         # red
    "n": rgb(0xB0601C), "N": rgb(0xF09638), "h": rgb(0xFFC478),                     # cable
    "a": rgb(0xD2CCBA), "A": rgb(0xF4F1E6), "t": rgb(0x787670),                     # paper
}

ICONS = {
    "sim_card": """
................
................
....ooooooo.....
....oWWWWWWo....
....oWAAAAAWo...
....oWGGGGGAo...
....oWGyggGAo...
....oWGGGGGAo...
....oWGgGgGAo...
....oWGGGGGAo...
....oWAAAAAAo...
....oWAeeeeAo...
....oMMMMMMMo...
....ooooooooo...
................
................""",
    "network_analyzer": """
.........oo.....
.........oMo....
.........omo....
..ooooooooooo...
..ogyyyyyyyGo...
..ogkkkkkkkGo...
..ogkekkkEkGo...
..ogkekkEkkGo...
..ogEkekEkeGo...
..ogkkEkkekGo...
..ogkkkkkkkGo...
..ogsssssssGo...
..ogsWsMsRsGo...
..ogsMsMsMsGo...
..oGGGGGGGGGo...
...ooooooooo....""",
    "wireless_nic": """
..oo............
.oWWo...oooo....
.oWWo..oEEEEo...
..oMo...ooooEo..
..oMo.oEEo.oEo..
..oMo..ooEooo...
..oMo....oEo....
.ooMooooooooooo.
oMoMqqqqqqqqqqqo
oMoMPPssssPPPPPo
oMoPPPsSSsPgPgPo
oMoPPPssssPPPPPo
oMopppppppppppPo
oooooooooooooooo
...ogGgGgGgGgo..
....oooooooooo..""",
    "router_upgrade_advanced": """
................
................
................
.oooooooooooooo.
.oMqqqqqqqqqqqo.
.oMPPgggggggPPo.
.oMPPgsssssgPPo.
.oMPPgsSSTsgPgo.
.oMPPgsSSSsgPPo.
.oMPPgsssssgPgo.
.oMPPgggggggPPo.
.oMppppppppppyo.
.oooooooooooooo.
....ogGgGgGo....
....ooooooooo...
................""",
    "router_upgrade_enterprise": """
................
................
.....oooooooo...
....oMoMoMoMo...
.ooooMoMoMoMooo.
.oMcoMoMoMoMcco.
.oMBoMoMoMoMBBo.
.oMBommmmmmmBBo.
.oMBsssssssssBo.
.oMByBBBBBBByBo.
.oMBBBBBBBBBBBo.
.oMbbEbEbbbbbbo.
.oooooooooooooo.
..ogGgGgGgGgGo..
..oooooooooooo..
................""",
    "router_upgrade_carrier": """
.oo..........oo.
.oyo........oyo.
.oGooooooooooGo.
.oGoyMyMyMyMoGo.
.oooMoMoMoMoMoo.
.oMwMoMoMoMowwo.
.oMVMoMoMoMoVVo.
.oMVmmmmmmmmVVo.
.oMVsssssssssVo.
.oMVsEsEsEsssVo.
.oMVsssssssssVo.
.oMvyvyvyvvvvvo.
.oooooooooooooo.
.ogGgGgGgGgGgGo.
.oooooooooooooo.
................""",
    "cable_spool": """
................
...oooooooooo...
..oMWWWWWWWWMo..
..ommmmmmmmmmo..
...oooooooooo...
....onhhNNno....
....oonnnnoo....
....onhhNNno....
....oonnnnoo....
....onhhNNno....
....oonnnnooooo.
....onhhNNnNNNo.
...oooooooooooNo
..oMWWWWWWWWMoNo
..ommmmmmmmmmono
...oooooooooo.o.""",
    "patch_cable": """
................
.ooooooo........
.oMMMMMoooooo...
.ogMWMMNhhhhNo..
.ogMMMMooooohNo.
.ooooooo....oNo.
.....oooooooNNo.
....ohhhhhhNNo..
...ohNooooooo...
..ohNo..........
..oNo....ooooooo
..onNooooMMMMMMo
...onNNNNMWMMMgo
....oooooMMMMMgo
.........ooooooo
................""",
    "fax_page": """
................
...ooooooooo....
...oAAAAAAAoo...
...oABBBAAAoAo..
...oABBBAAAoooo.
...oAAAAAAAaaao.
...oAtttttttAao.
...oAAAAAAAAAao.
...oAttttttAAao.
...oAAAAAAAAAao.
...oAttttttttao.
...oAAAAAAAAAao.
...oAtttttAAAao.
...oAAAAArrrAao.
...oaaaaaaaaaao.
...oooooooooooo.""",
}


def draw(name, art):
    lines = art.strip("\n").split("\n")
    if len(lines) != 16 or any(len(line) != 16 for line in lines):
        raise SystemExit(f"{name}: not 16x16 " + str([len(line) for line in lines]))
    pixels = bytearray()
    for line in lines:
        for pixel in line:
            pixels.extend(PALETTE[pixel])
    (ASSETS / f"textures/item/{name}.png").write_bytes(png(16, 16, pixels))


if __name__ == "__main__":
    for icon_name, icon_art in ICONS.items():
        draw(icon_name, icon_art)
    print(f"{len(ICONS)} item icons")

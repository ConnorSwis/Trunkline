---
name: add-device
description: Add a block or item to the mod, or give a device a new setting, peripheral method or screen page, with everything that must come along. Use for any new block, item, device, setting, peripheral method or packet.
---
# A new block, item, device or setting

First ask whether it belongs in the mod: `docs/DECISIONS.md` ("a tool, or somebody's business?", "clear by using it", full blocks).
A new block is the owner's decision; if they did not ask for this one, ask.

`docs/CHANGING.md` lists the files of each case. Work in this order, because each step can be checked before the next:

1. **Behaviour in `core/`**, if the network must know of it, with a test on `core/src/test/java/dev/trunkline/core/sim/Sim.java` (no Minecraft, seconds).
   `scripts/verify.py core --tests '*YourTest'`
2. **Block, block entity, item** in `common/`, listed in `ModContent`. Copy the nearest device. Settings live in the device and are saved;
   a broken device keeps them (`mod/device`).
3. **Rights**: `gui/Access`, `gui/Permissions`. Then the peripheral and the screen use the same method of the device: what a
   screen can do, a program can.
4. **GameTests**: placing, using, rights of a stranger, breaking and placing again, saving. List a new class in `GameTests.CLASSES`
   and in `fabric/src/gametest/resources/fabric.mod.json`. `scripts/verify.py fabric --tests yourgametests`
5. **Looks**: `scripts/gen_devices.py` (or the `gen_*` script of its family) writes texture, model, blockstate, item. Open the pictures.
6. **What the asset tests want**: language file, loot table, recipe, tags, creative tab. `scripts/verify.py common` names what is missing.
7. **Words**: `docs/HARDWARE.md`, the device's file in `docs/api/`, then `python3 scripts/api_reference.py`; the wiki page `wiki/items/<id>.md`
   (format in `wiki/README.md`); `CHANGELOG.md`. `scripts/verify.py docs`
8. `scripts/verify.py --changed`, then the other loader's GameTests. To see it in the game: skill `drive-client`.

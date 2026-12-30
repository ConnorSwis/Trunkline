# Wrenches

Trunkline has no wrench of its own and depends on no other mod. Another mod's wrench works on Trunkline's blocks if
it is in the item tag `trunkline:wrenches`.

## What a wrench does

| Click | On | Result |
|---|---|---|
| Use | access point | turns it on the floor, then moves it to the next side of the block which can hold it |
| Use | signal lamp, wall phone | moves it to the next side which can hold it |
| Use | any other device | turns it a quarter; its screen does not open |
| Sneak and use | any device, cable or mast | picks it up, with its settings, into the inventory (or as an item where it stood) |

- Main hand only, in survival or creative mode.
- Picking up asks the server's block break event first, so claim and protection mods can refuse. A locker can be
  turned or picked up only by its owner, an operator, or in creative mode.
- In creative mode a block with no settings is removed and gives no item, as when mining it.

## Which items are wrenches

`trunkline:wrenches` holds three tags, each optional: `c:tools/wrench`, `c:wrenches` and `c:tools/wrenches`; and,
also optional, two wrenches which are in none of them: `immersiveengineering:hammer` and `techreborn:wrench`.
A data pack or server pack adds other items to `data/trunkline/tags/item/wrenches.json`.

## What other mods tag (Minecraft 1.21.1)

Read from the official repositories on 2026-12-26. Only Create 6.0.10 on NeoForge was tried in a game: its wrench
turns and picks up Trunkline blocks as above. The other rows were not.

| Mod | Loader | Item | Tag | Source (branch, commit) |
|---|---|---|---|---|
| NeoForge 21.1.268 | NeoForge | (empty tag) | defines `c:tools/wrench` | the NeoForge universal jar |
| Fabric API, convention tags v2 2.12.0 | Fabric | none | defines no wrench tag | the Fabric API jar |
| [Create 6.0.11](https://github.com/Creators-of-Create/Create/blob/c09e7a396d/src/generated/resources/data/c/tags/item/tools/wrench.json) | NeoForge | `create:wrench` | `c:tools/wrench` | mc1.21.1/dev, c09e7a396d |
| [Create Fabric](https://github.com/Fabricators-of-Create/Create/blob/7f1f67b6ec/src/generated/resources/data/c/tags/items/wrenches.json) | Fabric | `create:wrench` | `c:wrenches`, see below | mc1.21.1/fabric/dev, 7f1f67b6ec |
| [Mekanism 10.7.20](https://github.com/mekanism/Mekanism/blob/bc6b1f0458/src/datagen/generated/mekanism/data/c/tags/item/tools/wrench.json) | NeoForge | `mekanism:configurator` | `c:tools/wrench` | 1.21.x, bc6b1f0458 |
| [Applied Energistics 2](https://github.com/AppliedEnergistics/Applied-Energistics-2/blob/67d2a9b081/src/generated/resources/data/c/tags/item/tools/wrench.json) | NeoForge | both quartz wrenches, network tool; adds Immersive Engineering's hammer if present | `c:tools/wrench` | 1.21.1, 67d2a9b081 |
| [Modern Industrialization](https://github.com/AztechMC/Modern-Industrialization/blob/a37b54ee5e/src/generated/resources/data/c/tags/item/tools/wrench.json) | NeoForge | `modern_industrialization:wrench` | `c:tools/wrench` | 1.21.x, a37b54ee5e |
| [Pipez 1.2.31](https://github.com/henkelmax/pipez/blob/91a01deda1/src/main/resources/data/c/tags/item/tools/wrench.json) | NeoForge | `pipez:wrench` | `c:tools/wrench`, also in `c:wrenches` | 1.21.1, 91a01deda1 |
| [Ender IO](https://github.com/Team-EnderIO/EnderIO/blob/abb510f279/enderio/src/generated/resources/data/c/tags/item/tools/wrench.json) | NeoForge | `enderio:yeta_wrench` | `c:tools/wrench` | 1.21.1, abb510f279 |
| [Immersive Engineering 12.4.3](https://github.com/BluSunrize/ImmersiveEngineering/blob/75a27f03e4/src/datagen/java/blusunrize/immersiveengineering/data/tags/IEItemTags.java) | NeoForge | engineer's hammer | its own `immersiveengineering:tools/hammers` only | 1.21.1, 75a27f03e4 |
| [Tech Reborn 5.11.19](https://github.com/TechReborn/TechReborn/blob/2a5cd9573e/src/datagen/groovy/techreborn/datagen/tags/TRItemTagProvider.groovy) | Fabric | wrench | no wrench tag found in its item tags | 1.21.1, 2a5cd9573e |

- Thermal: no 1.21 branch was found in CoFH's `ThermalCore` or `CoFHCore` repositories.
- Create Fabric's file is in `tags/items/`; Minecraft 1.21 reads `tags/item/`, so its wrench may carry no tag there.
- Immersive Engineering's hammer and Tech Reborn's wrench need a data pack entry to work on Trunkline's blocks.

## Wrenches which act by themselves

Trunkline handles the click in the loader's block-use event and cancels it, so the wrench's own action on the same
click never runs. Create's sneak pick-up is in its item's use
([WrenchItem](https://github.com/Creators-of-Create/Create/blob/c09e7a396d/src/main/java/com/simibubi/create/content/equipment/wrench/WrenchItem.java)),
and its handler for other mods' wrenches acts only on Create's own blocks
([WrenchEventHandler](https://github.com/Creators-of-Create/Create/blob/c09e7a396d/src/main/java/com/simibubi/create/content/equipment/wrench/WrenchEventHandler.java)).
Applied Energistics 2 likewise acts only on its own block entities
([WrenchHook](https://github.com/AppliedEnergistics/Applied-Energistics-2/blob/67d2a9b081/src/main/java/appeng/hooks/WrenchHook.java)).

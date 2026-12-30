# Moving and resetting devices

Breaking a device never costs its configuration, as with a CC: Tweaked computer. The item carries an id; the server
keeps the rest. Settings, keys and passwords are never put into the item.

## What is kept

| Device | Kept |
|---|---|
| Router | name, password, addresses, DHCP, Wi-Fi, firewall, port rules, preferences, the device records with their receipts, transit |
| Switch | name |
| Access point, radio tower | network name, key, channel, carrier |
| Backbone terminal | pair code |
| Registry node, network interface | their saved settings, if any |
| Telephone | number and exchange account, speaker, device password |
| Fax machine | accounts, stored faxes, contacts, blocked numbers, settings, rights, and what is in its slots |
| Locker | name, settings, codes, and what is in its slots |

Not kept: what is only live, such as leases, flows, calls and counters of the moment. Cables, masts and server racks
have no configuration. A telephone's recent calls are not kept. Cellphones and computers keep their state by themselves already.

A device which is set up, or holds things, drops as one item which does not stack, by hand, with the wrong tool, in an
explosion, to a turtle and in creative mode. With the game rule `doTileDrops` off, an explosion drops nothing; the
settings are then kept for an operator (`/trunkline devices give`). A device which is as new drops as a plain item, as before. What referred
to the old position (records, phone and fax keys, linked computers) follows the device.

The owner stays the owner, whoever breaks or places it. Lockers can be broken only by their owner, an operator or
a player in creative mode, also by machines of other mods which ask the server's block break event. Withers and the
ender dragon leave them alone, and Create's drills do not break them.

`/clone ... move` carries a device with its settings, codes and things.

The item's tooltip shows the name given to the device, a short id, whether there are things inside, how many faxes
are stored and how to clear it.

An access point which was never edited has a network name made from its first position. Once a card or phone is set
to join that name, the access point counts as set up and keeps the name wherever it is placed.

A creative copy, `/clone`, a structure or an outdated item places a blank device with an id of its own. Nothing is
ever doubled. If the item is destroyed (fire, lava, the void), the things inside fall out where they can, else they
stay in the server's keeping for an operator. The things of a locker always stay there, so that nobody gets them by
destroying its item. If the server cannot write to disk when a device is broken, the things fall out, and stored
faxes of a machine are set aside in `data/trunkline/fax/` (the server log names the file) rather than deleted.

## Moving contraptions

Devices stay where they are: they are in the block tags `c:relocation_not_supported` and `create:non_movable`, which
Create's pistons, bearings and the like and other movers respect, because a device's codes, passwords and settings
belong to its place. Move a device by breaking it, with a wrench or with `/clone ... move`. Cables hold nothing and
can be moved.

## Wrenches

Trunkline has no wrench of its own. The item tag `trunkline:wrenches` holds `c:tools/wrench` and, where a mod has them,
`c:wrenches` and `c:tools/wrenches`; a data pack can add others.

- **Use** on a device turns it, if it has a direction. Otherwise nothing happens.
- **Sneak and use** picks it up with its state, into the inventory or, if that is full, as an item on the spot. It
  also picks up cables and masts. The same rules as for breaking apply, so claim and protection mods can refuse, and
  so do protected cables and the masts of a protected tower ([SECURITY.md](SECURITY.md#protected-cables)).

The full table of what a wrench does, and which mods' wrenches carry the tag: [Wrenches](WRENCHES.md).

## Clearing

Clearing gives a blank device. There are three ways:

1. **Craft the item alone.** It gives the plain item. It does not work while things are inside: place the device and
   empty it first. A crafter block does it too.
2. **Reset** on the screen of the placed device, with a confirmation: the settings page of network devices,
   the Setup tab of a fax machine and the **Number** page of a telephone. For the owner or an operator. A locker has no
   Reset button.
3. **`factoryReset()`** on the [peripheral](LUA_API.md#peripherals), with the same unlock as other changes. A locker
   refuses it.

Things in slots stay. Cleared by its owner, the record is erased at once. Cleared by anybody else or by a machine, it
is kept for `devices.keepClearedDays` (14) days, so that an operator can undo a theft. If there is no room to keep it
(or the server's file of kept devices cannot be read), such a reset is refused and nothing changes.

A cellphone is not cleared by crafting: use **Settings > Reset this phone**.

## For operators

| Command | Does |
|---|---|
| `/trunkline devices list [player]` | the broken devices which are kept, the latest 20, and how many there are |
| `/trunkline devices info <id>` | one device: what it is, whose, where it is or was |
| `/trunkline devices give <id>` | makes the item again and voids older items; also brings back a cleared one, and one a crash left listed as placed where it no longer stands (chunk loaded) |
| `/trunkline devices clear <id>` | clears it; things in it stay kept |

`<id>` is the whole id, or its start (4 characters or more) as in the tooltip; a placed device needs the whole id.
Limits: [Devices which keep their state](LIMITS.md#devices-which-keep-their-state).

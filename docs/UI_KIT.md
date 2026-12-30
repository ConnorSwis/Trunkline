# The screen kit

For building device screens. Device screens should not need scrolling. The router and switch screens are the reference:
copy their shape. The kit is on owo-ui (`io.wispforest:owo-lib`), which players install next to the mod;
a Fabric dedicated server does not need it (a NeoForge server does, see [Install](INSTALL.md)), and every owo
import still belongs in the client source set. The screens are written once for both loaders. Paths below starting
`mod/` are under `common/src/main/java/dev/trunkline/`, those starting `client/` under
`common/src/client/java/dev/trunkline/`.

## One device screen, end to end

| Part | Where | What it does |
|---|---|---|
| View record | `mod/gui/screen/RouterView`, `SwitchView` | Everything the screen shows, typed. Built on the server; `manage` false means read-only and it must then carry nothing private. |
| Actions | `mod/gui/screen/ScreenAction` | One record per thing the player can do. |
| Server | `mod/gui/screen/Screens`, `RouterScreen`, `SwitchScreen` | Builds views, validates and carries out actions. |
| Packets | `ScreenPackets`, `RecordCodec` | Generated from the records; strings and lists from clients are limited. |
| Client | `client/screen/RouterGui`, `SwitchGui` on `NetScreen` | Draws the view and sends actions. |

To add a device: add its view to the `ScreenView` sealed interface and its actions to `ScreenAction`, a
server class with `view` and `act`, a branch in `Screens.handles/view/act`, a `NetScreen` subclass, a case in
`DeviceScreens.register`.

Server rules: `Screens` already checks the session, the rate limit, reach, permission and the revision. Your
`act` must check the values, because nothing from a client is trusted: throw `IllegalArgumentException` or
`NetException`, or return `Result.refused(key)`. Change the revision whenever something a form edits changes,
and not for counters.

## The shell (`KitScreen`)

Implement `nav`, `heading`, `sentence`, `pill`, `deviceIcon`, `buildToolbar`, `buildBody` and `help`.

- `buildToolbar` is for what stays put while the page scrolls: `titleRow(title, addButton)` (it adds the "?")
  and, for more than eight rows, a search field. A field which is typed into while the list changes must be
  here, not in the body.
- `buildBody` is called again on every update. Keep what the player chose (search text, an opened section) in
  fields of the screen, and give every control a stable id: focus and scroll are restored by id.
- `NetScreen.update` and `refresh()` handle live updates; never rebuild the screen.
  The router and switch screens keep their widgets when only traffic counters moved (`client/screen/Counters`):
  a widget which shows one is filled through `live(() -> ...)`, and a new counter has to be added to both.
- Draw many fills or lines of text inside `graphics.drawManaged(...)`: outside it each is a draw call of its own.
  Fills and text only (an `Icon` draws at once and would end up under them), and never one inside another.

## Patterns

| Contract pattern | Use |
|---|---|
| Problem card with fix | `Ui.problemCard(text, button)` |
| List row with actions | `Ui.listRow(icon, colour, name, summary, summaryColour, actions)` |
| Empty list | `Ui.emptyState(icon, title, help, addButton)` |
| Edit dialog | `new Dialog(title, save, body, onSave).model(snapshot)`, shown with `openDialog` |
| Typed field with reason | `dialog.text(id, label, tip, value, max, changed, problem)` |
| Something must be chosen | `dialog.require(problem)` |
| Choice controls | `dropdown(id, options, value, changed)`, `Segmented`, `Toggle`, `Stepper`, `Slider.single/range` via `dialog.field(label, tip, control)` |
| Device picker | `dropdown` with `Option(address, name, icon)`, as `RouterGui.addressOptions` |
| Delete, then Undo | `confirm(title, text, yes, () -> sendUndoable(action, inverse...))` |
| Help | the `help(page)` text; `openHelp(text)` from a "Show me" button |
| Toasts | the server's answer makes them; `toast(text, ok, undo)` otherwise |
| Live graph | `new Graph(series, accent)`, sampled in `tick()` |
| Icons | `Icon`; drawn by `python3 scripts/gen_icons.py`, append new ones at the end of both lists |

A dialog's values live in your own form object, so the body can be rebuilt at any time (`dialog.rebuild()`
after a choice which changes the fields). `model` returns what was chosen; leaving a changed form asks first.
`sendDialog` keeps the dialog open with the server's reason if it refuses, and lets the player save again
after "someone else changed this".

Words go in `en_us.json` as `gui.trunkline.*`; on the client `t("x")` is `gui.trunkline.x`, and
`verifyAssets` fails on a missing one. The server sends keys (`Health.Msg`), never sentences. Colours are in
`Theme`, with one accent per device type.

## Phone screens

The cellphone and the desk phone do not use `KitScreen`. Their views and actions are in `mod/gui/phone`
(`PhoneView`, `DeskView`, `PhoneAction`, `PhoneScreens`), their screens in `client/phone` (`CellScreen`, `DeskPhoneScreen`
on `PhoneShell`), and their words are `gui.trunkline.cell.*`. The same server rules apply.

## Testing

- Server: GameTests calling `Screens.open` and `act`, as `ScreenGameTests`; prove the effect with traffic.
- Client: `./gradlew :fabric:runClientShots -PuiShots` (or `:neoforge:`) runs `ScreenTests`, which clicks and types through the game's
  own mouse and keyboard callbacks in a hidden window and writes screenshots and `results.txt` to
  `reports/client/ui2/` (NeoForge: `reports/neoforge/client/ui2/`). Look at the screenshots.
  `WirelessScreenTests`, `ServiceShots` and `CellTests` are selected by the system properties
  `trunkline.wireless`, `trunkline.services` and `trunkline.cell` (each names an output directory). `ScreenTests`
  and `CellTests` both write `results.txt`, so give them different directories.

Two traps in owo-ui: a layout which has been mounted once does not lay out children added while it is
detached (make a new one), and `Sizing.fill` takes the parent's whole length, not what is left (use
`Sizing.expand` or `Ui.stretch()`).

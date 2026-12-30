# Cellphone backend

Everything behind the cellphone except its screen. The screen layer uses `dev.trunkline.mod.cell.CellService`,
`CellListener`, `CellState`, `PhoneData` and the page records in `dev.trunkline.mod.cell.web`.

## Rules for the screen layer

- All calls are made on the server thread. `CellService.current()` is null while networking is off.
- Every action takes the `ServerPlayer` who asked and the phone's id. It throws `NetException("not_held")`
  unless that player carries the phone now (inventory or cursor, alive, not a spectator). Pass the player
  from the connection, never one named by a packet.
- Refusals are `NetException` with a `code` (`invalid`, `limit`, `not_found`, `denied`, `rate_limited`,
  `exists`, `in_use`, `no_carrier`, `data_unreadable`, ...). Show a sentence, not the code.
- `answer`, `dial` and `resume` open the holder's microphone, so call them only for a click or key press of
  that player. `answer`, `decline` and `resume` take the call id the player was shown.

## Events

`CellService.listen(CellListener)`: `open` (the item was used), `changed` (the state or stored data differs),
`ringing` (show or remove the banner), `message` (a text arrived), `passwordChanged` (a saved network password
stopped working; told once).

## State

`state(player, phone)` returns `CellState`: number, domain, exchange, registered, online, address, network,
the kind of network ("ap" or "tower"), signal 0..4, carrier, unread, call (null when there is none), sign-up progress (null, "pending" or an error
code), settings and `revision`, which changes when stored data or the web page changed. `call.seconds` is
the time since the call was answered.

## Actions

| Area | Methods |
|---|---|
| Phone | `phonesOf`, `open`, `state`, `hostId` |
| Network | `networks`, `join(ssid, key)`, `join(ref, ssid, key)`, `connectKnown`, `leave` (choose automatically), `manual`, `knownNetworks`, `forgetNetwork`, `restoreNetwork`, `autoConnect`, `joinOpenNetworks` |
| Number | `signUp(exchange or "", name)`, `setNumber(number, domain, exchange, account, password)`, `removeNumber` |
| Calls | `dial`, `answer`, `decline`, `resume`, `hangup`, `mute`, `speaker` |
| Messages | `messages`, `conversation`, `send`, `deleteMessage`, `deleteConversation`, `markRead` |
| Contacts | `contacts`, `saveContact` (id 0 creates), `deleteContact` |
| Recents | `recents`, `deleteRecent`, `seenMissed` |
| Bookmarks | `bookmarks`, `saveBookmark`, `moveBookmark`, `deleteBookmark` |
| Settings | `settings(PhoneData.Settings)`: ringtone 0..5, silent, wallpaper 0..7 |
| Web | `web`, `shownWeb` (the person's screen: what is drawn is read), `navigate`, `back`, `forward`, `reload`, `submit(form, values by field index, submitter)`, `clearCookies` |
| Apps | `apps(AppsAction)`, `appScreen(target)`, `appAct(action, fields)` |

Message states: `SENDING`, `DELIVERED`, `STORED` (the exchange keeps it), `FAILED` (with an error code),
`RECEIVED`. `Message.verified` is false for an incoming text which did not come from this phone's exchange:
show `address` beside the sender.

A `WebPage` is blocks (heading, text with links, list item, preformatted, table as text, picture, form field,
rule) and forms. Pictures are nfp or bimg only, as palette-indexed cells. The server runs no script and
fetches only over the in-game network.

## Screens, lists and actions of installed apps

`web(...)` hands out the page with its `<section>` and `<phone-list>` filled in (`PhoneFill`); `Web.allowed` holds
the permissions of the installed app whose page it is (`PhoneTools.CALLS`, `TEXTS`, `CONTACTS`), or -1, and
`Web.screen` the screen shown. Screen actions `AppScreen` and `AppAct` change the screen and carry out one phone
action; `appAct` reads the permission again at each use. The data is read once for a page, and not at all for a
page without a list. A page which would put filled-in data into an `http(s)` address or form is refused by the
parser with the error `private_data`. Permissions, storage, the kept start page and the SIM's offers are in
`WebApps` (`data/trunkline/webapps.dat`).

## Fields which give an app senses

A page may ask the cellphone for three things, each with an ordinary form field. Nothing is read until the holder
presses the field's button; they are then shown the value and the site which will receive it, and it is sent only
if they agree and then send the form. The server makes the value (`WebBrowser.offer`, `CellService.sense`, screen
action `Sense`); what a page or a client says in its place is ignored. A field nobody agreed to is sent empty.

| Field | Submitted value |
|---|---|
| `<input type="location" name="where">` | `x,y,z,dimension`, for example `120,64,-33,minecraft:overworld` |
| `<input type="signal" name="net">` | `name,kind,strength`: kind `ap`, `tower` or `none` (`,none,0` without signal), strength 1 to 4. The name may hold commas: match `^(.*),(%a+),(%d)$` |
| `<input type="item" name="goods">` | `id,count` of the main hand, `minecraft:air,0` when it is empty. Nothing else about the item |

`placeholder` is the words above the button. A browser on a computer shows a plain text field, which anybody can
type anything into: a site must not treat these values as proof.

## Sound

A ringing phone plays its ringtone to its holder and, from the holder's place, to players within about 16
blocks. A text or app notice adds a short quiet ping for them. Both are limited per holder. In silent
mode nobody else hears anything and the holder gets a soft buzz.

## Secure sites and confirming

- `web.WebUrl` has `secure`; `WebFetch` (public) runs one http or https request from a phone host, with the TLS
  handshake off the server thread. `CookieJar` keeps `Secure` cookies to https.
- `CellService`: `answerConfirm`, `setPin`, `resetPin`, `vouchers`, `trusted`, `trust`, `distrust`, `show`. All need
  the holder. `answerConfirm` is for the screen only: it is in no public API and no program reaches it.
- `approve.ConfirmClient` fetches the text of one request from the installed app's site and signs it. The wire
  (`GET` and `POST /.trunkline/confirm/<id>` over https) is on the API page `trunkline.confirm`.

## Known networks

`PhoneData.wifi()` (`KnownNetworks`) holds up to 32 entries: name, kind, owner, password, auto-connect and
whether the password stopped working. `NetworkChooser` decides which network to use and needs no server;
`CellService` runs it every 10 ticks. Passwords are never sent to a client: a screen gets `Known.password`
(whether one is saved), and names a network in range by `CellService.ref`, not by its owner. A choice made by hand
is not saved: a phone which was off the network chooses by itself again.

## Limits

32 trusted authorities per phone.
100 contacts, 50 recent calls, 200 messages (500 bytes of UTF-8 each), 50 bookmarks, 32 cookies per phone;
2000 phones per world; 4 running phones per player. Web: 64 KiB per page, 32 KiB per picture, 4 pictures,
5 redirects, 15 seconds, 10 pages per 10 seconds.

## Storage and identity

The item holds only the component `trunkline:phone_id`. Data is in `data/trunkline/phones/00.dat` to `3f.dat` of
the overworld (spread by the phone's id), versioned. Data from a newer version or damaged data is left untouched and cellphones stay off.
A phone nobody carries is off the network. When two carried stacks have the same id (a copied item), one of
them gets a new, empty phone. A copy stored away while the original is carried is told apart only once both
are carried at the same time; until then whichever is carried is that phone.

## Network additions

- Carried phones are hosts with ids from `Phones.HANDHELD_HOSTS` (1 << 30) and one interface, `wlan0`.
- `Phones` has `receiveMessages`, `sendMessage` and `signUp`; `WirelessNetwork` has `signal`, `carrier` and `owner`.
- `NetEngine` has `surveyWireless`, `wirelessAccess`, `joinWireless`, `pickWireless`, `wirelessChoice` and
  `wirelessServed` for phones. Computers join as before.
- `SIGNUP` and `MESSAGE` follow [the phone protocol](protocols/phone.md). On the wire `call` equals the message `id`
  and `seq` is 1; `sentAt` is in milliseconds; an `OK` or `ERROR` to a `MESSAGE` carries `id`.

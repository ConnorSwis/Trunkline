# Cellphone: player guide

A cellphone calls, texts and opens web pages over the in-game network. Anything more is an app: a website made by a player. It needs no computer knowledge and never
reaches the real Internet.

Its sounds and a voice call between two people have **not** been tested.

## Get one

Craft it (grid rows separated by `/`): `IGI/IHI/IRI` with I iron ingot, G glass pane, H
[Wireless Network Card](GAMEPLAY.md#recipes), R redstone.

Use (right-click) it to open it; **Esc** puts it away, and it opens again where you left it (not passwords) until you leave the world. The phone only works while you carry it: in a chest or on the ground it is off.

**First steps** (the home screen's **?**, or the top of **Settings**) walks through signal, a number, texts,
calls, websites and what the padlock means, on the phone itself.

On its own the phone has a **Keypad**, **Texts**, **Web**, **Apps** and **Settings**. More comes as [apps](#apps).

## Get signal

Stand near an access point (about 24 blocks) or a radio tower (128 blocks, more with masts) that is cabled to a
network with a router. The first time, open **Settings > Networks**, pick the network and type its password. The
bars in the status bar show how strong the signal is, and the icon beside them whether it is Wi-Fi or a tower.

The phone remembers every network you join, with its password (32 at most; the longest unused goes first), and
connects by itself from then on:

- It takes a known Wi-Fi first, then a known tower, then, while **Join open networks** is on, an open Wi-Fi or
  tower; among equals the strongest. Access points with the same name and owner are one network.
- It moves from a tower to Wi-Fi once the Wi-Fi has had two bars for about 5 seconds, and back when the Wi-Fi is
  lost. A Wi-Fi which gives no address for about 10 seconds is left alone for a minute. It never changes network
  during a call or while something is being sent or loaded.
- A network of a known name but another owner is not joined by itself and never gets your password.
- A network you tap is kept while it is in range; **Choose automatically** ends that.
- Under **Known**, the cog forgets a network (with undo) or stops it connecting by itself. If a saved password
  stops working the phone says so once and waits for you to type the new one.

If the network sells access and you have none, the home screen says **Most sites here need a sign-up**; **Sign up**
opens the network's page. A website which the network holds back says at once
**This network needs a service before you can open this site**, with the same button; so it does when your time has
run out or your data is used up.

## Get a number

With signal and no number, the home screen offers **Get a number**. If the network names a carrier (the
demonstration's does), that is all you do. Otherwise type the domain of a phone exchange, for example
`north.craft`. There is no password to remember. You can add your name, which the exchange lists you as.
Your number is under **Settings > My number**; **Manual setup** is for an account the exchange's owner made.

## Set up this phone

If someone added you as a member of a domain which runs `membersd` (see [MEMBERS](MEMBERS.md)), no number has to
be typed. In **Web**, open your account page (`https://members.acme.craft/account`, or the page you joined on),
press **Set up my phone** and tap **Set up this phone**. The phone asks that site, shows the domain its
certificate proved and the number it would add, and waits for your tap on **Set up**. If the phone already has
another number, taking the new one is off until you switch it on. The phone gets a password of its own, never
yours. Remove it on the account page; a suspended account loses it too. The link works once, for 10 minutes, only
from the secure page on screen and only by your tap.

## Call

Open **Keypad**, type a number and press **Call**; **Redial** calls the last one again. A number on your own
exchange is just `101`; another exchange is `101@south.craft`. An incoming call rings while the phone is in your
inventory; with no screen open, a banner shows the keys to **Accept** (Y) or **Decline** (U), which you can change
under Controls > Trunkline. A **check mark** beside a caller means their exchange proved who they are.
**Unverified: claims to be 101** means it did not: anybody can claim a number, so a contact's name is not shown.
In a call you have **Mute** and **Speaker**. Sound needs Simple Voice Chat; without it a call connects silently.

### During a call

The call page shows **Mute**, **Speaker**, **Hold**, **Keypad**, **More** and **Hang up**.

- **Hold**: neither side hears the other until you press **Resume**. Only you can resume.
- **A second caller** shows as waiting: **Hold and answer**, **End and answer** or **Decline**. With the phone
  put away, the banner's keys hold and answer, or decline. A third caller gets busy.
- **Keypad** calls another number; the first call is put on hold. Tap the held call to swap between them.
- **Transfer** (under **More**): type or pick a number. **Transfer now** asks the person on your call to call it.
  **Talk first** calls it yourself; then press **Complete transfer**. Either way the others must press
  **Connect** themselves, and may press **Stay** instead. Until they are connected your call waits on hold.
- **Conference**: **Add call** (under **More**) brings somebody in, or **Merge calls** joins the call you
  hold with the one you are on. Up to 7 others. The person who started it sees everybody, whether each can hear,
  and can remove them; **End for everyone** ends it. Newcomers are announced before anybody hears them.
- **Exchange queues and menus** show your place in the queue, or the choices as big buttons.
- **Pick up** a ringing call of your group: dial `*8` and the number on the keypad, then answer.

### Missed calls and quiet

A missed call puts a badge on **Keypad**, which says who it was when you open it; an app which lists your
recent calls clears the badge too.

**Settings > Calls** has:

- **Do not disturb**: calls do not ring and show as missed.
- **Forwarding**: off, always, or when busy or no answer. Your exchange does it, and may have it switched off.
- **Blocked numbers**, with unblock. Their calls are turned away, and they are only told you are unavailable.
  Their texts are taken and thrown away: to them they look delivered.

The phone block has hold, swap, waiting calls, transfer, conference, redial, queues and menus too.

## Text

**Texts** lists what you received, newest first. Tap one to read it, then **Reply** or **Delete**. A text which did
not go out stays in the list as **Not sent**: open it and reply to try again. To text somebody new, tap an `sms:`
link on a site or use an app. A text is up to 500 bytes, roughly 500 letters. If the other phone is away, the
exchange keeps it and delivers it when that phone is back, for up to 7 days and at most 50 messages per number.
Texts carry the same check mark or **Unverified** as calls. Your exchange needs a certificate for any check mark
to appear (see [Services](SERVICES.md#verified-callers)).

## Contacts and settings

The phone keeps up to 100 names with a number and a note, so that callers and senders are shown by name. **Settings >
Contacts** lists them: **+** adds one, tapping one changes it, the bin deletes it. A site's *add contact* link opens
the same form. **Settings** also has **Networks**, **My number**, **Sounds** (six ringtones and silent mode),
**Wallpaper** and **About**.

## Web

Open **Web** and type a name such as `south.craft`. Back, forward and reload work as you would expect.
The tiles button is the **Start page**: your homepage, bookmarks and recently visited pages. Sites are not listed by
themselves.
The numbered button lists your **tabs** (up to six; **New tab** is at the bottom). The dots hold **Bookmark
this page**, **Bookmarks** and help. Pages are simple: text, links, forms and small pictures. No scripts.

### Secure sites

Type `https://` before the name for a secure site. A padlock beside the address means that what you send is
private on the way, and that the site really holds that name. It does **not** say who runs it. Tap the padlock:
if an authority vouches for the site you can choose to trust that authority, and its business name then shows
under the address, always with the domain. **Settings > Trusted authorities** removes one. If a site cannot prove
its name, nothing is loaded and nothing is sent.

## Search

The start page of **Web** has a search box once you have chosen a search engine. A network or the server may
**suggest** a homepage, a search engine or a list of sites; under **Settings > Homepage and suggestions** (and on
the start page) you press **Use** or **Dismiss**. Nothing is used until you choose it. A search opens
`http://<engine>/search?q=...` (see [SHARING](SHARING.md)).

## SIM card

A card may also offer up to 4 apps: **Hello** lists them with what they ask for, and one tap on **Install**
installs them. Nothing is installed without that tap, and without a signal the offer waits.

A written SIM card sets a phone up in one move. Pick the card up in your inventory and right-click the phone, or
hold the phone and use it with the card in your other hand. There is nothing to type: the phone takes the number,
saves the card's Wi-Fi networks, home page and contacts and shows **Hello**, with your
name if the card has one, and your number. Without a signal it says it will finish when there is one, and does.
(Put in from the inventory, the page shows the next time you open the phone.)

**Settings > SIM card > Take SIM out** takes it out. The number goes with the card; what was added to the phone
stays. In another phone the card sets up number, name, networks, home page and contacts again.

The tooltip of a written card shows its number and name; a crafted one is a **Blank SIM**. A card holds only what
its writer put on it: never approval keys, texts, call history, cookies or contacts you made. Whoever holds
the card has the number, so ask your provider to replace a lost one. A blank SIM can also take the phone's own
number, or a provider's one-time code, on the same settings page.

### Writing a card

Whoever runs the exchange puts a disk drive beside the computer running `pbxd`, puts a SIM in it and runs the exchange's
`/pkg/exchange/sim.lua`. It asks one thing at a time and Enter skips: number (the next free one is offered), name, Wi-Fi networks,
provider domain, home page, contacts such as a shop
or help desk, and the sites whose apps the card offers. Then it says **Ready. Put it in a phone.** The mod's own `sim read` shows a card without any password, `sim erase`
blanks it, and one line does it all:

```
sim write 205 --name Alice --wifi "Town" --password secret --contact "Shop 100" --app dial.town.craft
```

A Wi-Fi password written once is remembered in `/etc/sim.cfg` of that computer. It is shown to nobody on the card,
but server operators can read it.

## Apps

A secure site may offer to be installed (tap the padlock, **Install this site as an app**, or a link on its page).
It gets an icon. The install page lists what it asks for: to make calls and see them, to read and send your texts,
to read and change your contacts, to send notices. You can switch each off there, or later under the app's cog. A
notice only opens its page: it never approves or pays anything. The cog also mutes or removes the app. If the
site's name changes hands, the phone says so and you must install it again, and until then it may do nothing. A
phone holds up to 16 apps.

What an app shows of your phone is filled in by the phone and never sent to the site. Calls, texts and changes
happen only when you tap. An installed app opens even without a signal. If it asks for calls or texts you may
choose **Open for calls** or **Open for texts**: the Keypad or Texts icon then opens it, and the phone's own
keypad and list of texts stay under **Settings**. Examples of apps for calls and contacts and for texts are
`examples/dialler` and `examples/messages`.

## Confirm on your phone

A bank, shop, door or other service can ask you to confirm something. It does this through its installed app
([Apps](#apps)): a link on one of its pages opens a sheet with the exact text to be confirmed.

1. Read it to the end, then hold the confirm button, or cancel. Closing the sheet sends nothing.
2. With a PIN set, type it to confirm.

The phone signs exactly that text with a key it made for that app. Only the person carrying the phone can answer,
and only by tapping; no program can. Server operators can read the game's data, and nothing here is real money.
Programs: [`trunkline.confirm`](LUA_API.md#confirm).

### Phone PIN

Optional, 4 to 8 digits, under **Settings > Phone PIN**. It is asked before anything is confirmed, and to change
or remove the PIN. Cancel never needs it. The phone itself is not locked. After 5 wrong tries you wait 30 seconds,
then twice as long each time, up to an hour. It stops someone who picks up your phone, not a server operator.
Forgot it? **Reset PIN** removes the PIN and every app's key, so each site you installed has to learn this phone
anew.

## Set up a network for cellphones

1. Run a phone exchange on a computer and allow sign-up: type `pastebin run 9J8g5YaS exchange`, or copy
   `examples/exchange/` (it is not in the jar) to `/pkg/exchange` by hand. Then `/pkg/exchange/pbxd.lua init <domain> --signup on` and `/pkg/exchange/pbxd.lua`; see
   [Services](SERVICES.md#phones).
2. Cable an access point or radio tower to the same network.
3. Set its **Phone carrier** to the exchange's domain (access point: **Network** page; tower: **Channel** page), or from a computer next to it with
   `set({carrier = "acme.craft"})` (see [Lua API](LUA_API.md)).

## Start over

**Reset** clears the number, contacts, history, texts, cookies, keys, PIN, apps, known
networks and your choices. A SIM stays in, with its number. It is refused during a call.

## Troubleshooting

| What you see | What to try |
|---|---|
| No signal | Move closer to an access point or tower; check that it is cabled to a router. A network marked **Password changed** must be typed again. |
| A network says **carriers only** | It takes phones with a SIM of its carriers. A new SIM must first be registered once over another network, such as Wi-Fi; tap the network to see which it is. |
| Signal but no address | The network needs a router port that hands out addresses. |
| No "Get a number", or it says there is no carrier | Type the exchange's domain, or set the carrier on the access point. |
| Sign-up closed, full or too many | Ask the exchange's owner: `pbxd signup on`, `range`, `limit` (2 numbers per address by default). |
| Text stays "Waiting at exchange" | The other phone is off the network; it is delivered when it returns. |
| Page does not load | Check the spelling and your signal. A router may block your phone: ask its owner. |
| Phone does not open | Carry it yourself; only 4 cellphones per player run at once. |

Losing the phone loses its contacts and texts (and its number, unless that is on a SIM card) until you find that
same item again. Copying it in
creative mode makes a second, empty phone.

# Security

## Model
Trusted: the server, its operators and its files. Not trusted: other players, Lua programs, clients and
packet contents. The network is virtual: Trunkline opens no listening port, connects to nothing outside the
game, and has no Internet gateway. Simple Voice Chat, if installed, opens its own UDP port (default 24454).

## What is protected
- Source addresses are set by Java, so a program cannot forge them.
- Verified callers: a check mark means the caller's domain (through its exchange's certificate) signed that this
  number is calling or wrote these words. It proves the domain, not the person, and not who runs the domain.
  Anyone with the exchange computer's files can sign as any of its numbers.
- A route is advertised automatically only if the router's owner holds the prefix or both routers trust
  each other.
- Devices are locked to the player who placed them. Changes from a program need the admin password
  (stored as a salted PBKDF2 hash, attempts rate-limited). A device with a password also shows nothing on screen
  until it is typed, to anyone. The password does not stop the block being mined or picked up; "Only the owner can
  remove it" does.
- A locker can be broken only by its owner, an operator or a player in creative mode, also by machines which ask
  the server's block break event. Withers and the ender dragon leave it, and destroying its item spills nothing.
- Domain changes are signed with Ed25519 over a one-time nonce.
- Chat, mail and phone registration use a challenge response; the password is not sent at login.
- Screens are only a view: the server checks permission, distance and every value of each action. A player
  without permission gets a read-only view.
- Cellphone actions are accepted only from the player carrying the phone.
- Queues, sockets, message sizes and request rates have limits.
- Only a person can answer a call or open a microphone, by using the phone block or confirming the server
  prompt. Commands run on a player's behalf are refused for this. Lua never receives audio; nothing is
  recorded.
- The browser never executes anything from a page.
- https (and `secure.connect`) is TLS 1.3 between the two computers: others cannot read or change it on the way,
  and the other end proved that it holds a certificate made with the key of the domain's owner. There is no
  option to continue without that proof. The padlock proves the domain, not who runs it: see [TRUST.md](TRUST.md).

## Providers and customers

A home router whose internet side is cabled to an access router is a customer line. These are decided by the server.

### Who may do what on a router

Everything has one of three levels. **Anything not listed here needs MANAGE.** MANAGE is the device password (or
rights the owner gave a computer), or, with no password, being the owner or an operator. HOME is the home password of
a managed router. NONE is anybody who can reach the block or the computer beside it.

| Way in | NONE | HOME | MANAGE |
|---|---|---|---|
| Screen | the password prompt (a managed or password router) | Overview, Internet (own line, port forwards), Devices (names, reservations, block, forget), Access (approval, waiting, home password), home-side ports, Rules | everything |
| Screen packets | nothing | only the actions of those pages, never on the outside side | all; the managed switch also needs the owner or an operator |
| Lua methods | `info` (bare; counters if not managed), `unlock`, `requestAccess`, `access` | `info` (with name and counters), `set({name=, approval=, homePassword=})`, `ports`, `setPort`, `devices`, `device`, `setDevice` (name, address, block, approval), `rules`, `setRules` (firewall, forwards) | every method |
| Events to a computer | none | none (ask `devices({only="waiting"})`) | as before |
| Network Analyzer, `/trunkline diagnose` | refused while locked | refused | yes |
| Facts page, device name in other screens | hidden | hidden | yes |
| Dye, upgrade items, factoryReset, Reset button | refused | refused | yes; a protected device only its owner or an operator, on the screen |
| Wrench turn and pick-up, mining, machines and other mods' players, explosions | only if the device is not protected | only if not protected | owner, operator or creative mode if protected |
| `/trunkline password`, `rights` | no | no | owner or operator |
| Placing the item of a picked-up device | keeps owner, settings, managed switch and home password | | |

Wrong passwords are limited the same for both passwords: 5 a minute for each player or computer and device, 30 for one
device from all computers together.

"Only the owner can remove it" is a switch on every device with a password page, off by default and always on for a
managed router. Only its owner or an operator can change it. A protected device is not broken, wrenched, reset,
moved by Create or blown up by anybody else; a wither's or the ender dragon's block breaking is not stopped. The
masts standing on a protected radio tower are protected with it, and only its owner adds to them.

### Protected cables

A cable (copper, fibre or patch, also laid with the spool) belongs to whoever placed it. It is **protected** while it
is joined, through cables, to a protected device of the same player. For everybody but that player, operators and
creative mode:

- it is not mined, wrenched, dyed, stripped, pushed by a piston, blown up, or washed away by water, lava or a bucket,
  and neither is a block a protected patch cable lies on;
- nothing of theirs is newly joined to it by placing, dyeing or turning. The exception is a home router, which may be
  put beside it on any side: that is how a customer connects;
- their cable taps read nothing on it, also ones which were there before.

Cables from older worlds, those placed by commands, structures or `/clone`, and those a piston has moved have no
owner and are free for all.

### What a customer cannot reach

- The provider's side takes no route from a router of another owner on its cable, gives it no address but its line's,
  and drops what it sends with another source address, unless both trust each other. Such a router, any role, takes no
  address on that network and hands none out. Of access routers of different owners on one cable, the one which was
  there first is the provider, until it is removed, stops being an access router or is no longer on the cable; being
  unloaded, restarted or switched off is not enough. Where two served cables are joined, the one with customers wins,
  then the older.
- A home router never joins a side which reaches a provider to its home network, whether chosen as internet side or
  not, and remembers it while the provider is away.
- Unasked traffic from the street is refused by the home router (NAT). An address the provider leased or reserved
  cannot be taken over by hand.
- A line is the home router's: a fresh router has no record there and, where the provider requires service, is restricted.
- A blocked line also blocks every other home router of the same player at that provider, until restored. A managed
  router is the provider's own, so its block is for that line only.

### What a customer can still do

- Cut, tap or extend an **unprotected** street cable. The street cable is not encrypted and anybody on it can talk
  to the others on it directly, without passing the provider's router (their home routers still refuse unasked
  traffic).
- Cut a piece which is not the provider's (no owner, or somebody else's) in the middle of a street: what is behind it
  is no longer joined to the protected device and becomes free.
- Get round a block with a router of another player, or with a computer put straight on an unprotected street.
- Set a home router's internet side by hand to a side with no provider and use it as they like inside their house.
- Fill the address range of a street with devices, and load it with traffic.

## What is not protected
- A locker code which a program sets or looks up over the network crosses the cable as readable text. The key stops
  strangers from giving the locker orders, but whoever can read that cable (a cable tap, or a computer on the same
  network) can read the code. Set codes at the locker, or with a computer beside it, where that matters.
- A password does not protect the cable behind a router. Whoever may break the router can put their own in its place
  and use the cable; "Only the owner can remove it" prevents that for players.
- Device approval is checked by the router, and by a switch which has approval on. A computer which types its own
  address in by hand can still talk to the other devices on the same cable unless the switch it is plugged into asks
  for approval.
- **Do not treat anything in the game as secret from server operators**, who can read the keys and data of every
  computer, https or not. Do not reuse a real password anywhere in the game.
- Plain `http`, chat, mail and texts are not encrypted.
- A locker controlled over the network proves its key without sending it, but the codes themselves are sent as
  written: whoever can read the cable or Wi-Fi on the way, with a cable tap for instance, sees them. A program next
  to the locker, or on its wired modem, puts nothing on the network.
- Registering a chat account sends a verifier over the network. A stolen verifier can log in to
  that server.
- Network passwords a cellphone has saved are stored in the world data as written
  (`data/trunkline/phones/`). They are not sent to any client, and whoever carries the phone can use them.
- Phone account passwords are stored in the world data as written, because the challenge needs them. A
  `phone` program that is told to save a password writes it to the computer's disk.
- Blocking a computer or phone stops that device, not the player: another can still join unless the network has a
  password. Only a blocked customer's home routers are followed (see above). A router block affects traffic through that router, not within the same network.
- Whoever holds a cellphone has its number, contacts and messages. Cellphone data is stored in the world.
- The optional phone PIN only guards confirmations and changing the PIN. It stops another player
  who picks up the phone. It does not protect against a server operator, who can read and change the world data
  (a 4 to 8 digit PIN can be guessed from its stored hash).
- Sign-up lets anyone who can reach the exchange take a number, within its limits. A **Phone carrier** is chosen
  by whoever owns the access point or tower, so "Get a number" trusts that owner.
- Texts are not encrypted, verified or not.
- Mail is not encrypted.
- Web forms sent over plain `http`, including passwords, travel unprotected.
- Site certificate keys are plain files in `/.trunkline/certs`. Whoever copies one can pose as that site until it
  runs out (30 days at most), or until the domain gets a new owner key.
- An authority's word is only as good as its operator. If an authority's site key leaked, an endorsement could be
  dated back into the life of that certificate (90 days at most).
- Which authorities a computer trusts is a file on it; a program running there can change it.
- Domain private keys are plain files in `/.trunkline/keys`. Anyone who can read the computer's files can
  take the domain.
- Anyone with physical or file access to a computer can read and change its programs and data.
- An **Unverified** caller or sender is only a claim: a direct call, an exchange without a certificate, or
  a forgery. Phones never put a contact's name on such a claim.
- People standing near a caller hear them through normal proximity voice chat.
- Web applications have full access to their server computer.
- An open wireless network, or one with a shared key, lets anyone in range join.

## Cards, apps and SIMs
- A locker's keypad works only for a person who is really connected. Computers can ask nothing of it unless they hold
  its key, or its owner switched attached control on; then any computer beside it or on its cable reads every code.
- A web app gets only the permissions its holder leaves on: notices, calls, texts and contacts. The phone fills
  calls, texts and contacts into the page itself; the site never receives them, and it calls, texts or saves only
  on the holder's tap. No app gets the microphone or a location (a form field can ask for the place, and the holder
  sees the value before it is sent). A notice can only open a page of its own site.
- A SIM holds a number, how to sign in to its exchange, and what its writer put on it (Wi-Fi passwords). Whoever holds the card has the number until the provider replaces it.
- What removes blocks without asking anybody (an explosion, `/setblock`, some machines of other mods) can still take
  a locker down. Its item keeps the goods and the owner, but it can be carried off.
- Call records hold who called whom and for how long, never words or sound.

## Reporting
Report a security hole privately, as [SECURITY.md in the repository root](../SECURITY.md) says.

# Known limitations

The mod is in alpha. The limits of the locks, lockers, approval, routing and phones are listed in
[How it works](HOW_IT_WORKS.md#13-known-limits).

## Testing
Very few people have played it. Never tested:
- A voice call between two real people, or any call with human voices or sound checked by ear.
- Two people with game clients playing together.
- A load test of several hours.
- Anything but macOS arm64 for development. Minecraft 1.21.1 only.

## Networking
- Only https (and `secure.connect`) is encrypted; plain http, chat, mail and texts are not
  (see [SECURITY.md](SECURITY.md)).
- An https server holds at most 32 certificates.
- Of two exactly equal routes, which one a router uses is not promised and may change between versions.
- The limit on changes of network settings also counts a player changing a computer's card on its screen.
- 32-bit addresses only; AAAA records do not apply. No Internet access.
- Delivery takes at least one tick per direction. A datagram round trip is typically about 100 ms and a
  web page about 200 ms.
- A change to cabling is worked out on the server thread for the network it touches, so one single network of a
  very large number of cables is still the expensive case. Join areas by router, radio or fibre.
- All computers share one packet budget. A per-computer cap limits flooding, but a server with many flooding
  computers was not re-measured after that cap was added.
- Packets to an unloaded or powered-off computer are lost. A server rack is needed to run one unattended.

## Protected cables
- Protection goes through cables only. A switch or other device in the street ends it: switch "Only the owner can
  remove it" on there too.
- A customer cannot run a cable of their own from their house to a protected street: the router stands beside it, or
  the provider lays the cable to the house.
- Not stopped: withers and the ender dragon, operators and commands, other mods which move blocks without asking, and
  sand or gravel falling from under a patch cable.
- A full block placed beside patch cable can part two pieces which meet round an edge; the cable itself stays.
- A block space of patch cable belongs to whoever placed its first piece.
- A protected cable is also kept from the owner's own explosions and pistons.
- A cable tap which stands against a switch or other device, not against a cable, reads what passes that device.
- A refused placement or bucket can flash on the player's own screen for a moment before it is put right.

## Screens
- On the confirm sheet Minecraft may draw a number beside right-to-left letters in another order than it was
  written. The signed bytes are as written.
- Every client needs owo-lib; on NeoForge the server needs it too.
- A Fabric game without owo-lib stops with a crash report which names it.
- The fax machine and the desk telephone turn pages instead of scrolling. The router, switch, tower and other
  device screens still scroll where their contents do not fit.
- Device names belong to a router: another router does not know them.

## Looks
- Fabric with Sodium older than 0.6 needs Indium beside it: without Indium, patch cables and the plugs on cables are
  not drawn (the game log says so once, at start). Sodium 0.6 and newer need nothing.
- Two cables which reach into one low device, one of them from above, can cross there and flicker.
- Device lamps lie just in front of their face; from very far away they may flicker (not measured).

## Protocols
- HTTP subset: no chunked bodies, no client-side scripts.
- Chat is IRC-style and not RFC compliant; standard IRC clients are not supported.
- Mail is not SMTP or IMAP. 32 KiB per message.
- DNS uses JSON messages, not the real wire format.

## Telephony
- An exchange's hook decides only about what passes the exchange: phones which call each other directly, calls to
  another domain when a phone's own exchange does not answer, and a changed client are outside it.
- Audio needs Simple Voice Chat, installed separately (All Rights Reserved), and its UDP port (default
  24454). Without it calls connect but carry no sound.
- Audio travels over the voice mod's transport, not the virtual network: virtual bandwidth, latency and
  firewalls affect signalling and whether the call stays up, not sound quality.
- Only phone blocks and carried pocket computers carry audio.
- No voicemail, recording or speakerphone pickup of bystanders.
- Verified callers need a certificate at the caller's exchange and a registry node in reach of the phone. A
  number without a domain, a direct `ip:` call, or a phone not logged in is Unverified, and so are texts
  between exchanges when the receiving one delivers under another name<!-- extras --> (`pbxd alias`)<!-- /extras -->.
- A call signature lasts 60 seconds: phones rung later than that in a long hunt list show Unverified.
- A signed text stays valid for 8 days, so the exchange that delivers it could deliver it again to the same
  phone after it was deleted there.
- A phone which saw a domain's key checks against it for up to 5 minutes after the domain changes owner.

## Cellphone
- On the network only while carried (inventory or cursor); at most 4 running per player, 2000 per world.
- Contacts, texts and history belong to the item. Lose it and they are unreachable until you find it again.
- A desk phone's recent calls are forgotten when the server restarts.
- Per phone: 100 contacts, 50 recent calls, 200 messages of 500 bytes, 50 bookmarks, 32 cookies.
- The exchange keeps at most 50 texts per number for 7 days.
- When very many phones join at once, some wait for their exchange to answer a second time (200 at once: about
  35 seconds).
- Web pages are plain: no scripts, 64 KiB per page, 4 pictures of 32 KiB, 10 pages per 10 seconds.
- Only https pages are encrypted. Data is stored in the world.
- No cellphone voice call has been tested by a person.

## Networks and calls on paid Wi-Fi
- A cellphone on a closed (paid) network without service rings for calls which its own exchange sends to it. The
  exchange has to be at a free address of that network. A direct `ip:` call does not get through.
- What such a call may move past that is limited to signalling: datagrams of at most 8 KiB, 16 KiB at once and
  512 bytes a second for one card, and at most 2 hours from when the exchange introduced it. A longer call drops.

## Service, bank and authorities
- A closed router carries only traffic which starts or ends at a card on its own networks (or at a free
  address). Close the router your customers are plugged into, not one which only passes other routers' traffic on.
- Anyone with a bank account can send you payment requests. Eight waiting ones fill your queue, and your own
  transfers fail until they are answered or lapse (3 minutes).
- A shop or provider refuses new orders from an address with 5 unpaid ones, and from everybody at 200. Somebody
  with many computers can keep buyers out until those links lapse (an hour by default).
- An endorsement is checked against the authority's certificate at the date the endorsement gives. Somebody who
  kept an expired authority key and certificate can backdate a new one.

## Calls, members and businesses
- Names of others in a conference show as unverified unless the call to the host is itself verified (a number
  you dialled yourself is not).
- A blocked sender sees a text as delivered.
- A removed member's rented web space keeps the name until the host's owner removes it.
- While a site has not heard from the members server since it started, it opens no local accounts.
- The page a desk list is on is shared by everyone looking at that desk.
- `biz.pay` asks the bank about a refund when the order is claimed; if the bank does not answer then, the
  payment receipt already checked is what counts.
- An event receiver which crashes in the middle of an event runs it again when it is repeated.
- A web server set up by hand to serve a folder under `/srv/sites` serves that application's private data.
- Anyone with an account can fill a site's 256 sessions by signing in often enough (sign-ins are rate limited).

## Examples, records and events
- An example copied from `examples/` is a copy: a newer mod does not change it until you copy it again.<!-- extras-only -->
- Call records come from the phones. A modified client can report less than it used, and direct `ip:` calls have
  none.
- A replaced SIM may still be admitted by a mast until its pass runs out (72 hours at most).
- One web app per host. Notices wait at the site until the phone fetches them; the phone must be carried.
- Locker items are saved with the chunk and inventories with the player, as with a chest: a killed server can lose
  or repeat a collection.
- Events are hints and can arrive twice or with a gap; read the record to be sure.
- A bank built from `biz.checkout` alone takes its owner's word for coins paid in.
- Call records, carrier agreements and billing are tools: there is no ready program which sends your bills.
- A locker works by hand; a program is optional. It is loaded by program only from inventories which are ordinary
  containers (chests, barrels, hoppers). A code has 4 digits: the keypad lockout slows guessing, it does not make a
  locker a safe.

## Cables, routers and lockers
- One cable is shared: a computer which floods it slows or loses the others' traffic on that cable. A home router of
  one's own keeps a house apart, and a speed limit in a line's service holds that line back.
- Locker codes set or looked up over the network are not encrypted on the cable ([Security](SECURITY.md)).
- Whoever may break a locked router can use its cable.
- A computer with a hand-typed address still reaches its neighbours behind a router with approval, unless the switch
  asks for approval too.

## Devices which keep their state
- A recipe of a pack or another mod which uses a device item as an ingredient consumes what was set up on it. The
  record stays in the vault, so an operator can give the device again. No recipe of Trunkline takes a device.
- The clearing recipe is a special recipe: recipe viewers show it only as far as they show those. The item's tooltip
  says how to clear it.
- Crafting clears the record when the game, or a machine which crafts as the game does, asks for what remains of the
  ingredients. A machine which does not ask gives the blank item and leaves the record waiting.
- `/clone` of a device which never needed an id copies its settings.

## Loaders
- NeoForge is the newer build. The only owo-lib for NeoForge 1.21.1, which draws the screens, is a beta. The Simple
  Voice Chat build used for NeoForge is a beta too.
- A dedicated NeoForge server advertises itself to the local network by default
  (`advertiseDedicatedServerToLan` in `config/neoforge-server.toml`). That is NeoForge's setting, not Trunkline's.
- A client and a server on different loaders are not supported.
- Moving a world from one loader to the other is not supported. Keep a backup if you try it.


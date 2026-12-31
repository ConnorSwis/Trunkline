# Decisions

What is settled, and why, so that nobody argues it again or undoes it by accident. Newest first. Add an entry when
something is decided which the code does not explain by itself: date, decision, reason, what follows. An entry which no
longer holds is marked "Replaced by", not deleted. The technical design decisions are in
[ARCHITECTURE.md](ARCHITECTURE.md), mainly section 8b.

## 2026-12-30: One verify command, side by side where possible
`scripts/verify.py` runs the existing Gradle tasks and scripts and adds nothing of its own to them. A target which could
not run is reported as such and is not a pass. The website, wiki and documentation server are tested in Cloudflare's
own runtime on this machine, not against a mock.

## 2026-12-30: Downloads lead to CurseForge first
The website's buttons lead to the file pages there, with the GitHub release as the second way. Every release therefore
needs new file ids in `gradle.properties`.

## 2026-12-30: A documentation server for coding assistants
`deploy/mcp` answers from the wiki's text. It holds no state and no secrets.

## 2026-12-29: The wiki has at most 16 guides
Forty-one were too many to be read. Each mechanism is explained once, in full detail, and in few words; reference facts are
generated. Nothing is on a page only to fill it.

## 2026-12-31: It is a CC: Tweaked add-on
Introduce it as "a CC: Tweaked add-on which adds the internet to Minecraft". The headline below stays.

## 2026-12-29: "It adds the internet to Minecraft"
This is the headline everywhere. Said beside it: inside the game world, not a connection to the real internet.

## 2026-12-28: No backwards compatibility while versions are 0.x
A clean design matters more than old worlds and programs. No migrations, aliases or upgrade tests; the changelog says what
stops working. This is permission to replace, not a reason to rebuild what works.

## 2026-12-28: Finished programs live in examples/, not in the jar
Mail, chat, telephone exchange, hosting, bank, shop. The mod gives tools: test every idea with "is this a tool, or
somebody's business?" Doing well should come from knowledge, so there are no setup wizards or one-click services either.

## 2026-12-28: The phone has no built-in apps
Players' programs and pages get the phone's tools, and players can install apps made by players.

## 2026-12-28: Devices are full blocks
Each has its own colour and one large emblem. Small gadget-like models of thin parts read as nothing and were rejected.
Nothing stands at the foot of a radio tower but plugs for cables. Exception: the access point on a floor is a small box.

## 2026-12-28: The locker opens at its keypad
For everybody, four digits. Managing it is behind a button and a password.

## 2026-12-28: Lua can do what screens can
Every setting a player reaches on a screen is reachable from a program with the same rights.

## 2026-12-26: Everyday things must be clear by using them
Access cards, readers, scanners and payment terminals were removed for this reason; other mods have them. A SIM card
only has to be put in. Before adding a block: would a player understand it without a manual, and does another mod have it?

## 2026-12-26: One source, two builds
Fabric and NeoForge from one shared `common/`. Mixed loaders between client and server are not supported.

## Standing: licences and names
MIT for our code. CC: Tweaked files are never copied. Simple Voice Chat is optional, never bundled. The use of AI tools
is disclosed in one line in the README and on the project page; commits carry no credit lines.

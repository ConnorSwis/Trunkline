# Admin

## Commands

| Command | Who |
|---|---|
| `/trunkline status` | anyone sees their own racks; operators also the server's counters |
| `/trunkline diagnose <pos>` | owner, operator, or a player within 8 blocks |
| `/trunkline diagnose <pos> to <address> [port]` | owner of the interface at `<pos>`, or operator |
| `/trunkline password set <pos> <password>`, `password clear <pos>` | owner or operator |
| `/trunkline rights <pos> <computer> <rights>` | operator; gives a computer rights on a router, `none` takes them away |
| `/trunkline rack list` | own racks; operators see all |
| `/trunkline stats [--json]`, `stats storage`, `stats reset` | operator |
| `/trunkline rack enable <pos>`, `disable <pos>` | operator |
| `/trunkline phone answer\|confirm\|decline <token>`, `hangup`, `mute on\|off`, `status` | the player, typed or clicked in person (not command blocks or `/execute as`) |
| `/trunkline devices list [player]`, `info <id>`, `give <id>`, `clear <id>` | operator; see [Moving and resetting devices](DEVICES.md) |

Chat commands may be logged by the server, including passwords; prefer the device screen.

## On the screens

Operators can open and change any device, switch racks on and off on the rack's screen, and delete names on the
registry's screen. Players who do not own a device can only look.

Players need owo-lib installed. A Fabric dedicated server does not; a NeoForge server does (see
[Install](INSTALL.md)).

## Configuration: `config/trunkline.json`

Written with defaults on first start, and read at each start of a world. Every setting is listed in
[Configuration](CONFIGURATION.md); what each limit does when it is reached is in [LIMITS](LIMITS.md).

## Data and backups

World data is in the overworld's `data/` folder: `trunkline.dat` (network, names, device names, reservations),
`trunkline/` (cellphones, fax books, web apps, SIMs, lockers, broken devices). See
[what a server keeps](LIMITS.md#what-a-server-keeps-and-writes) and [backup and restore](#backup-and-restore). Service files are on
the computers' own disks (`computercraft/computer/<id>/`). Back up the whole world with the server stopped,
and before updating: a newer data version is not overwritten by an older mod.

## Backup and restore

- Back up the whole world folder while the server is stopped, or after `/save-all flush`.
- The mod keeps `*.bak` beside each of its data files. If one cannot be read it is copied to `*.damaged`, the
  `.bak` is used and the log says so. Do not delete `.bak` files while the server runs.
- Computers' files are in `<world>/computercraft/computer/<id>/`. A bank's books are the file
  `/srv/bank/journal` on its computer: copy it, never edit it.
- Keys of domains (`/.trunkline/keys` on the computer which registered them) are the ownership of the name. Keep a
  copy.
- Update the server and every player together.

## Safety and privacy

- Traffic is not encrypted, and operators can read world files, including phone account passwords. Tell players
  not to reuse real passwords.
- Cellphones: at most 4 running per player and 2000 per world. Exchange owners control sign-up and can list
  waiting texts (without the words)<!-- extras --> with `pbxd messages`<!-- /extras -->.
- Trunkline opens no network ports. Voice uses Simple Voice Chat's UDP port (default 24454).
- Phone audio is relayed only while both ends are in the call and each player acted in person. Lua never gets
  audio; nothing is recorded by Trunkline.

## Performance

Start with [Running a light server](LIMITS.md#running-a-light-server) and
[Finding an expensive service](LIMITS.md#finding-an-expensive-service). Packet capacity is shared by the whole
server, so many flooding computers can degrade others.

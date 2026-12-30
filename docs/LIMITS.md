# Limits, units and running a server

The one reference for operators: what is limited, in which unit, which key changes it, how far it reaches and what
happens when it is full. Keys are in `config/trunkline.json`; the whole file is listed in
[CONFIGURATION](CONFIGURATION.md). Restart the server after editing it.

Units: `bytes` are simulated data or data on disk (see the column), `ticks` are server ticks (20 a second), `ms` are
milliseconds of real time, KiB is 1024 bytes. A limit with no key is fixed in the program.

**How overload behaves.** A feature which is full refuses *new* work with an error code and keeps what it has.
`limit` = a count is reached, `quota` = the feature's own bytes are used up, `storage_full` = the server's disk
reserve, `busy` = try again shortly, `rate_limited` = too often. Debts, unfinished operations, unread or
unacknowledged items and players' documents are never thrown away to make room. Only disposable data (counters,
status, finished history, old log generations) rotates.

## Contents
- [Running a light server](#running-a-light-server)
- [Finding an expensive service](#finding-an-expensive-service)
- [When the disk fills](#when-the-disk-fills)
- [Server limits](#server-limits), [Network and carriers](#network-and-carriers),
  [Phones, web apps and notices](#phones-web-apps-and-notices), [Fax and printing](#fax-and-printing),
  [Lockers](#lockers), [Programs on computers](#programs-on-computers)

## Running a light server

A town of idle devices should cost little: nothing in the network works just because it exists. These settings and
habits make a difference, in order.

1. **Racks.** Only server racks keep chunks running. Keep `racks.maxGlobal` as low as your town needs, and look at
   `/trunkline rack list` for racks whose owner has not been seen. `racks.offlineExpiryHours` stops them; it is `0`
   (off) so that unattended businesses keep working.
2. **One large connected cable sheet is the expensive case.** A change to a network is worked out only for the part
   it touches, but a single network of 100,000 cables is one part. Join areas by router, radio or fibre rather than
   one floor of cable. Figures for your own machine come from `/trunkline stats`.
3. **Overload is bounded, not dropped.** `limits.netMillisPerTick` (4) is the most the network spends in a tick;
   what does not fit waits. Raise it on a fast machine with much traffic, lower it if the network is the largest part
   of your tick time.
4. **Per computer budgets** (`limits.hostPacketsPerTick`, `hostPacketBurst`, `broadcastPerSecond`) stop one computer
   from taking the whole budget. Lower them for a public server with strangers.
5. **Domains** are capped by `registry.maxDomains`; phones, SIMs and faxes by their keys below. Lower a
   cap to fit a small server; existing items are never removed when a cap is lowered, only new ones refused.
6. **Disk** grows with what players save: see [When the disk fills](#when-the-disk-fills).

The network engine does not force chunks to load for monitoring, apps or delivery retries.

## Finding an expensive service

`/trunkline stats` (operators only) shows the network time, queues, drops, devices, racks, the busiest computers
(by computer id, never what they visited), the stores and free disk.

| Command | Shows |
|---|---|
| `/trunkline stats` | the summary above |
| `/trunkline stats --json` | the same with every counter under a stable name (`s2c.<payload>.bytes`, `store.writes`, `net.drops.<reason>`) |
| `/trunkline stats storage` | files and size of the mod's and the computers' folders; at most 50,000 files, once a minute; allocated space is an estimate |
| `/trunkline stats reset` | starts counters and timings again |

Figures marked `1m` cover the last whole minute of game time; timings cover the last 1200 runs. Set
`stats.enabled` to `false` to stop time measuring (counters stay).

To look closer:

1. Note the busiest computer ids in the summary, then find them in the world with the analyzer, or ask their owner.
2. On a router, the **Traffic** page and `devices()` show (`used`) bytes per device; a program which unlocked the router can
   read `history(...)` for the last 60 minutes (bytes, packets, drops by cause).
3. `net.drops.queue_full` or `rate_limited` rising means something sends faster than it is allowed: look at the
   busiest computers. High `store.writes` means a program or service changes saved data very often.
4. A service on a computer is inspected on that computer: `service status`, `service logs <name>`.

Payload bytes are counted before compression, on the server only; singleplayer sends nothing over a wire.

## When the disk fills

Below `storage.reserveMB` (256 MiB free; `0` turns the check off) new phones, documents, domains and disposable data
are refused with `storage_full`. Changes to what already exists, receipts and balances are still written. Nothing
is deleted. A write which fails keeps the old file and is tried again. The log warns at most once every few minutes.

What to do:

1. Free disk space on the server machine (old world backups and logs are the usual large items; the mod's own
   files are reported by `/trunkline stats storage`).
2. The mod's files are in `<world>/data/trunkline*`. `*.bak` is the previous version of a file, `*.damaged` a copy
   of one which could not be read. Never delete a `.bak` while the server runs.
3. Computers have their own disk quota set by CC: Tweaked (`computer_space_limit`), and programs on them report
   `limit` or `quota` when it is used up. That is separate from the server's disk. `trunkline.log` files rotate and
   old generations are deleted to fit the newest line; a bank refuses new business when its computer is nearly full.

`storage.asyncSaves` (`true`) writes large saves on one background thread; `false` writes on the server thread.

## Server limits

| Key | Default | Unit | Scope | When reached |
|---|---|---|---|---|
| `limits.netMillisPerTick` | 4 | ms per tick | server | delivery waits, nothing is dropped |
| `limits.hopsPerTick` | 4000 | packet hops | server | queued for the next tick |
| `limits.maxInFlight` / `maxInFlightPerHost` | 16384 / 1024 | packets | server / computer | `queue_full` / `rate_limited` |
| `limits.hostPacketsPerTick` / `hostPacketBurst` | 40 / 80 | packets | computer | `rate_limited` |
| `limits.broadcastPerSecond` / `broadcastBurst` | 5 / 20 | packets | computer | `rate_limited` |
| `limits.topologyDebounceTicks` / `topologyMaxDelayTicks` | 4 / 20 | ticks | server | new cables apply after this quiet time, at the latest after the maximum |
| `limits.settingsBurst` / `settingsRefillTicks` | 256 / 10 | changes / ticks | computer | `rate_limited`; unchanged settings are free |
| `limits.maxSavedInterfaces` | 4096 | settings | server | longest unused forgotten; a fixed address never is |
| `limits.maxSockets`, `maxSecurePerHost`, `maxSecure` | 64, 64, 1024 | connections | computer, computer, server | `limit` |
| `limits.maxLeases` | 240 | addresses | router port | no further address |
| `limits.copperRun` / `fiberRun` | 64 / 1024 | blocks | cable run | no link |
| `limits.copperBytesPerTick`, `fiberBytesPerTick`, `radioBytesPerTick` | 32768, 262144, 16384 | simulated bytes per tick | port | paced; queue of `portQueuePackets` (128) |
| `limits.maxDatagram` | 8192 | bytes | datagram | `too_large` |
| `racks.maxPerPlayer` / `maxGlobal` | 2 / 16 | racks | player / server | rack stays off |
| `racks.maxInterfaces` | 8 | interfaces | rack chunk, no player near | further ones not connected |
| `registry.maxDomains` | 4096 | domains | world | new names refused |
| `registry.quotaPerOwner` / `quotaPerComputer` / `quotaPerPlayer` | 8 / 16 / 32 | domains | key / computer / player | refused |
| `registry.leaseDays` | 90 | days of running server | domain | expires; 7 days to renew |
| `registry.delegatesMax` | 4 | helpers | domain | `limit` |

## Network and carriers

| Key | Default | Unit | Scope | When reached |
|---|---|---|---|---|
| `network.backbone` | `limited` | mode | world | `limited`: no pair inside one dimension; `off`: no pair |
| `network.crossBytesPerTick` | 16384 | bytes per tick | one owner, one pair of dimensions | paced |
| `network.crossWorldBytesPerTick` | 65536 | bytes per tick | world | paced |
| `network.transitMax` | 32 | agreements | router, sold and accepted each | `limit` |
| `network.leasesPerBase` | 16 | carriers | mast or access point | `limit` |
| `network.statsSubjects` | 512 | links counted by minute | server | quietest dropped, counted again when it moves |
| `network.simsMax` | 2000 | SIMs | world | activation refused (`limit`) |

Fixed: 16 destination ranges per agreement; 1024 device records (names and blocks may be as many), 256 reserved addresses, 4096 receipts and 32 neighbour
preferences per router; 256 operation ids per mast, none younger than 24 h dropped (`limit`); 128 subscriber usage rows and 4096
admissions per mast; a SIM pass admits for at most 72 h; 60 minutes and 16 up/down changes of link counters; 16
signed checks waiting and 256 cached. A full or used-up agreement is kept, never removed. A router, access point or tower takes 32 written requests at once (a router 64, then 5 a second),
then one a second (`rate_limited`); an operation which was applied before is always answered.

Fixed, for telephone calls which an exchange introduces to a card without service on a closed network, or to a
customer line without service (counted for the line as a whole, signalling only): datagrams of
at most 8 KiB, 4 ways a card, 512 bytes a second with a burst of 16 KiB for all of them together, and 2 hours a way
unless introduced again (a way also ends after 2 minutes without a datagram). What goes beyond is metered like other
traffic.

## Phones, web apps and notices

| Key | Default | Unit | Scope | When reached |
|---|---|---|---|---|
| `web.appsEnabled` | `true` | | server | no installs |
| `web.maxAppsPerPhone` | 16 | apps | phone | "remove an app first" |
| `web.maxNoticesPerPhone` | 32 | notices | phone | oldest read go; unread stay and new ones wait at the site |
| `web.maxNoticesPerWorld` | 8192 | notices | world | same |
| `web.noticePollSeconds` | 600 | s | phone | fallback check |
| `web.phoneFetchesPerTick` | 4 | fetches | server | the rest wait their turn |
| `web.homepage`, `web.searchEngine` | empty | host names | server | suggestions only; nothing is applied until a player accepts |
| `web.listRegisteredSites` | `false` | | server | `true` lists registered sites on the phone's start page |

Fixed: 64 entries in a phone page list, 96 Ki characters of page text on a phone screen, 16 dismissed suggestions;
8 notices waiting per app and phone; manifest 2 KiB, icon 16x16 and 512 bytes; one app per host; a chime at
most once a minute per app. A phone with no apps costs nothing. Phones: 2000 per world, at most 4 running per
player; see [KNOWN_LIMITATIONS](KNOWN_LIMITATIONS.md) for the per-phone lists.

A site keeps its own notices (`trunkline.notify`): 128 subscribers, 8 personal notices waiting for each (200 in
all), 20 broadcasts (8 KiB), 48 KiB of state, a notice lives 24 h by default and 7 days at most, 10 sends a minute
per subscriber and 3 broadcasts an hour. At capacity expired notices go first, then `limit`; an unexpired personal
notice is never dropped silently.

## Fax and printing

| Key | Default | Unit | Scope | When reached |
|---|---|---|---|---|
| `fax.sendPerMinute` | 6 | faxes | number | `rate_limited` |
| `fax.arrivalsPerSecondWorld` | 4 | faxes stored | world | sender gets `busy` |
| `fax.bookTextKiB` | 256 | KiB of text | fax book | `full` |
| `fax.worldTextKiB` | 8192 | KiB of text | world | `full` |
| `fax.maxBooks` | 1024 | books | world | `full` |

Fixed: 8 computers per machine may be given rights; a fax book keeps 20 sent entries, 64 program references, 32
contacts and 32 blocked numbers. When a computer may receive, only a fax which it has acknowledged (and which was
printed, unless automatic printing is off) makes room for a newer one; otherwise the sender gets `full`. A broken fax machine
keeps its stored faxes and gets them back when its item is placed again ([DEVICES](DEVICES.md)).

Print server<!-- extras --> (`printd`, or your own with `printing.server`)<!-- /extras -->: 16 pages and 4 copies a job, 32 unfinished jobs
and 256 KiB of spool, 4 per address or account, 16 KiB of text a job, 200 receipts (64 KiB).

## Lockers

Fixed: a locker has 6 slots of 9 stacks (5 wrong codes a minute lock its keypad for 60 s).

## Devices which keep their state

A broken device which was set up waits in `data/trunkline/devices.dat` until its item is placed again. At a limit the
oldest cleared record without things in it goes; if none may, a player cannot break another such device, and one
destroyed by anything else falls as a plain item, with a line in the log. A cleared record whose days are over is
dropped when the server starts or an operator uses `/trunkline devices`. See
[Moving and resetting devices](DEVICES.md).

| Key | Default | Unit | Per | At the limit |
|---|---|---|---|---|
| `devices.keepClearedDays` | 14 | days | record cleared by another than its owner | erased |
| `devices.maxParked` | 4096 | devices | world | see above |
| `devices.maxParkedPerOwner` | 256 | devices | owner | see above |

## Programs on computers

These are limits of the Lua libraries on one computer <!-- extras -->(`biz.*`, `hostd`, `maild` and the like are the example
programs of `examples/`)<!-- /extras -->. They have no key: a program may set lower ones where the library says so.

| Library | Limit | At the limit |
|---|---|---|
| `trunkline.events` | 512 records or 96 KiB (1 KiB each, custom 4.5 KiB), 16 subscribers, 64 status keys | oldest dropped, subscriber told `gap`; needs 32 KiB free disk (`limit`) |
| `trunkline.ops` | 200 unfinished, 50 for review, 1000 finished ids for 7 days | new ones refused (`limit`) |
| `biz.pay` | 500 orders, 5 unpaid per buyer, 200 unpaid in all, link 1 h (30 days at most) | finished ones dropped, else refused |<!-- extras-only -->
| bank journal, after folding (`biz.ledger`) | 31 days, 500 daily records, 1000 item kinds of what names received and paid | older ones count as held before, which refuses rather than gives |<!-- extras-only -->
| `biz.billing` | 500 invoices, 200 mandates a seller, 500 charges | finished older than 30 days dropped, else refused |<!-- extras-only -->
| event delivery | 16 events per subscriber at a time, retried after 5 s up to 1 h | subscriber paused after 7 days of failures |
| records waiting under Review | 100 | `limit`; the record grants nothing and is listed later |
| `trunkline.access` | 500 grants | ended ones dropped, else `limit` |
| bank side (`biz.checkout`) | 200 mandates, 10 per payer, a period of 1 h to 366 days, 60 s between charges, 200 questions waiting 180 s | refused |<!-- extras-only -->
| call records (`pbxd`) | 64 running, 500 finished or 64 KiB | further calls connect unrecorded and are counted |<!-- extras-only -->
| `trunkline.content` | 64 KiB a file, 64 draft files, 256 KiB together, 5 releases, 16 grants, 8 waiting codes, 8 preview links | `quota` or `limit`; the live release is never removed |
| certificates | 32 for one server, 32 names signed for elsewhere | refused |
| hosting (`hostd`) | 20 customers, 24 KiB and 20 files each, 4 domains a customer (8 waiting 24 h), 31 domains served | refused |<!-- extras-only -->
| search (`searching.index`) | 40 sites, 30 pages each, 200 pages, 320,000 bytes | extra pages left out |<!-- extras-only -->
| mail (`maild`) | 128 KiB and 200 messages a mailbox, 48 queued (12 per account), 16 KiB of free disk kept | `storage_full`, sender tries later |<!-- extras-only -->
| app and web hosting | 500 members, 256 sessions per site | refused |

Limits of web pages are in [Making websites](WEB_DEVELOPMENT.md#limits), of members in [MEMBERS](MEMBERS.md).

## Storage and figures

Fixed: one background writer with one waiting write per file (a newer one replaces it); a changed file is written
within 100 ticks and retried 600 ticks after a failure; the disk reserve is read every 30 s; a journal is at most
8 MiB a file and 1 MiB an entry; 512 counters and 64 timed parts of 1200 samples; 1024 computers counted and 5
shown; provisioned computers and provisioned devices are capped like `limits.maxSavedInterfaces`.

## What a server keeps and writes

| Data | Written | Notes |
|---|---|---|
| network and racks | with the world save, off the server thread | `data/trunkline.dat` |
| phones | changed shards only, 64 files | `data/trunkline/phones/` |
| fax books | one file per changed book, before it is acknowledged | `data/trunkline/fax/` |
| web apps and notices | on change | `data/trunkline/webapps.dat` |
| SIMs | on change | `data/trunkline/sims.dat` |
| world profile | when an upgrade step is done | `data/trunkline/world.dat` |

Money, items and the like are on disk before they are acknowledged; other changes within 5 seconds or at the next
save. `/save-all flush` and stopping the server wait for everything.

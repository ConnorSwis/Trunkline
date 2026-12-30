# Configuration

The settings of `config/trunkline.json` can also be changed in the game, with the Config button in the mods list (on Fabric the list comes from Mod Menu).

## Server file: `config/trunkline.json`
Written with the defaults on first start. The file is read at each start of a world. Missing keys keep their
defaults. Unknown or unusable values are ignored with a log warning. A file that cannot be parsed is left
untouched and all defaults are used. The file has the objects `limits`, `racks`, `registry`, `web`, `storage`, `network`, `stats`, `fax`, `devices` and `tap`.
What happens when a limit is reached is in [LIMITS](LIMITS.md).

Times named `...Ticks` are in server ticks (20 per second). The older `limits` values must be at least 1.

### limits
| Key | Default | Meaning |
|---|---|---|
| `limits.copperRun` | `64` | Longest copper cable run, in blocks |
| `limits.fiberRun` | `1024` | Longest fibre run, in blocks |
| `limits.backboneEnabled` | `true` | Whether paired backbone terminals carry traffic |
| `limits.apRange` | `24` | Access point range, in blocks |
| `limits.towerRange` | `128` | Radio tower range without masts |
| `limits.mastRange` | `64` | Extra range per mast |
| `limits.maxMasts` | `16` | Masts counted above a tower |
| `limits.copperBytesPerTick` | `32768` | Copper port bandwidth |
| `limits.fiberBytesPerTick` | `262144` | Fibre port bandwidth |
| `limits.radioBytesPerTick` | `16384` | Wireless bandwidth |
| `limits.portBurstBytes` | `65536` | Burst a port may send at once |
| `limits.portQueuePackets` | `128` | Packets queued on a port |
| `limits.hopsPerTick` | `4000` | Packet hops processed per tick, whole server |
| `limits.maxInFlight` | `16384` | Packets in the network at once |
| `limits.maxInFlightPerHost` | `1024` | Packets in flight from one computer |
| `limits.ttl` | `32` | Default hop limit |
| `limits.hostPacketsPerTick` | `40` | Sustained send rate of one computer |
| `limits.hostPacketBurst` | `80` | Send burst of one computer |
| `limits.broadcastPerSecond` | `5` | Sustained broadcast rate of one computer |
| `limits.broadcastBurst` | `20` | Broadcast burst |
| `limits.icmpErrorsPerTick` | `64` | Error replies generated per tick |
| `limits.maxDatagram` | `8192` | Largest datagram payload, bytes |
| `limits.maxSockets` | `64` | Sockets per computer |
| `limits.maxSecurePerHost` | `64` | Secure (https) connections per computer |
| `limits.maxSecure` | `1024` | Secure connections in the world |
| `limits.secureHandshakeTicks` | `200` | Time a secure connection has to shake hands |
| `limits.datagramQueue` | `64` | Datagrams waiting on one socket |
| `limits.datagramQueueBytes` | `131072` | Bytes waiting on one socket |
| `limits.defaultBacklog` | `32` | Listen backlog when none is given |
| `limits.maxBacklog` | `64` | Largest listen backlog |
| `limits.mss` | `4096` | Stream segment size |
| `limits.window` | `32768` | Stream receive window |
| `limits.rtoTicks` | `20` | First retransmission timeout |
| `limits.rtoMinTicks` | `10` | Smallest retransmission timeout |
| `limits.rtoMaxTicks` | `160` | Largest retransmission timeout |
| `limits.retries` | `6` | Retransmissions on an open stream |
| `limits.synRetries` | `3` | Retransmissions while connecting |
| `limits.connectTimeoutTicks` | `200` | Connect timeout |
| `limits.keepaliveTicks` | `1200` | Silence before a stream is probed |
| `limits.lingerTicks` | `600` | Longest wait for a closing stream |
| `limits.timeWaitTicks` | `200` | Time a finished stream is remembered |
| `limits.pingTimeoutTicks` | `100` | Ping timeout |
| `limits.traceTimeoutTicks` | `40` | Traceroute timeout per hop |
| `limits.maxProbes` | `16` | Pings and traces in progress per computer |
| `limits.maxHostRoutes` | `16` | Static routes per computer |
| `limits.maxInterfaces` | `8` | Network interfaces per computer |
| `limits.dhcpLeaseTicks` | `72000` | DHCP lease length |
| `limits.dhcpOfferTicks` | `200` | How long a DHCP offer is held |
| `limits.maxLeases` | `240` | Leases per router port |
| `limits.maxPasswordAttemptsPerMinute` | `5` | Device unlock attempts |
| `limits.maxKeyAttemptsPerMinute` | `5` | Wrong wireless key attempts |
| `limits.settingsBurst` | `256` | Changes of interface settings (configure, join, leave) a computer may make at once |
| `limits.settingsRefillTicks` | `10` | Ticks until it may make one more |
| `limits.netMillisPerTick` | `4` | Milliseconds a tick the network may spend delivering; the rest waits |
| `limits.topologyDebounceTicks` | `4` | Cable additions wait this many quiet ticks |
| `limits.topologyMaxDelayTicks` | `20` | And at most this many |
| `limits.maxSavedInterfaces` | `4096` | Saved settings of wireless devices and unused provisions |
| `limits.sharedCapacity` | `true` | Cables, radios, backbones and routers have a capacity which competing transfers share |
| `limits.radioSharedBytes` | `32768` | Bytes a second one access point or tower shares among its clients |
| `limits.backboneSharedBytes` | `65536` | Bytes a second in each direction of a backbone pair |
| `limits.backboneFastBytes` | `262144` | The same for a pair upgraded to enterprise |
| `limits.backboneExtraUs` | `130000` | Extra microseconds each way over a backbone while capacity is shared |
| `limits.callBytes` | `4096` | Bytes a second a connected call takes in each direction |

Cable and router capacity follows the hardware tier: copper 16 or 64 KiB/s, fibre and router forwarding 64
(basic) to 4096 KiB/s (carrier).

### racks
A server rack keeps the chunks around it (radius 1) running with nobody online. Nothing else loads chunks.

| Key | Default | Meaning |
|---|---|---|
| `racks.enabled` | `true` | Whether racks load chunks at all |
| `racks.maxPerPlayer` | `2` | Active racks per owner; `-1` unlimited. Ownerless racks do not count |
| `racks.maxGlobal` | `16` | Active racks on the server; `-1` unlimited |
| `racks.maxInterfaces` | `8` | Network interfaces connected to computers in one rack chunk while no player is near; with a player near there is no limit, as without a rack |
| `racks.offlineExpiryHours` | `0` | Stop a rack after its owner has been away this long; `0` never |
| `racks.dimensions` | `[]` | Dimension ids where racks work; empty means all |

### registry
| Key | Default | Meaning |
|---|---|---|
| `registry.tlds` | `["craft","net","mc"]` | Shipped top-level domains |
| `registry.allowNewTlds` | `false` | Whether players may register new top-level domains |
| `registry.quotaPerOwner` | `8` | Domains per owner key; `-1` unlimited, `0` none |
| `registry.quotaPerComputer` | `16` | Domains registered from one computer; `-1` unlimited |
| `registry.quotaPerPlayer` | `32` | Domains registered by one player's computers; `-1` unlimited |
| `registry.leaseDays` | `90` | Days of running-server time before a domain expires; `0` never |
| `registry.maxDomains` | `4096` | Domains in the whole world |
| `registry.delegatesMax` | `4` | Helpers one domain may delegate to |
| `registry.creditItem` | `"minecraft:diamond"` | Item a player uses on a registry node for one address credit (32 addresses for a provider); empty for none |

An expired name stops resolving. Its owner can still renew it for 7 more days, then it is free. The
owner's computer renews automatically, at boot and while `service` runs, when less than a third of the
lease is left.

### web
| Key | Default | Meaning |
|---|---|---|
| `web.searchEngine` | `""` | Search engine suggested to phones, such as `find.craft`; empty for none. Each player accepts or dismisses it. See [SHARING](SHARING.md) |
| `web.homepage` | `""` | Homepage suggested to phones; empty for none |
| `web.listRegisteredSites` | `false` | List registered sites on the phone's start page |
| `web.appsEnabled` | `true` | Whether phones may install web apps |
| `web.maxAppsPerPhone` | `16` | Apps on one phone |
| `web.maxNoticesPerPhone` | `32` | Notices kept on one phone |
| `web.maxNoticesPerWorld` | `8192` | Notices kept for all phones |
| `web.noticePollSeconds` | `600` | How often a phone asks when nothing woke it |
| `web.phoneFetchesPerTick` | `4` | Fetches phones may start in one tick, together |

### storage
| Key | Default | Meaning |
|---|---|---|
| `storage.reserveMB` | `256` | Free disk below which new data is refused; `0` off. Read every 30 seconds |
| `storage.asyncSaves` | `true` | Write large saves off the server thread |

### network
| Key | Default | Meaning |
|---|---|---|
| `network.backbone` | `"limited"` | `limited` (only between dimensions, with a budget) or `off` |
| `network.crossBytesPerTick` | `16384` | Limited backbone: one owner, one pair of dimensions |
| `network.crossWorldBytesPerTick` | `65536` | Limited backbone: the whole world |
| `network.transitMax` | `32` | Transit agreements a router sells, and accepts |
| `network.leasesPerBase` | `16` | Carriers one mast may serve |
| `network.statsSubjects` | `512` | Links with rolling statistics |
| `network.simsMax` | `2000` | SIMs in the world |

### stats
| Key | Default | Meaning |
|---|---|---|
| `stats.enabled` | `true` | Time measurements for `/trunkline stats` |

### fax
| Key | Default | Meaning |
|---|---|---|
| `fax.sendPerMinute` | `6` | Faxes one number sends in a minute; one address is accepted no more than this |
| `fax.arrivalsPerSecondWorld` | `4` | Faxes stored per second, whole world |
| `fax.bookTextKiB` | `256` | Text one fax book may hold |
| `fax.worldTextKiB` | `8192` | Text all fax books may hold |
| `fax.maxBooks` | `1024` | Fax books in the world |

### devices
| Key | Default | Meaning |
|---|---|---|
| `devices.keepClearedDays` | `14` | Days a device cleared by somebody else than its owner is kept for an operator |
| `devices.maxParked` | `4096` | Broken devices kept in the world. When full, a configured device cannot be broken. `0` keeps none: devices break, lose their settings and drop what they hold |
| `devices.maxParkedPerOwner` | `256` | Broken devices kept for one owner; full and `0` behave as above, for that owner |

### tap
| Key | Default | Meaning |
|---|---|---|
| `tap.enabled` | `true` | Cable taps may copy packets; off, they say so and copy nothing |

The file also has `"version"`; leave it as it is.

## Server commands

The `/trunkline` commands are listed in [Administration](ADMIN.md#commands).

## On a computer

<!-- extras -->`maild`, `ircd`, `pbxd`, `printd`, `hostd`, `membersd` and `desk` are examples in the project's `examples/` folder,
not part of the jar; their settings below apply once you install them. <!-- /extras -->`webd`, `dnsd`, `certd` and `eventd` are in
the jar.
- The setting `trunkline.registry` (`set trunkline.registry <address>`) selects a different root registry
  for the registry client and `dnsd`. Default: `10.255.0.53`.
- Daemons read `/etc/<name>.cfg` (a `textutils` table) and keep data in `/srv/<name>/`: `webd`, `dnsd`<!-- extras -->,
  `ircd`, `maild`, `pbxd`<!-- /extras -->. Run `<name> --help` for usage.
- `webd` keys: `port`, `sites`, `default`, `log`, `rate`, `maxClients`, `maxBody`
  (see [WEB_DEVELOPMENT.md](WEB_DEVELOPMENT.md)).
<!-- extras -->
- `maild` keys and defaults: `port` 25, `domains`, `aliases`, `data` `/srv/maild`, `log`, `quota` 131072
  bytes per mailbox, `maxMessages` 200, `submitLimit` 30 per `submitWindow` 600 s, `deliverLimit` 60 per
  minute, `queueLimit` 48, `queuePerAccount` 12, `retry` {60, 300, 900, 3600} s, `expire` 86400 s,
  `timeout` 10 s, `iterations` 10000.
- `pbxd` keys for numbers and calls: `ringSeconds` 20, `expires` 120, and
  `signup = { enabled = false, first = 1000, last = 1999, perAddress = 2 }` (change it with `pbxd signup ...`;
  `pbxd init` asks).
<!-- /extras -->

- `service enable <name>` keeps a daemon running and restarts it after a reboot.
<!-- extras -->
- `printd` is set up with its own commands (`printd --help`); `maild` also takes `reserve` (16384);
  `webd` sites may name a `content` folder; `/etc/trunkline.cfg` may hold `autoRenew`.
<!-- /extras -->
<!-- no-extras -->
- `webd` sites may name a `content` folder; `/etc/trunkline.cfg` may hold `autoRenew`.
<!-- /no-extras -->

## On the screens (saved with the world)
| Setting | Where | Limit |
|---|---|---|
| Router, port and device names | Router screen | 32 characters; 128 device names per router |
| Reserved addresses | Router > Devices | 64 per router, inside one of its ranges |
| Blocked devices | Router > Devices; access point or tower > Devices | 64 each |
| Phone carrier (domain or address) | Access point > Network; tower > Channel | one |

Cellphone settings (ringtone, silent mode, wallpaper) belong to the phone. The answer and decline keys (Y and U)
are changed under Controls > Trunkline on each client. Cellphones have no `config/trunkline.json` settings.

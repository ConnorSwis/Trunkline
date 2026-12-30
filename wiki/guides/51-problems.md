---
title: Fixing problems
purpose: Find where something stops.
keywords: broken, error, not working, diagnose, lights, red, blue, analyzer, help, reset, lost
group: Help
---

Each device has a light: blue means it still needs setting up, red means a fault, amber is traffic. Right-click a blue or red one and its top line says what to do, often with a **Fix** button.

![Devices showing the status light colours](scene:status-lights)

Then work outward from the computer which fails:

1. `ip`. No address means the interface is not against the computer, the cable does not reach a router, or approval is waiting.
2. `ping` the `gw` address it shows.
3. `nslookup acme.craft`. No answer means the [[registry_node]] is not cabled in or the name has no record.
4. `diagnose acme.craft 443` tries each step to a site and stops at the first `FAIL` with a hint.

A [[network_analyzer]] used on a device draws the same path and marks the broken step.

![The analyzer Path page with one step broken](screen:analyzer-path)

| Error | Meaning |
|---|---|
| `link_down` | no connection: check placement, cable kind and run length |
| `no_address` | no router answered |
| `not_approved` | press **Approve** on the router or switch, **Access** page |
| `no_route` | a cut cable, or two providers where only one has switched trust on |
| `host_down` | that computer is off or its chunk is unloaded: [[server_rack]] |
| `refused` | nothing listens there: `service status`, `service logs <name>` |
| `timeout` | silence: often a missing port forward |
| `firewall` | a rule or a block |
| `restricted` | your [provider](guide:providers) has not given you service |
| `untrusted` | the certificate: `cert status` |
| `carrier_denied` | this tower takes only certain companies' SIM cards |

The usual surprises:

- A site works at home and not for anyone else. A `192.168.` address is private: [open a port](guide:networks#letting-somebody-in).
- `http.get` cannot find your site. That is CC: Tweaked's way to the real internet; use `require("trunkline.http")`.
<!-- extras -->
- "No such program" for `pbxd` and other servers. They are [examples](guide:examples) you fetch first.
<!-- /extras -->
- Downloads crawl. A basic router on copper does 16 KiB a second: put a [[router_upgrade_advanced]] in it.

If a set-up device burns or vanishes, an operator can list kept devices with `/trunkline devices list` and recreate one with `/trunkline devices give <id>`.

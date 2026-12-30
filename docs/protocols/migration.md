# Moving an older provider

Older versions had a telephone exchange (`pbxd`) in the mod and an internet provider example built on the router.
Updating deletes nothing on any disk.

## What stays where

| On the disk | What it was | Now |
|---|---|---|
| /etc/pbxd.cfg, /srv/pbxd | numbers, accounts, groups, sign-ups, waiting texts, call records, hook.lua | read unchanged by examples/exchange |
| /etc/isp.cfg, /srv/isp (orders, offers, customers) | the old ISP example | untouched; import the accounts and offers (below) |
| /srv/members, /etc/membersd.cfg | domain accounts and numbers | membersd still ships and still works |
| /etc/service.cfg | start lines | a `pbxd` line shows state `moved` and is not restarted |

Back up the world and these folders before updating. The new isp.lua reads /etc/isp.cfg in its own format: move the
old file aside (for example to /etc/isp.old) before copying the new one.

## Exchange

Copy examples/exchange to /pkg/exchange, then `service enable pbxd /pkg/exchange/pbxd.lua`. Numbers, accounts and
passwords carry over as they are. Desk section: copy desk/exchange.lua to /etc/desk/.

## Internet provider

`/pkg/provider/isp.lua import <file>` reads a table:

    { accounts = {
        { name = "ada",   password = "made-up-one", balance = 10, plan = "home" },
        { name = "brook", password = "made-up-two", balance = 0 },
      } }

| Field | Type |
|---|---|
| name | 1..32 of `[A-Za-z0-9_-]` |
| password, or salt + verifier + iterations | text, or the hex values of `auth.register` |
| balance | integer credit, default 0 |
| plan | a plan name from isp.cfg, optional |

Plans go into isp.cfg: old `rate` (bytes/s) becomes downRate and upRate, `allowance` becomes `bytes`, `minutes` becomes
`seconds` = minutes * 60, `price` stays. Old customers were kept by device; each signs in once from their line, which
links the account to it. Do not credit money twice: note what an open old order still owed and add it with
`isp.lua credit`. Sales stop between removing the old program and starting the new one; installed service goes on.

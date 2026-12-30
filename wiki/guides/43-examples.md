<!-- extras -->
---
title: The example programs
purpose: Install any ready-made program with one command and get it started.
keywords: examples, pastebin, install, download, mail, chat, shop, bank, provider, exchange, hosting, members, template
group: Programs
---

The mod gives you the network and its tools. These programs show what you can build with them. They are not part of the
mod, so read them and change them.

![A computer with a network interface and a cable](scene:interface-beside-computer)

## Install

1. On a computer type `pastebin run 9J8g5YaS` for the list. It uses CC: Tweaked's http access, on by default.
2. Add the names you want: `pastebin run 9J8g5YaS mail members`. What an example needs comes with it. Nothing is
   started; the program says what to type next.

Run it again to update. A file you edited is kept unless you answer otherwise, and `/srv` and `/etc` (your data and
settings) are never touched. Back those up, with `/.trunkline` for domain keys, to a floppy with `cp`. Without
pastebin, copy the folder from `examples/` in the project to the computer yourself.

Programs go to `/pkg/<name>`, website templates to `/pkg/templates/<name>` (make a site with `site new <name>`), and
`locker` and `snippets` to `/locker` and `/snippets`. Each folder's `README.md` has the details.

## What each does

Start the ones below after `domain register` and, for web pages, [https](guide:https). Keep them running with
`service enable <name> <path>`.

- **mail**: mail at your domain. `/pkg/mail/maild.lua init acme.craft`, `maild.lua adduser alex@acme.craft`, point the
  domain at the server (`domain set acme.craft @ A <address>` and `@ MX 10 @`), then read with
  `/pkg/mail/mailbox.lua alex@acme.craft`.
- **chat**: rooms. Server: `/pkg/chat/ircd.lua init irc.acme.craft`, and add an `A` record for `irc`. Client:
  `/pkg/chat/irc.lua irc.acme.craft alex`, then `/join #town`.
- **print**: share printers ([devices](guide:devices)).
- **members**: one account for your domain's sites, mail, chat, print and phones.
  `/pkg/members/membersd.lua init acme.craft`, then `add sam`. It refuses to add its pages to a site made with
  `site new`, which has its own sign-in, so give it a site of its own. Members sign in over https only.
  After `mail login`, `membersd.lua secondstep mail` adds a code after the password on its sign-in page.
- **hosting**: rent `name.host.craft` web space to players. `/pkg/hosting/hostd.lua init`, then
  `service enable hostd /pkg/hosting/hostd.lua`. It is its own web server, so no `webd` on that computer. Customers
  sign up at `https://www.host.craft`. Needs members.
- **desk**: `/pkg/desk/desk.lua` shows what your computers run, on screen and on web pages.
- **exchange**: a phone company ([how to run one](guide:phone-company)).
- **provider**: an internet provider with plans ([providers](guide:providers)).
- **netadmin**: `/pkg/netadmin/netadmin.lua` shows interfaces, routes, a router and services.
- **search**: a search engine. `/pkg/search/searchd.lua init`, then `add acme.craft` for each site.
- **business**: a bank, shop, plan seller, arcade and pawn shop. Start with `/pkg/business/bank/bank.lua`, which asks
  its questions; needs members and desk ([payments](guide:money)).
- **locker**: a website for your own [[pickup_locker]]. Put the locker's address and key in `/srv/sites/locker/config`,
  then `site use /locker` and `site owner <you>`.
- **blog**, **business-site**, **club**, **forum**, **status**: website templates. **store** and **payment** sell
  through the bank.
- **dialler**, **messages**: phone apps for calls and texts.
- **snippets**: short programs, one library each.
<!-- /extras -->

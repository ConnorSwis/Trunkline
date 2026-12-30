---
title: Https and certificates
purpose: Your site opens with a padlock, stays that way, and visitors can see who runs it.
keywords: https, padlock, certificate, cert, secure, renew, warning, authority, certd, trust, business name
group: Websites
---

## What the padlock proves

Plain `http` can be read or changed by anyone tapping the cable. `https` encrypts the page (TLS 1.3) and proves that
the server belongs to **the owner of the name you typed**. It does not say who that owner is or whether they are
honest: `acme-shop.craft` can get a perfectly good padlock. Cable taps still see which addresses talk, and
[server operators](guide:security) can read everything.

No company signs certificates here. The registry already knows each owner's public key, so the owner signs their own:

```
registry gives the visitor
  the owner's public key
domain key signs
  the certificate
visitor <== encrypted ==> server
```

`cert` makes a new key for the web server and a certificate saying that key speaks for your name. The domain key can
stay at home; a stolen certificate runs out within 30 days. The browser fetches the owner's key from the registry,
checks that the certificate is signed with it, names this host and is in date, then makes the server prove it holds the
matching key. There is no "continue anyway".

## Set it up

You need a [domain](guide:domains) pointing at the web server, and `webd` serving a site ([websites](guide:websites)).

1. On the computer which holds the domain key, stop `webd` and type `cert acme.craft`. It prints
   `Padlock ready: acme.craft` and `30 days left.` For `www` make a second one with `cert www.acme.craft`, or use
   `cert *.acme.craft`, which covers any one label.
2. In `/etc/webd.cfg`, list the site under its name with `secure = true`. `redirect = true` also sends `http`
   visitors to `https`.

   ```
   { sites = { ["acme.craft"] = { root = "/www", secure = true, redirect = true } },
     default = { root = "/www" } }
   ```
3. Start `webd`. It must print `https: acme.craft`.
4. From another computer open `browser https://acme.craft`, or type the address into **Web** on a phone. A padlock
   shows beside it. `diagnose https://acme.craft` checks each step.

![The browser showing a secure page with the padlock in the address bar](screen:browser-https)

Behind a home router, also forward port 443 to the server; `netsetup` offers to.

**A server without the domain key** needs the certificate carried to it. On the owner's computer run `cert acme.craft`
and `cert copy acme.craft disk`, then on the server `cert add disk/acme.craft.cert`, again before the 30 days end. If
your site is on <!-- extras -->somebody's [hosting](guide:examples)<!-- /extras --><!-- no-extras -->another player's computer<!-- /no-extras -->, run `cert sign acme.craft <host>` on your computer instead and
it is renewed from there.

## Renewal

The 30 days are real days, unlike a domain's lease. With 10 left, `webd` or `service` on the computer with the domain
key makes a new certificate, so `service enable webd` is all you need. A server which was off for a month has lost its
certificate: run `cert acme.craft` again.

## What goes wrong

| You see | Fix |
|---|---|
| **Not safe: stopped** (phone: couldn't verify the address) | Wrong or missing certificate, or the name has a new owner: `cert acme.craft` where the key is, restart `webd`. |
| **Certificate expired** | The same, then keep `webd` or `service` running. |
| **No secure connection** or **Connection refused** | Port 443 is not https: set `secure = true` and start `webd`. |
| `No certificate for acme.craft` | Do step 1 on this computer, or `cert add`. |
| `no key for acme.craft here` | Run `cert` on the computer which registered the name. |
| `a secure connection needs a host name` | Use the name, not the number. |

Your own programs get the same protection with `secure.connect` and `secure.wrapServer` from
[`trunkline.secure`](doc:LUA_API.md).

## Authorities: a business name beside the padlock

An authority is a player who checks who is behind a site and vouches for them. Nothing trusts one until a visitor
chooses to, so it is worth as much as that player's care.

To run one, use a computer of its own (it is its own web server, so no `webd`): `certd init ca.craft`, then
`service enable certd`.

1. The shop, whose site already has https, runs `cert request ca.craft Acme Goods` on the computer with its domain
   key. This publishes a one-time `TXT` record to prove it controls the name. With its own `dnsd` it is told which
   record to add.
2. The authority runs `certd list`, **checks that they really are Acme Goods**, then `certd approve <id>` (or
   `refuse`).
3. The shop runs `cert status` to collect the endorsement; its web server now shows it. A separate web server needs
   the file `/.trunkline/endorsements/acme.craft` copied to it.
4. A visitor opens the padlock page (`p` in the browser, a tap on a phone) and chooses **Trust ca.craft**. The address
   line now reads **Acme Goods (acme.craft)**.

An endorsement lasts 90 days, and stops if the domain changes owner. `certd revoke <id>` withdraws it within 10
minutes. The authority computer must be reachable for names to show, and whoever controls it can vouch for anyone, so
keep it locked away. A visitor removes an authority with `[x]` on the padlock page.

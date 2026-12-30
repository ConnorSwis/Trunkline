# Padlocks, certificates and authorities

## In short
- A **padlock** means: this page really comes from the owner of the name in the address bar, and nobody on the
  way can read or change it.
- It does **not** mean the owner is honest, or is who the page says.
- A **business name** beside the padlock means: an authority you chose to trust says who that owner is.

Nothing here protects real secrets: server operators can read everything, and nothing here is real money.

## Getting a padlock for your site
1. Register the name with `netsetup`, then run `webd init`, `cert yourname.craft`, set `secure = true` in
   `/etc/webd.cfg` and `service enable webd`.
2. Open `https://yourname.craft` in the browser.

By hand: `cert yourname.craft`, then `secure = true` for the site in `/etc/webd.cfg`
(see [WEB_DEVELOPMENT.md](WEB_DEVELOPMENT.md)).

## How it works
Registering a name makes a pair of keys. The private half stays on your computer (`/.trunkline/keys`); the public
half is kept by the registry. This is the **domain key**, and holding it is what owning a name means.

`cert` makes a second pair for the web server, the **site key**, and a **certificate**: a note which says "the
site key with this fingerprint speaks for acme.craft until this date", signed with the domain key.

When the browser opens `https://acme.craft` it:

1. asks the registry for the public domain key (the registry has an address nobody can impersonate),
2. asks the server for its certificate and checks that this key signed it, for this name, and that it is in date,
3. makes the server prove it holds the matching site key, and agrees on fresh keys to encrypt with (TLS 1.3).

If any step fails the page is not opened. There is no "continue anyway": every name here has a key in the
registry, so there is never a good reason to.

Why two pairs of keys? The domain key can stay at home. The web server only needs the certificate and site key,
which run out after 30 days at most, so a stolen copy does not last. Where the domain key is on the same
computer, `service` renews the certificate by itself.

## Codes sent to an address or number
A site or program may send you a code and ask you to type it ([`verify`](LUA_API.md#verify)). That shows it that you
can read your mail or texts at that moment, and nothing about who you are. Type a code only into the thing you are
using right now, and never read one out to anybody: whoever has it can pass as you there. A code never approves a
payment; a payment is confirmed on your own phone, on a sheet which shows the amount.

## When the padlock fails
`diagnose https://acme.craft` says which step failed.

| You see | It usually means | The owner should |
|---|---|---|
| Not safe: stopped | Someone else's certificate, or the name changed hands | run `cert <name>` where the domain key is |
| Padlock ran out | Nobody renewed it | run `cert <name>`, or keep `service` running |
| No secure connection | Port 443 is not really https | set `secure = true` and restart `webd` |
| Connection refused | No https there | the same |

## Authorities: who is behind the name
Anyone can register `bank-of-alex.craft` and give it a perfectly good padlock. To learn who someone is you need
somebody who checked. That somebody is an **authority**, and any player can be one.

The authority signs an **endorsement**: "I, ca.craft, say acme.craft belongs to Acme Goods", valid for 90 days.
The site shows it to visitors. It is tied to the domain's owner key, so it stops working if the name is
transferred.

**You decide whom to believe.** No authority is trusted at first. Open a site, press `p` (or click the padlock) to
see who vouches for it, and choose "Trust ca.craft". From then on the address bar shows
`Acme Goods (acme.craft)`: always the name together with the domain. Remove an authority on the same page. Every
computer and phone has its own list.

### Getting vouched for
On the computer which holds your domain key, with your site already secure:

```
cert request ca.craft Acme Goods
cert status
```

`cert request` proves you control the name by publishing a one-time value in its DNS records (a TXT record). Then
the authority's operator has to say yes; `cert status` fetches the endorsement once they have, and your web
server starts showing it. If your records are on your own name server, `cert request` tells you which record to
add there. An endorsement lasts 90 days: ask again before it runs out. A separate web server needs the file
`/.trunkline/endorsements/<domain>` copied to it.

### Running an authority
```
certd init ca.craft
service enable certd
certd list
certd approve <id>
```

The TXT record only shows that the applicant controls the name. Whether "Acme Goods" is true is for **you** to
check, in whatever way you like: meet them, ask around, take a fee. People trust you as long as you are careful.

`certd revoke <id>` takes your word back; visitors notice within ten minutes. The authority computer must be
reachable for names to be shown at all. Keep it safe: whoever controls it can vouch for anyone to everybody who
trusts you. It runs its own web server, so do not run `webd` on it.

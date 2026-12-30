---
title: Phone apps
purpose: Turn your site into an app on a phone which can call, text, keep contacts and send notices.
keywords: app, install, manifest, permissions, notices, notifications, phone-list, section, contacts, texts, sim
group: Websites
---

An **app** is a website, installed. The phone keeps an icon for it, opens it without the address bar and, if the holder
allows, lets it use a few things on the phone. No program runs on the phone: the pages still come from your computer.

![A cellphone showing a farm's web page, with a padlock beside https://acme.craft](screen:phone-web-https)

## Make a site installable

The site needs [https](guide:https) and a **manifest**, a small file at `/.well-known/trunkline-app.json`:

| Field | Rule |
|---|---|
| `manifest` | the number `1` |
| `name` | 1 to 24 characters |
| `version` | at most 16 |
| `icon` | an `nfp` picture on the site, at most 16 by 16 and 512 bytes |
| `start` | the first page, `/` if absent |
| `permissions` | any of `"calls"`, `"texts"`, `"contacts"` |

`trunkline.notify` serves the manifest for you ([below](#notices)); a plain app is just the file.

## Install, update, remove

The holder opens the site in **Web**, taps the padlock and presses **Install this site as an app**, or follows a link
`<a href="trunkline:install">` on your page. The sheet shows the site name in large letters, what the app asks for and
a switch **Let it send you notices**, off to begin with.

A changed name or icon appears the next time the app is opened; a new permission is asked for first. Under **Apps** the
cog of an app switches each permission, mutes or removes it, and can make it **Open for calls** or **Open for texts**,
so the **Keypad** or **Texts** icon opens it. If the site's name gets a new owner, the app does nothing until it is
installed again. A phone holds 16 apps.

## Screens, lists and actions

The phone fills your own data into the page, so your server never sees it.

- `<section id="thread">` is a screen; the first is shown, and `<a href="#thread?peer=101">` opens another, filling
  `{peer}`. `{peer_name}` is that contact's name.
- `<phone-list of="...">` repeats its content for each row, 50 at most: `contacts` (`{name}` `{number}` `{note}`),
  `recents`, `threads`, `messages` with `peer="{peer}"` (`{text}` `{time}` `{direction}`), and `store` with `key` (values
  your app saved, 16 KiB). `{mark}` says a sender is unverified.
- Links and forms do things, each only when tapped: `tel:101`, `sms:101`, `trunkline:contact`, `trunkline:store`,
  `trunkline:delete`, `trunkline:block`, `trunkline:forward`, `trunkline:quiet`.

A page which puts `{name}` into an ordinary web link, or has an ordinary form on a screen with a `phone-list`, is
refused whole. Without a permission the list says so and an action opens the phone's own screen for the holder to
finish. An app cannot answer a call, use the microphone or pay. It may send 10 texts a minute, and only its start page
(64 KiB) opens without signal.

On ordinary pages a form may also ask for `<input type="location">`, `signal` or `item`. The holder presses a button
to share it, and it arrives as text such as `x,y,z,dimension`.

## An app which lists contacts

On the web server (with `acme.craft` pointing at it and `cert acme.craft` done), `/etc/webd.cfg`:

<!-- file: app /etc/webd.cfg -->
```
{
  sites = { ["acme.craft"] = { root = "/www", secure = true, redirect = true } },
  default = { root = "/www" },
}
```

`/www/icon.nfp`, one character a pixel (`e` red, `4` yellow, space empty):

<!-- file: app /www/icon.nfp -->
```
    eeee
   eeeeee
   e4444e
   e4444e
    eeee
   444444
  44444444
```

`/www/index.html`:

<!-- file: app /www/index.html -->
```
<title>Phone list</title>
<h1>Phone list</h1>
<phone-list of="contacts">
<p>{name} {number} <a href="tel:{number}">Call</a></p>
</phone-list>
<p><a href="trunkline:install">Install this app</a></p>
```

`/www/.well-known/trunkline-app.json` (`mkdir /www/.well-known` first):

<!-- file: app /www/.well-known/trunkline-app.json -->
```
{ "manifest": 1, "name": "Phone list", "version": "1", "icon": "/icon.nfp",
  "permissions": ["contacts", "calls"] }
```

1. `service enable webd`.
2. On the phone open **Web**, type `https://acme.craft`, press **Install this app**, then **Install**.
3. Open **Phone list** from the home screen, add a contact in **Settings > Contacts**, and reload. In **Web** the list
   stays empty; only the installed app is filled in.

<!-- extras -->
The examples `dialler` and `messages` are complete apps of this kind ([examples](guide:examples)).
<!-- /extras -->

## Notices

A notice is a short message your site sends to an installed app; tapping it opens one of the app's pages. The phone must
first be tied to an account on your site: a page shows a link with a code (good for 5 minutes) and the holder taps it
and presses **Allow**. This whole site, in an
otherwise empty `/www` with the `webd.cfg` above, sends a notice to everybody else when one person rings:

<!-- file: notices /www/app/_site.lua -->
```lua
local app = require("trunkline.app").new({ name = "bell", signup = true })
local notify = assert(require("trunkline.notify").new("/srv/sites/bell/notify", {
  host = "acme.craft", name = "Bell", version = "1",
}))

app:get("/", "user", function(c)
  c:page("Bell", c:messages(),
    c:button("/ring", "Ring everybody else"),
    '<p><a href="/phone">Notices on this phone</a></p>',
    '<p><a href="trunkline:install">Install this app</a></p>')
end)

app:get("/phone", "user", function(c)
  local code = assert(notify:code(c.user.uid))
  c:page("Notices", '<p><a href="trunkline:notify?code=' .. code .. '">Send me notices here</a></p>')
end)

app:post("/ring", "user", function(c)
  local told = {}
  for _, phone in ipairs(notify:subscribers()) do
    local who = phone.account
    if who and who ~= c.user.uid and not told[who] then
      told[who] = true
      notify:send(who, { title = "Ring", body = c.user.name .. " rang", path = "/" })
    end
  end
  c:flash("Sent.")
  c:redirect("/")
end)

local pages = app:handler()
return function(request, response)
  if notify:handle(request, response) then return end
  return pages(request, response)
end
```

`notify:handle` must see every request first, because it answers the manifest and the phone's calls. Passing
`permissions` to `notify.new` adds calls, texts or contacts. `notify:broadcast` reaches every subscriber, 3 times an
hour. A title is at most 40 characters and a body 120; 8 notices can wait for one phone, 10 a minute may be sent to
it, and a phone without signal gets them later.

## Confirming and SIM cards

A site can ask the holder to confirm an exact text before it does something: [payments and confirming](guide:money).

<!-- extras -->
A phone company can list up to 4 apps on a SIM card, offered when the card goes in, each installed only on a tap. On
the exchange computer, with a card in its drive, for an app at `pocket.craft`:

<!-- command: offer-sim -->
```
/pkg/exchange/sim.lua write 1005 --name Cora --wifi TownNet --password mobile123 --app pocket.craft
```
<!-- /extras -->
<!-- no-extras -->
A phone company can list up to 4 apps on a SIM card, offered when the card goes in, each installed only on a tap: add `apps = { "pocket.craft" }` to the card it [writes](guide:phone-company#sim-cards).
<!-- /no-extras -->


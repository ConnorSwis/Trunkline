# Making websites

## A page in one minute
On a computer on the network (beside a Network Interface; `ip` shows its address):

1. `site new blank` and press enter at the questions.
2. `webd`
3. On another computer, `browser <address of this one>`.

Change the page with `site edit index.lhtml`, save, and reload in the browser. That is all.

## Templates
`site new` offers:

| name | what you get |
|---|---|
| `blank` | one page and a layout |
| `home` | your own homepage |
| `form` | a contact form |
| `event` | a sign-up list |

More templates are in the project's `examples/` folder, not in the jar: `payment` (a page which takes a payment
through a bank; needs `examples/business`), `blog` (posts written by the owner),
`business-site` (pages and a box of messages), `store` (goods, stock and orders), `club` (visitors ask to join),
`forum` (topics and replies) and `status` (what is up or down). Copy one to `/pkg/templates/<name>`, then
`site new <name>`. Templates installed from a site are listed by `site new` too.

Then `site owner <name>` makes your own sign-in (at `/signin`), `site check` finds mistakes, and
`site publish` turns development mode off. `site use <folder>` changes which site you work on.

## The shared layout
The shipped sites and templates end with links to the related sites and, when signed in, the name. The links
are in `/etc/links.cfg` on the web server's computer:

    { { "Town", "https://town.craft/" }, { "Bank", "https://bank.craft/" }, { "Search", "http://find.town.craft/" } }

`trunkline.layout` has `top(title, site)`, `note(text, isError)`, `links(host, extra)` and
`bottom(host, extra, who)`. In a page: `<?raw require("trunkline.layout").bottom(request.host) ?>`.

## Development mode
It is on for a new site (`site dev`, `site dev off`). Changes are loaded at once, without restarting `webd`,
and **you** see errors with the file and line. You are this computer itself, or a browser which opened the
address with `?dev=<key>` once (`site dev` prints it). Everyone else sees a plain error page.

## Pages: `*.lhtml`
HTML with Lua which runs on the server when the page is asked for.

```html
<?lua layout("_layout.lhtml") ?>
<h2>Hello <?= query.name or "stranger" ?></h2>
<?lua for i = 1, 3 do ?><p>Line <?= i ?></p><?lua end ?>
```
| | |
|---|---|
| `<?lua code ?>` | runs the code |
| `<?= value ?>` | writes the value, always escaped |
| `<?raw html ?>` | writes it as it is: only for HTML you made yourself |
| `include("_part.lhtml", { x = 1 })` | puts another file of the site here |
| `layout("_layout.lhtml")` | wraps the page; the layout writes `<?raw content ?>` |

Pages see `request`, `response`, `query`, `form`, `require`, and `c` when an application rendered them.
`about.lhtml` answers `/about` and `/about.lhtml`; `index.lhtml` answers its folder. A file whose name starts
with `_` is only a part. Source is never sent to visitors. `*.html` and other files are sent as they are.

A visitor's input is only ever a value, never code. Your pages and applications run with everything the server
computer can do: only install code you trust, and never let uploads write into the site.

For something which moves, use forms, or `<meta http-equiv="refresh" content="30">` (5 seconds at least; it
stops when the page is not on screen or nobody is there). Nothing runs on the visitor's computer or phone.

## Applications: `app/_site.lua`
`trunkline.app` gives routes, sign-in and forms. Whatever it has no route for falls through to the files.

```lua
local app = require("trunkline.app").new({ name = "guestbook", signup = true })
local notes = app.db:table("notes", { max = 100 })
local form = { submit = "Sign", fields = { { name = "text", label = "Note", required = true, max = 200 } } }

app:get("/", function(c)
  local list, pages = c:paginate(notes:find(nil, { desc = true }), 5)
  c:render("_list.lhtml", { form = form, notes = list, pages = pages })
end)

app:post("/", "user", function(c)
  local values = c:check(form)
  if values then
    notes:insert({ by = c.user.name, text = values.text })
    c:flash("Thank you.")
  end
  c:redirect("/")
end)

return app:handler()
```
- `app:get(path, [role,] f)`, `app:post(...)`. `/post/:id` fills `c.params.id`. The role `"user"` means anybody
  signed in; `owner` may do everything. `app:setRole(name, role, on)`, `c:is(role)`, `c.user`.
- `c:render(page, values)`, `c:page(title, html...)`, `c:redirect(path)`, `c:notFound()`, `c:json(value)`.
- Forms: `c:check(spec)` gives the values or nil, `c:formHtml(spec)` draws it with errors. Every form which
  posts must carry `<?raw c:token() ?>` (`formHtml` does); without it the answer is 403.
- `c:flash(text)` shows a message on the next page (`<?raw c:messages() ?>`).
- `c:button(path, label, fields)` is a form which is just a button: token and hidden fields included, all escaped.
- `/signin`, `/signout` (post) and, with `signup`, `/join` are built in.

**Members of your domain** sign in with their one password (over https) when this computer keeps them, or after
`webd members join <domain> <code>`. A local account of the same name wins. `members = false` turns it off.
`signInWith = "members.acme.craft"` offers "Sign in with" another domain: your site needs https.

## Data: `trunkline.db`
```lua
local db = require("trunkline.db").open("/srv/myapp/db")
local cats = db:table("cats", { index = { "owner" }, max = 200 })
local id = cats:insert({ name = "Tom", owner = "ann" })
cats:update(id, { name = "Tim" })          -- db.NONE as a value removes a field
cats:find({ owner = "ann" }, { sort = "name", limit = 10 })
cats:get(id); cats:count(); cats:delete(id)
```
Each table is one file, replaced as a whole, so a crash leaves the old rows or the new. By default at most
500 rows, 128 KiB a table and 8 KiB a row. Failures return `nil, code, message`.

A site made with `site new` keeps its data in `/srv/sites/<name>/`, outside the folder which is served.

## Money and messages
- The mod takes no money. A site takes payments through a bank with the `biz.pay` module of `examples/business`:
  [PAYMENTS.md](PAYMENTS.md).
- `trunkline.hooks` tells your other computers that something happened. Make a key with
  `require("trunkline.hooks").key()`; on the sender `site hooks <url> <key>`; on the receiver
  `app:hook("/event", key, function(event) ... end)`, which also queues the computer event `trunkline_hook`
  (name, data, id). Events are signed, carry an id so they act once, and are retried while
  `webd` runs on the sender. `trunkline.events` is the fuller form ([Lua API](LUA_API.md#events-and-operations)).

## Settings: `/etc/webd.cfg`
`site new` writes it for you. The file holds only the table:
```
{
  port = 80,
  sites = { ["acme.craft"] = { root = "/www/acme", log = "/srv/webd/acme.log", errors = { [404] = "lost.html" },
    secure = true, redirect = true } },
  default = { root = "/www" },
  rate = { requests = 60, per = 10 },
  maxClients = 8,
  maxBody = 262144,
}
```
`rate = false` switches rate limiting off. Error pages: `<root>/errors/<status>.html`. `webd <dir>` serves
another directory, `webd -p 8080` another port, `service enable webd` keeps it running.

## Secure sites (https)
`netsetup` does not make certificates. To add one:

1. `cert acme.craft` on the computer which holds the domain key (`*.acme.craft` covers every name one level below).
2. Give the site `secure = true`, and `redirect = true` to send plain visitors to https.
3. Restart `webd`.

- A certificate lasts 30 days. `service` (and a running `webd`) renews it where the domain key is.
- The web server does not need the domain key: `cert copy acme.craft disk`, then `cert add disk/acme.craft.cert`.
- One server holds up to 32 certificates and picks by the name asked for; a certificate added later is used without
  a restart. A secure request for a name none covers gets 421.
- A secure default site needs `host = "acme.craft"` unless only one certificate is stored.
- Cookies set over https are never sent over http; a secure page loads no `http` pictures and sends no forms
  there.

What the padlock means: [TRUST.md](TRUST.md).

## Releases and access
Pages and pictures can be kept as **releases**, so that a change can be checked first and taken back. Run
`site content` once in the site's computer, then:

```
site push index.html       into the draft
site preview               a link which shows the draft once
site release "new menu"    make it live
site releases
site rollback 2            an older one is live again
```

To let somebody else edit, `site grant editor Ann` prints a code good for 10 minutes. Ann runs
`site join <host> <code>` on her computer and adds `--at <host>` to these commands. Roles: `viewer`, `editor`,
`publisher`, `owner`. `site grants` lists, `site revoke <id>` ends access, `site handoff <id>` makes another the
owner. Editing from elsewhere needs https. Content is pages and data only (`.html .txt .json .nfp .bimg`): code
(`app/`, `.lhtml`) stays on the computer. At most 64 files and 256 KiB, five releases.

## Apps and notices
A secure site can be installed on a cellphone and send notices; see [the Lua API](LUA_API.md#web-apps-and-notices).

## Phone apps: screens, lists and actions
An installed app is ordinary pages, without scripts. The manifest (`/.well-known/trunkline-app.json`) asks for what
it needs: `"permissions": ["calls", "texts", "contacts", "notices"]`. The holder sees the list, and can switch each
off at any time. Examples: `examples/dialler` and `examples/messages`.

- `<section id="thread">` is a screen. The first is shown; `<a href="#thread?peer=101">` opens another without
  asking the site. What the link carries is filled in as `{peer}`. What is outside every section is on all of them.
- `<phone-list of="contacts|recents|threads|messages|store">` repeats its content for each row, newest first
  (contacts by name), 50 at most. `messages` takes `peer="{peer}"`, `store` takes `key="name"`. `page="2"`, or a
  `page` argument of the screen, shows the next 50; `{next}` is the number of the page after this one.
- Names to fill in: contacts `{id} {name} {number} {note}`; recents `{id} {number} {name} {time}
  {direction} {mark}`; threads `{number} {name} {text} {time} {unread} {mark} {state}` (of a thread, "not sent" or nothing); messages `{id} {number} {name}
  {text} {time} {direction} {state} {mark}`; store `{id} {text} {key}`. `{mark}` is "(unverified)" for a sender
  who was not proven.
- Reading counts: when the person's screen draws `messages` of a `peer`, those texts are read, and drawing
  `recents` clears the missed-call badge. On a screen opened with `peer`, `{peer_name}` is the contact's name or the
  number; it needs `texts` or `calls`.
- Actions, as links (`href`) or forms (`action`), each on a tap: `tel:101`, `sms:101` (fields `to`, `body`),
  `trunkline:contact` (`id`, `name`, `number`, `note`), `trunkline:block` (`number`, `on=0` unblocks),
  `trunkline:forward` (`to`, `mode=always|fallback|off`), `trunkline:quiet` (`on=0|1`), `trunkline:store` (`key`,
  `value`, `add=1` keeps the others), `trunkline:delete` (one of `message`, `thread`, `recent`, `contact`, or
  `store=key` with `id`).

Rules: what the phone fills in never reaches your site. A placeholder in an `http(s)` address or form, or any form
which goes to the site from a screen with a `phone-list`, gets the whole page refused. Only installed secure sites
get anything filled in. Without the permission a list says so and an action opens the phone's own screen filled in.
An app may send 10 texts a minute, keeps 16 KiB, and its start page (64 KiB at most) opens without a signal.

## Lower down
An application file `app/hello.lua` answers `/hello` (and `/hello/bob` with `pathInfo` `/bob`) without the kit:

```lua
local http = require("trunkline.http")
return function(request, response)
  response:write("<h1>Hello ", http.escapeHtml(request.query.name or "stranger"), "</h1>")
end
```
- `request`: `method`, `path`, `pathInfo`, `queryString`, `query`, `form`, `cookies`, `headers` (lower case),
  `body`, `host`, `secure`, `remoteAddress`. `response`: `status`, `:write`, `:send`, `:setHeader`,
  `:setCookie`, `:redirect`. Returning `require("trunkline.http").PASS` leaves the request to the page file.
- Without development mode, applications are loaded when the server starts.
- `trunkline.web` has `users`, `sessions`, `validate`, `form` and `checkToken` for doing it all yourself.
- Your own server: `require("trunkline.http").server({ default = { root = "/www" }, port = 8080 }):run()`.

## Limits
The browser shows a small HTML subset: headings, paragraphs, lists, tables (as rows), `pre`, `hr`, `br`,
`center`, `font color`, background colour, links with anchors, `img` (nfp and bimg), and forms. Scripts and
style sheets are ignored. 256 KiB per page, 4000 lines, pictures up to 164x81 cells and 64 KiB.
A rendered page is at most 256 KiB, a template file 128 KiB. GET, HEAD and POST only; request body 256 KiB;
8 connections at once; 60 requests per 10 s per visitor. Sessions live in memory (30 minutes idle).

[Cellphones](CELLPHONE.md) show the same pages with tighter limits (64 KiB a page, 10 pages per 10 seconds),
so keep pages small: a screen is 26 characters wide.

Keys in the browser: `g` address, `tab` next link or field, `enter` follow or submit, `b` back, `f` forward,
`r` reload, `p` padlock page, `a` bookmark, `m` bookmarks, `h` history, `q` quit.

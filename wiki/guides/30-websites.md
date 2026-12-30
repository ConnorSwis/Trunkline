---
title: Websites
purpose: Put a site on a computer, give it pages, sign-in and stored data, and keep it running.
keywords: web, site, webd, browser, html, lhtml, app, forms, sign in, database, members, cookie
group: Websites
---

A website is a folder of files on a computer, and the program `webd` which hands them to whoever asks, on port 80 and,
with [https](guide:https), 443. Visitors use `browser` on a computer or **Web** on a phone. There are no scripts:
everything which happens on a site happens in Lua on your computer.

## Your first page

1. On a computer with a network connection ([first network](guide:first-network)) type `webd init`, which writes a
   sample site in `/www`, then `webd`. It prints `webd on 192.168.1.10:80` and keeps the screen.
2. On another computer type `browser 192.168.1.10` with that address. You see **It works**. In the browser `tab` moves
   between links and fields, `enter` follows, `b` goes back, `r` reloads and `q` quits.
3. Stop `webd` with Ctrl+T and type `service enable webd`, so that it runs in the background and after every restart.
4. A computer only runs while its chunk is loaded, so put a [[server_rack]] in the same chunk.

![A web server computer with a server rack beside it](scene:server-with-rack)

A name instead of the numbers: [domains](guide:domains).

## What is in the folder

| File | What happens |
|---|---|
| `index.html`, `index.lhtml` | answers the folder, `/` or `/shop/` |
| `*.lhtml` | HTML with Lua, run on the server; `about.lhtml` also answers `/about` |
| `app/*.lua` | your programs, never sent. `hello.lua` answers `/hello`; `_site.lua` gets whatever nothing else answers |
| names starting `_` | parts for `include` and `layout`, not pages |
| `errors/404.html` | your own error page |
| anything else | sent as it is, **`.lua` files outside `app/` too**, so no passwords or keys in the folder |

A real file wins over `_site.lua`, so the sample `index.html` hides your program's front page until you delete it.

In a `.lhtml` file, `<?lua ... ?>` runs code, `<?= value ?>` writes a value with any HTML in it made harmless, and
`<?raw value ?>` writes it as it is, for HTML you built yourself. `layout("_layout.lhtml")` wraps the page in a frame,
which puts it where it says `<?raw content ?>`. `site check` finds Lua mistakes before a visitor does. If a program
fails, visitors get `500`, and the line is in `/srv/webd/access.log`.

## Programs: forms, sign-in and data

`trunkline.app` covers most of what a site needs:

- `app:get(path, f)` and `app:post(path, f)` answer addresses (`/post/:id` fills `c.params.id`), `c:page(title, html)`
  draws a page, `c:render(file, values)` uses one of your `.lhtml` files.
- A form is described once. `c:formHtml(form)` draws it and `c:check(form)` returns what was typed, or nil if something
  is missing or too long. Every post needs a token, which `c:formHtml` and `c:button` add; in HTML of your own write
  `<?raw c:token() ?>`, or visitors get **That form is old**.
- `signup = true` adds `/join`, `/signin` and `/signout`. `"user"` before a function lets only signed-in visitors in,
  and `"owner"` only an owner, whom `site owner alex` creates. Sessions end after 30 minutes idle and whenever `webd`
  restarts.
- `app.db:table("notes", { max = 100 })` is a table saved on disk in `/srv/sites/<name>/db`, out of visitors' reach.
  It holds 500 rows and 128 KiB unless you say otherwise, and a full table refuses new rows, so delete the oldest
  first.

The [API pages](api:) list everything else.

### A guestbook

`mkdir /www`, `/www/app` and `/www/errors`, then make these files. `/etc/webd.cfg`:

<!-- file: web /etc/webd.cfg -->
```
{ port = 80, default = { root = "/www" } }
```

`/www/_layout.lhtml`, the frame:

<!-- file: web /www/_layout.lhtml -->
```
<title><?= title or "Guestbook" ?></title>
<h1>Guestbook</h1>
<?raw content ?>
<hr>
<p><a href="/">Notes</a> | <a href="/about">About</a></p>
```

`/www/_list.lhtml`, the front page:

<!-- file: web /www/_list.lhtml -->
```
<?lua layout("_layout.lhtml") ?>
<?raw c:messages() ?>
<?lua for _, note in ipairs(notes) do ?>
<p><?= note.by ?>: <?= note.text ?></p>
<?lua end ?>
<?raw pages.links ?>
<?lua if c.user then ?>
<?raw c:formHtml(form) ?>
<?raw c:button("/signout", "Sign out") ?>
<?lua else ?>
<p><a href="/signin">Sign in</a> to leave a note.</p>
<?lua end ?>
```

`/www/about.lhtml`:

<!-- file: web /www/about.lhtml -->
```
<?lua layout("_layout.lhtml") ?>
<p>A guestbook on an in-game computer. Today is day <?= os.day() ?>.</p>
```

`/www/errors/404.html`:

<!-- file: web /www/errors/404.html -->
```
<title>Lost</title><h1>Nothing here</h1><p><a href="/">Back to the notes</a></p>
```

`/www/app/_site.lua`, the program:

<!-- file: web /www/app/_site.lua -->
```lua
local app = require("trunkline.app").new({ name = "guestbook", signup = true })
local notes = app.db:table("notes", { max = 100 })
local form = { submit = "Sign", fields = {
  { name = "text", label = "Note", required = true, max = 200 },
} }

local function show(c)
  local list, pages = c:paginate(notes:find(nil, { desc = true }), 5)
  c:render("_list.lhtml", { form = form, notes = list, pages = pages })
end

app:get("/", show)

app:post("/", "user", function(c)
  local values = c:check(form)
  if not values then return show(c) end
  -- A full table refuses, so the oldest note makes room.
  if notes:count() >= 100 then notes:delete(notes:find(nil, { limit = 1 })[1].id) end
  notes:insert({ by = c.user.name, text = values.text })
  c:flash("Thank you.")
  c:redirect("/")
end)

return app:handler()
```

Run `webd`, open it from another computer, follow **Sign in** and **Open an account**, and leave a note. A program in
`app/` is only read again after a restart, so restart `webd` after you edit it; `.html` and `.lhtml` are read every
time.

<!-- extras -->
## One account for many services

The [members example](guide:examples) gives a domain one name and password per person, and a `trunkline.app` site
accepts them. The site needs https. `/etc/webd.cfg` and `/www/app/_site.lua`:

<!-- file: members /etc/webd.cfg -->
```
{
  sites = { ["acme.craft"] = { root = "/www", secure = true, redirect = true } },
  default = { root = "/www" },
}
```

<!-- file: members /www/app/_site.lua -->
```lua
local app = require("trunkline.app").new({ name = "club" })

app:get("/", function(c)
  local who = c.user and ("Hello " .. c.user.display) or '<a href="/signin">Sign in</a>'
  c:page("Club", "<p>" .. who .. "</p>")
end)

app:get("/members-only", "user", function(c)
  c:page("Members", "<p>Only members see this.</p>")
end)

return app:handler()
```

1. Run `cert acme.craft` and `cert members.acme.craft` (the members server answers under that name), make those two
   files, then `pastebin run 9J8g5YaS members` and `/pkg/members/membersd.lua init acme.craft`. It says that the
   site signs members in at its own `/signin`, which is what you want here.
2. `service enable membersd /pkg/members/membersd.lua` and `service enable webd`.
3. Open `https://acme.craft`, **Sign in** as the person you made in step 1. It says hello, and `/members-only` opens.
<!-- /extras -->
<!-- no-extras -->
## One account for many services

Sign-in belongs to one site. One name and password for several services takes an accounts server of your own, which your programs reach through [trunkline.accounts](api:accounts).
<!-- /no-extras -->

## What a page can show

Headings, paragraphs, lists, tables, links, forms, and pictures in CC's `nfp` or `bimg` format. There are no style
sheets and `<script>` is thrown away. A computer shows colours (`<font color="red">`, `bgcolor`, `align="center"`);
a phone ignores them and is 26 characters wide, with a 64 KiB page limit. On a phone a form can also ask for the
visitor's location, signal or held item ([phone apps](guide:phone-apps)).

## Several sites on one computer

```
{
  sites = {
    ["acme.craft"] = { root = "/www/acme", secure = true },
    ["shop.acme.craft"] = { root = "/www/shop" },
  },
  default = { root = "/www" },
}
```

A visitor gets the site for the name they typed, else `default`. `webd` allows 60 requests in 10 seconds from one
address. `site new` sets up a folder from a template (`blank`, `home`, `form`, `event`) with development mode on, so
that changed programs load at once and you see errors; `site publish` checks it and turns that off.

## When it does not work

| You see | Fix |
|---|---|
| `Connection refused` | `webd` is not running: `service status`. |
| `Timed out` | Wrong address, a broken cable, or the chunk is not loaded. |
| **There is no page** | The file name in `/www` differs from the link. |
| `cannot listen on port 80` | A web server already runs here: `service restart webd`. |
| Everybody was signed out | `webd` restarted. |
| Your program's front page is missing | Delete `index.html`. |

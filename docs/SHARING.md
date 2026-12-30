# Sharing what you made

Programs on ordinary computers on the network. Anyone can run their own; nothing is central. `pkg` is
part of the mod; the search engine and web hosting (`hostd`) are examples in `examples/search/` and
`examples/hosting/`, not in the jar. To let somebody else edit your site, see
[site releases and grants](WEB_DEVELOPMENT.md#releases-and-access).

## pkg: programs, templates and themes

```
pkg list shop.craft            what a host shares
pkg install shop.craft/till    look, confirm, install
pkg update [name]              only when you ask
pkg info <name>                files, and which you changed
pkg remove <name>              changed files stay
pkg publish <folder|file.lua>  share from this computer's website
pkg unpublish <name>
```

### Examples

The mod holds no ready-made packages. They are folders in the project's `examples/`: copy one to `/pkg/<folder>` (a
site template to `/pkg/templates/<name>`), read its README and run it ([examples](../examples/README.md)). The copy
is yours: change it and publish it (`pkg publish /pkg/<folder>`) under your own name.

**Publishing** needs a website with https on this computer (`webd`, `cert`). A folder may hold `package.cfg`;
`pkg publish` asks for what is missing and writes it:

```
{ name = "till", version = "1.0", type = "program", title = "Shop till", about = "Takes orders.", author = "Sam" }
```

`type` is `program`, `template` or `theme`. A program's main file is `<name>.lua`. A published version number is
fixed: changed files need a new number.

A program's package may also name `command` (its main file, when that is not the package's name), one `netsetup` choice
`role = { order, label, next, service, port, settings, init }` and one desk section `desk = { id, title, settings }`,
both only for itself; `settings` is a file `/etc/<name>.cfg`. They appear only once the package is installed.

**Installing** puts a program in `/pkg/<name>/` with a starter in `/pkg/bin/` (searched after the built-in
programs), a template in `/pkg/templates/<name>/` (`site new <name>`) and a theme in `/pkg/themes/<name>/`
(`site theme <name>`).

**What is proved.** The download is signed with the certificate of the publisher's site, so it comes from the
owner of that name and each file is exactly the one signed. It does not say the program is safe. **A program can
do everything your computer can**, and a template or theme with server code runs with the same powers when you
serve it. Nothing is ever run by installing.

**Protocol** (https only): `GET /.trunkline/pkg/index` lists; `<name>/manifest` is JSON
`{name, version, type, title, about, author, files = [{path, size, sha256}]}`; `<name>/signed` is a statement with
purpose `pkg` and payload `{iss, name, version, sha256}` of the manifest bytes; `<name>/files/<path>` are the files.
Limits: 32 files, 64 KiB each, 256 KiB together, 32 packages per site.

## searchd: a search engine

It is not in the jar: copy `examples/search/` from the project to `/pkg/search` ([examples](../examples/README.md)).

```
searchd init        its domain, title, first sites
searchd             serve and crawl
searchd add|remove|approve <site>
searchd list
searchd find <words>
```

It reads only listed sites. Visitors may suggest a site at `/add`; suggestions wait for `searchd approve` unless
you let anyone add. For each site it reads `/robots.txt` first (`Disallow`, `Allow`, `Crawl-delay`, agent
`trunkline-search`), waits at least a second between pages, stays on that host, goes at most 5 links deep and
takes at most 30 pages, 200 in all. Pages with a `noindex` robots tag are left out. Only text is kept, and only
letters a to z and digits are searchable. It rereads a site every hour. Settings: `/etc/searchd.cfg`
(`perSite`, `maxPages`, `maxSites`, `delay`, `every`, `open`, `port`, `title`).

**Your own engine** can be built on `searching.index` (in `examples/search/`) ([Lua API](LUA_API.md#hosting)).

**Using it.** In the computer's browser open **Settings** on the start page and type the engine's name; a search
box appears there, and words typed in the address bar are searched. A server owner can name an engine for phones
with `web.searchEngine` in `config/trunkline.json`. A phone suggests it, and uses it once its holder
accepts or chooses another under **Settings > Homepage and suggestions**.

## hostd: rented web space

Not in the jar: copy `examples/hosting/` to `/pkg/hosting` (it needs `examples/members/`).

```
hostd init                 your domain, price, bank
hostd                      run
hostd list
hostd suspend|resume|remove <name>
hostd extend <name> <days>
```

The host needs its own domain. `hostd init` points `*.<domain>` at the computer and makes one certificate for it.
Customers sign up at `https://www.<domain>`, edit files there, and get `name.<domain>`. From another computer:
`hostd put|get|ls|rm <domain> ...`. After `hostd members join <domain> <code>` members sign in with their one
account ([Members](MEMBERS.md)); `signInWith` in `/etc/hostd.cfg` adds another domain. With a price, payment goes through a bank which follows
[PAYMENTS](PAYMENTS.md); a site is closed until paid, and its files are kept.

Defaults: 20 customers, 24 KiB and 20 files each, 12 KiB a file, `.html .txt .nfp .bimg` only. Ready parts,
written into a page: `{{counter}}`, `{{guestbook}}` (30 entries), `{{contact}}` (30 messages, read in the control
panel).

A customer may use their own domain: `hostd domain <host> <name>`, then the domain's owner runs
`cert sign <name> <host>` and points the name at the host. The key never leaves its owner. `hostd domains` and
`hostd undomain` list and remove; at most 4 a customer.

### Why customers' Lua is not run
CC: Tweaked's Lua (Cobalt) has no limit on memory: a program which doubles a string thirty times takes a gigabyte
in a few instructions, and nothing inside Lua can measure or stop that. A customer's code could stop the host's
computer or strain the server, so it is never run. Pages are sent as they are.

### What the host's owner can see
Everything a customer uploads, their messages and guestbook. Passwords are stored only as PBKDF2 verifiers.

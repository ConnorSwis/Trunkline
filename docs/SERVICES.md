# Services: web, chat, mail, phones

> **These programs are not in the mod's jar.** Copy `examples/chat/`, `examples/mail/`, `examples/exchange/` and `examples/print/` from the project to `/pkg/<folder>` on a
> computer and run the program from there ([examples](../examples/README.md)). Commands below written as `name`
> mean `/pkg/<folder>/name.lua`, unless you put it on the path. `netsetup` does not install them.

Services run on in-game computers. The web server (`webd`) is part of the mod; `netsetup` sets up only the network,
address and name. Run `trunkline` for the list of programs and `help <name>` for details.

## Keeping services running

```
service enable webd          start now and after every reboot
service status
service logs webd
service restart webd
service stop webd            until 'start' or a reboot
service disable webd
service enable greeter /greeter.lua 7000     your own program
```

A stopped program is restarted after 1, 2, 4 ... up to 60 seconds. The computer must be loaded (server rack).

## Web

`webd` serves `/www` on port 80. `webd init` writes a sample. Virtual hosts, logs and rate limits go in
`/etc/webd.cfg` (`help webd`). Dynamic pages are Lua files in `<site>/app/` (`help trunkline-web`); escape
anything visitors send.

```
browser acme.craft
browser --monitor right acme.craft
```

Keys: `g` address, `tab` next link or field, `enter` follow or send, `b` back, `f` forward, `r` reload,
`a` bookmark, `m` bookmarks, `h` history, `q` quit. Pages cannot run code. Pictures (nfp, bimg) up to
164x81 cells and 64 KiB.

## Chat (IRC-style, port 6667)

Server: `ircd init [name]`, then `ircd` (or `service enable ircd /pkg/chat/ircd.lua`).
`ircd oper <name>` adds an operator, `ircd password` sets a server password, `ircd accounts` and
`ircd drop <account>` manage accounts.

Client: `/pkg/chat/irc.lua <server> [nick]`. Options `--port`, `--register`, `--login`, `--pass`.

Inside: `/join #chan [key]`, `/part`, `/msg nick text`, `/query nick`, `/me`, `/nick`, `/topic`, `/names`,
`/list`, `/who`, `/whois`, `/register pass`, `/login pass`, `/chanreg`, `/server save [name]`, `/quit`;
`/help` shows the rest.

Defaults: 40 clients, 4 per address, 64 channels, 200 accounts.

This is not RFC IRC; ordinary IRC clients cannot connect.

## Mail (port 25)

A mail server needs a registered domain:

```
maild init acme.craft
maild adduser alice@acme.craft
domain set acme.craft mail A <server address>
domain set acme.craft @ MX mail
maild check
service enable maild /pkg/mail/maild.lua
```

Other commands: `maild domain add|remove <domain>`, `passwd`, `deluser`, `users`, `quota <address> <bytes>`,
`alias add <a> <to...>`, `alias remove`, `alias list`, `queue [drop <id>]`, `flush`.

Client: `/pkg/mail/mailbox.lua alice@acme.craft` (`--server <host>`, `--forget` removes the saved login; the
built-in `mail` program only logs in, see [sign-in codes](LUA_API.md#verify)). Keys: `c` write,
`enter` open, `r` reply, `a` reply all, `f` forward, `d` delete, `s` save attachment, `b` back;
while writing, `Ctrl` opens Send/Attach/Cancel.

Defaults: 128 KiB and 200 messages per mailbox; 48 queued messages per server (12 per account). A message is at most 32 KiB. Mail for an
unreachable server is retried and given up after a day. Mail is not encrypted.

## Phones

Set up an exchange on one computer:

```
pbxd init acme.craft
pbxd add 100                 asks for the account password
pbxd add 101
service enable pbxd /pkg/exchange/pbxd.lua
```

`pbxd init` also asks whether phones may sign up for a number by themselves, which numbers to give out
(1000 to 1999) and how many one computer may hold (2). `--signup on|off` skips the questions.

and publish it:
`domain set acme.craft _phone._datagram SRV 0 0 5060 @` with an `A` record for `acme.craft`.

On a phone block's **Number** page (**Manual setup**), or with `phone setup` on a computer, enter the number, the domain
`acme.craft`, the account (the number unless you chose another) and the password. It should say the phone is
registered.

Other exchange commands: `passwd <account>`, `remove`, `name <number> <name>`, `group <number> <members...>`,
`mode <group> order|rotate`, `ring <seconds> [group]`, `forward <number> <target> [fallback]`,
`forward <number> off`, `trunk <prefix> <domain> [keep]|off`, `alias <domain> [off]`, `list`, `log`.

Computer phone: `phone` (screen), `phone dial <target>`, `hangup`, `status`, `off`, `add <name> <number>`,
`del`, `contacts`, `history`, `directory`. Targets: `101`, `101@acme.craft`, `ip:10.0.1.7`.

A pocket computer needs a wireless card. Accept calls through the chat prompt, or
`/trunkline phone status` to show it again.

### Sign-up and texts

With sign-up on, `phone signup acme.craft` gets a number without typing a password. The owner sees them
with `pbxd signups` and takes one back with `pbxd remove <number>`. Change the offer with
`pbxd signup on|off`, `pbxd signup range <first> <last>` and `pbxd signup limit <n>`.
A sign-up that never logs in expires after a day, a used one after 90 days without a login; a forwarded
number is kept. `pbxd signups clear unused` or `all` removes them in bulk.

Send a text with `phone send <to> <text>` or from **T texts** in `phone`. A text is at most 500 bytes and
shows `delivered` or `stored`. The exchange keeps texts for someone who is away: 50 per number (400 in
all) for 7 days. `pbxd messages` lists who is waiting for what, without the words;
`pbxd messages delete <code>` and `pbxd messages clear <number>|all` remove them. Texts are not encrypted.

A [cellphone](CELLPHONE.md) needs no password typed: it uses **Get a number**. An access point or radio tower
can name your exchange as its **Phone carrier** (on its Network or Channel page), so phones find it by
themselves.

### Queues, menus, pickup and forwarding

- **Queue** (`pbxd queue 800 Desk 100 101`): callers to 800 wait their turn and see their place. Members
  are offered the longest waiting caller in turn. If those offered are busy or do not answer, the caller goes
  back to the front; after three tries they hear the usual busy or no-answer result. At most 20 wait, for
  5 minutes unless you set `pbxd queue 800 wait <30-900>`. `pbxd queue 800 off` removes it.
- **Menu** (`pbxd menu 500 text ...`, `pbxd menu 500 1 100 Shop`): the caller sees the choices and presses a
  number within a minute. A choice leads to a number, group, queue or menu (4 menus deep, no circles).
- **Pickup** (`pbxd pickup on`, off by default): a member of a group or queue dials `*8600` to take a call
  ringing at group 600, or `*8101` for a colleague's ringing call.
- **Forwarding set on a phone** applies once the phone has logged in. Your own `pbxd forward` wins, and
  `pbxd forwards deny` ignores what phones ask for. Circles are refused.

`pbxd list` shows all of these. Waiting and menu callers hear nobody and nobody hears them: the exchange only
writes on their screen. The exchange cannot see when a call ends, so it learns that a member is busy only when
the caller comes back from them. Callers need a phone of this version to see their place or a menu.

For [fax machines](FAX.md) the exchange only says where the other machine is and signs who is sending.
It never holds a page.

### Verified callers

An exchange with a certificate for its domain signs who is calling and texting, and phones show a check mark
(`[verified]` in the computer `phone` program). Without one, everybody shows as **Unverified**; calls still
work. The certificate needs the domain's key on the exchange computer: `pbxd init` offers to make
it there (`--cert on|off` skips the question), `pbxd cert` makes it later, and a running `pbxd` renews it.
The status screen shows `Callers verified` or `unverified`.

- A call is signed for numbers logged in to the exchange, with a domain (`100@acme.craft`), and only for that
  one call, from that one address, for 60 seconds. A call to another exchange goes through your own first.
- A text is signed for that sender, recipient and wording, and stays valid while the exchange keeps it.
- The receiving phone asks the registry (`10.255.0.53`, DNS type `KEY`) for the domain's owner key, keeps it
  five minutes and waits at most 2 seconds. No answer, no signature or a wrong one means Unverified.
- Direct calls (`ip:`) and unregistered phones are never verified.

Audio needs Simple Voice Chat on the server and both players; only phone blocks and carried pocket computers
carry it. See [Gameplay](GAMEPLAY.md#telephones).

## Events, fax and printing for programs

Services can tell each other what happened with [`trunkline.events`](LUA_API.md#events-and-operations), drive a
[fax machine](FAX.md#programs) and run a [print server](PRINTING.md). A phone exchange can record how long calls
lasted, never what was said, and give out SIM cards: `/pkg/exchange/sim.lua` writes one in a disk drive beside the computer running
`pbxd` (see the [cellphone guide](CELLPHONE.md#writing-a-card); `pbxd code <number>` and `pbxd replace <number>`
still give one-time codes and end a lost card); see
[call records](LUA_API.md#call-records).

## Writing your own programs

Example programs, including the servers above and whole businesses, are in the project's `examples/` folder
([Sharing](SHARING.md#examples)). `examples/snippets/` has short programs, one library each.

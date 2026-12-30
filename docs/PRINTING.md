# Printing

> **These programs are not in the mod's jar.** Copy `examples/print/` from the project to `/pkg/<folder>` on a
> computer and run the program from there ([examples](../examples/README.md)). Commands below written as `name`
> mean `/pkg/<folder>/name.lua`, unless you put it on the path. `netsetup` does not install them.

A computer with CC printers beside it (or on its wired modem network) can print for others.

## Set up a print server

1. Place a printer against the computer and put paper and black dye in it.
2. Run `printd name Office printer`, then `printd`. To keep it running: `service enable printd /pkg/print/printd.lua`.

To let players find it by a name, give the domain an SRV record `_print._stream` pointing at port 631, or
use a plain A record. An address such as `10.0.1.5` works too.

## Print

```
lpr status 10.0.1.5
lpr 10.0.1.5 notes.txt
lpr 10.0.1.5 notes.txt --copies 2 --title Minutes
lpr job 10.0.1.5 <id>
lpr cancel 10.0.1.5 <id>
```

In the computer `browser`, press `s` to send the page you are reading to a printer.

## Limits

- Pages are 25 characters wide and 21 lines long. Long lines wrap; a form feed starts a new page.
- At most 16 pages and 4 copies a job, 32 jobs in the queue and 4 from one computer.
- The queue is kept when the computer restarts. A page which has left the printer is never printed again. If
  the computer stopped at exactly that moment, the job notes that a page may be missing.
- Out of paper or ink, or with a full output tray, the job waits and says why.

## Who may print

```
printd allow local                  your own network (the default)
printd allow 10.0.1.0/24 10.0.2.0/24
printd allow all
printd allow accounts
printd adduser alice
```

With an account: `lpr 10.0.1.5 notes.txt --account alice`.

## Charging for pages

The mod takes no money. With a price, each job waits until the owner releases it, so take the payment first, in
whatever way you like:

```
printd price 2          per page; 'off' for free printing
printd jobs             what is waiting
printd release <id>     print it
printd receipts         what was printed lately
```

Restart `printd` after changing a setting. A program can release jobs itself. A sender can ask the price first
(`lpr quote <printer> <file>`) and **hold** a job (`--hold`) until they release it. To build your own print shop,
`printing.server` (in `examples/print/`) gives the queue, events and receipts
([Lua API](LUA_API.md#printingserver-examplesprint)). A page which may have left the printer just before a restart
is not charged twice; the receipt says it is unsure.

## Fax

Fax machines send text pages between numbers, without a computer: [Fax machine](FAX.md).

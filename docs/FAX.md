# Fax machine

A fax machine sends the text of a document to another fax machine, which prints it on its own paper.
Faxes go between fax machines and computers; a phone has none, and a fax to
a phone number is refused like a number without a fax machine.

## Making one

Craft it from paper, a handset, redstone, a stone button, two iron ingots and a copper cable (the recipe
book shows the layout). Cable it to your network like a telephone. It can only be used from nearby.

## Getting a number

Open the machine and go to **Setup**. Type your exchange's domain and press **Get a number**, or choose
**Manual setup** if the exchange's owner gave you a number and password. Only the owner of the machine
(or an operator) can do this. Without a number you can still send to `ip:address:5060` on your own network.

## Sending

Put a CC: Tweaked printout, a written book or a printed fax page in the **Document** slot, type the number
(or pick a contact) and press **Send fax**. Only the title, text and page breaks are sent; the item stays
where it is. A fax has at most 16 pages of 8 KiB each. **Sent** shows what became of it:

- *Delivered with signed receipt*: the other exchange confirmed, with its certificate, that the machine got it.
- *Delivered, no signed receipt*: the other machine said it stored it, but nobody signed for it.
- *Failed: ...*: nothing was stored there, or the answer never came.

## Receiving

A fax is saved first and then printed: each page uses one sheet of paper and one dye of any colour, and
goes into one of six output slots. Out of paper, dye or room, the fax waits. A machine keeps 16 faxes; in
the **Inbox** you can read, forward, print again, delete or block the sender.

A machine takes at most 5 faxes a minute from one address. Under **Setup** you can accept only contacts
and verified senders, and manage blocked numbers. Contacts are behind **Contacts** on **Send**. Nothing on
the machine's screen scrolls: long lists and long faxes turn pages with **Prev** and **Next**.

**Sender verified** means the sender's exchange signed the fax and your machine could check that
signature. Anything else says **not verified**: treat the number on it as a claim.

## The printed page

Use a fax page to read it. Its header says who sent it, whether that was verified, when, and the page
number. To copy one by hand, craft it with one paper and one dye: you keep the original and get a copy.

## Hoppers

From the top or a side a hopper fills the document, paper and dye slots; from below it takes printed pages.
A machine without a password has an open paper tray, as a real one; a password closes it.

## Good to know

- Breaking a machine keeps everything: its number, faxes, contacts, rights and what is in its slots come back when the
  item is placed again. **Reset** on the Setup tab, or `factoryReset()`, clears it. See
  [Moving and resetting devices](DEVICES.md).
- Stored faxes and lists are in `data/trunkline/fax/` of the world, one file for each machine or phone; print progress is saved with the block,
  so a page is not printed twice after a restart.
- A send which was still on its way when the server stopped shows as failed.
- A fax machine cannot take voice calls. Network tools list it as a telephone.

## Programs

A computer beside the machine (or on its wired modem) can use it once the owner gives it rights under **Setup >
Computers**: **send**, **receive**, **read**, **admin**, for at most 8 computers. The calls and events are in the
[Lua API](LUA_API.md#fax-and-printing). For example:

```lua
local fax = peripheral.find("trunkline_fax")
local id, code, message = fax.send({ to = "150", title = "Order", text = "Two loaves", ref = "order-12" })
print(id or message)
```

A machine which a computer receives from makes room only after that computer has acknowledged a fax; until then a
full machine turns senders away.

## For developers

`dev.trunkline.core.fax.Faxes` (from `NetEngine.faxes()`) sends and receives for any telephone host, and
`dev.trunkline.mod.fax.FaxLibrary` keeps the lists.
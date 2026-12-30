# The owner's desk

> **These programs are not in the mod's jar.** On a computer type `pastebin run 9J8g5YaS desk`, or copy `examples/desk/`
> from the project to `/pkg/<folder>` by hand, and run the program from there ([examples](../examples/README.md)). Commands below written as `name`
> mean `/pkg/<folder>/name.lua`, unless you put it on the path. `netsetup` does not install them.

One place to look after the services you run: people and invitations, mail boxes, phone numbers, groups, menus
and queues, print accounts, web sites, what the router sells and the activity journal. It is an ordinary program
(`desk`) and ordinary web pages on your own computer; nothing central, no operator rights.

## Set it up
    desk init

It asks for a name (like `desk.acme.craft`), makes the padlock, adds the pages to `webd` and asks whether you
want to manage from elsewhere. Then `service enable webd`. Open `https://desk.acme.craft/desk` in the computer
browser or on the cellphone. At the computer, `desk` shows the same things full screen.

A section appears for a service once it is set up on that computer (`maild init`, `pbxd init`, `membersd init`,
a `printd` setting, `webd`, a router beside it, `/etc/bank.cfg`, `/etc/shop.cfg`, `/etc/isp.cfg`).

## Bank, shop and provider
These programs hold their money and orders while they run, so their section is offered by the running program
and does what its own pages do (same code, same rules, journal with your name). They serve their own https pages,
so they do not share a computer with `webd`: join them to the desk (`desk code` there, `desk join` on them,
`service enable desk desk agent`). Once joined, their own staff and owner pages only point to the desk. Without a
desk those pages keep working as before.

- Bank: customers (look up, open, statement, items, freeze, deposit, pay out), which items are money (lay one in
  the counter), the unit, rules, fees, corrections of money and of items, warnings. Deposit and pay
  out need the number on the bank's screen; a pay-out needs the customer's approval on their phone.
- Shop: goods, orders, payments, refunds (approved at the bank; the answer has the link).
- Provider: customers (give service, cut off) and what is on offer.

The bank, shop and provider sections appear on the computer where that example runs. The desk itself also has a
**billing** section (invoices kept in `/srv/billing`) and **Review**, which lists roles and orders whose holder can
no longer be told by name: **Give** or **Drop**. A running program adds its own section with
`desk.publish(section)` (gone after a restart; `desk.unpublish(id)`).

Desk staff may do what bank staff could; only owners freeze staff, change rules, take fees or correct.

Adding a mail box: type the name, press **Add box** (a password is made and shown once). Removing one: press
**Remove** on it, then **Yes, remove**.

## Who may do what
- Managing from elsewhere is **off** until `desk on` is typed at the computer (or you agree during `desk init`).
- The pages need https and a signed-in owner or staff member (of your members, or an account from
  `desk owner <name>`). Every form carries a token. Every change is written to the journal.
- Some actions are for owners only. Staff cannot change an owner or another staff member.
- Actions which destroy or cut off something ask again. With `desk approvals on`, they also need a confirmation on
  your phone, in the installed desk app: its sheet shows the action, the row and what you typed (long values cut
  short and marked so, passwords not shown). What does not fit on the sheet is not done. The first phone which
  confirms becomes yours. To take another, run `desk approvals off` at the computer, then Desk, Phone, "Forget my
  phone", then `desk approvals on`.
- Someone at the computer itself can do anything an owner can.

## Services on other computers
On the desk computer: `desk code` (or Desk, Other computers). On the other one:

    desk join desk.acme.craft <code>
    service enable desk desk agent

The other computer asks the desk every few seconds, over https and signed with its own key, so it needs no name
or certificate of its own. It sends what its sections show and does what the desk asks. `desk drop <id>` ends it,
and `desk leave` there does too. Note that the desk computer can then do everything those sections offer.

## Add a section of your own
Put a file in `/etc/desk/`, say `/etc/desk/farm.lua`:

    local desk = require("ownerdesk.desk")
    return desk.section({
      id = "farm", title = "Farm",
      view = function()
        return {
          figures = { desk.figure("Wheat", 42) },
          lists = { { title = "Fields", actions = { "add" },
            rows = { { id = "north", text = "North field", actions = { "water" } } } } },
        }
      end,
      actions = {
        water = { label = "Water", run = function(_, ctx)
          rs.setOutput("back", true)
          return "Watering " .. ctx.row
        end },
        add = { label = "Add field", fields = { { name = "name", label = "Name", required = true } },
          run = function(values) return "Added " .. values.name end },
      },
    })

That is all: it shows on the screen, on the pages, and from another computer through `desk agent`.

### The interface
- `desk.section{ id, title, role, view, actions }`. `role` is `"staff"` (default; owners too) or `"owner"`.
- `view(ctx)` returns `{ figures, notes, lists }`. A list is `{ title, empty, rows, actions }`; a row is
  `{ id, text, note, actions }`. `actions` name entries of the section's `actions`.
- An action is `{ label, fields, confirm, role, run }`. `confirm` makes it ask again. The first button of a list
  is shown as a form right in the page unless it has `confirm`.
- A field is `{ name, label, type, options, value, required, max }`; `type` is `text`, `password` or `select`.
- `run(values, ctx)` returns a message, or `nil, why`. `ctx` has `who`, `role`, `row` (the row's id) and `member`
  (the signed-in member's name). Errors are caught and shown.
- A file may also return a list of sections, or `function(env)` returning either, or `nil` for "not here".
- A section can only be used on rows it showed: the desk checks that again before `run`.

A long list is shown 50 rows at a time, with **Next page** and **Previous page** (the page is the same for
everyone who looks).

Limits: 12 lists, 5000 rows a list, 200 characters a value, 12 sections from another computer, 24 published by programs, 16 computers. Text from another computer is always escaped.

# Business: one way to do money and sales

A bank with accounts, a vault of real items and confirmations on the phone; a shop; a provider which sells Wi-Fi
plans; an arcade and a pawn shop. It is one way among many, built only from what any player's program can use: the
web server, certificates, items:move, the router, the desk and confirm.

| Folder | What it is |
|---|---|
| biz/ | The shared modules: ledger, checkout and pay (the payment protocol), billing, trade, agree, staff, counter, holdings, site (signed-in pages), approve (asks on the phone with trunkline.confirm), hostshop, events (the names of its events) |
| bank/ shop/ isp/ tokens/ swapshop/ | The programs |
| desk/ | Desk sections for invoices and router plans: copy to /etc/desk/ (needs ../desk) |

## Install

Copy examples/members to /pkg/members, examples/desk to /pkg/desk, and this whole folder to /pkg/business on a computer (a disk will do; it is larger than `pkg publish` takes), then
run for instance `/pkg/business/bank/bank.lua`. Each program adds the folder to its module path, so
`require("biz.ledger")` works wherever the folder lies; the desk sections and the site templates expect
/pkg/business.

To confirm on the phone: the customer installs the bank's site as an app, opens "Link your phone" and confirms once.
What waits for a yes is listed under "Waiting for your yes" (/approvals).

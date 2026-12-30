---
title: Payments and confirming
purpose: Take payment your own way, hand things over once, and get a yes which only the person can give.
keywords: pay, money, bank, shop, sale, confirm, approve, pin, verify, code, access, auth, receipt
group: Programs
---

**The mod has no money.** You decide what counts as payment (items in a chest, a coin of your own, a promise) and your
program checks it. The mod gives you the tools around that.

## Hand over once

Check the payment, **write down** that you handed it over, then hand over. In the other order a crash in between gives
it twice. Give every sale a number:

<!-- file: sale /sell.lua -->
```lua
local store = require("trunkline.store")

local sale = ...
if not sale then return print("Usage: sell <sale number>") end

local done, code = store.update("/srv/sales.cfg", function(sales)
  if sales[sale] then return nil end -- nothing to write
  sales[sale] = { at = os.epoch("utc") }
  return sales
end, {})

if code == "unchanged" then return print("Sale " .. sale .. " was handed over before") end
if not done then return printError("Cannot record it: " .. tostring(code)) end

redstone.setOutput("back", true)
sleep(1)
redstone.setOutput("back", false)
print("Handed over sale " .. sale)
```

1. Save it as `sell.lua`, with a dispenser or door on the computer's back.
2. Run `sell 7` twice. The second time prints `Sale 7 was handed over before`.

`trunkline.access` (passes for a time or a number of uses) takes an `op` id and a router takes a `requestId` for the
same reason: a retry counts once. Keep chests and the computer behind walls, since a program cannot stop a pickaxe.

![A bridge with a gate and a computer beside it](scene:toll-bridge)

## Confirm on the phone

A site or program cannot make a phone do anything. It writes a question, shows a link, and the holder reads the exact
text in the site's installed [app](guide:phone-apps) and presses **Hold to confirm**, with the **Phone PIN** if set.
The phone signs that text with a key it keeps for that app. No program can press it.

```lua
local confirm = require("trunkline.confirm")
local c = confirm.new("/srv/demo/confirm", { host = "acme.craft" })
local id, link = c:ask("Pay 5 diamonds to Acme Goods?")
print(link)          -- put it in <a href="...">
print(c:take(id))    -- nil pending
```

After the yes, `c:take(id)` returns the proof **once**, and your program acts on it. In a `trunkline.app` site use
`app:confirm()`. The text is at most 500 characters in 12 lines and a request lasts 300 seconds unless you set it. It
needs https. To let only one phone answer, store the proof's `key` for that account (only for someone already signed in
another way) and pass it to `ask`.

## Checking who someone is

- A code by mail or text proves they can read that address now, nothing more. The computer needs `mail login` (with a
  <!-- extras -->[mail server](guide:examples)<!-- /extras --><!-- no-extras -->mail server, a program of your own which speaks the [mail protocol](doc:protocols/basics.md)<!-- /no-extras -->) or a number (`phone signup <exchange>`). Send only to addresses you listed yourself,
  or strangers can make you send.

  ```lua
  local verify = require("trunkline.verify")
  local id, why, message = verify.start("alex@acme.craft", { name = "the front door" })
  if not id then error(message, 0) end
  write("Code: ")
  if verify.check(id, read()) then redstone.setOutput("back", true) end
  ```

  A code lasts 10 minutes, works once and allows five tries.
- `trunkline.auth` checks a password which is never sent: the server keeps a scramble of it (`auth.register`), sends a
  fresh `nonce`, and `auth.check` tests the answer made with `auth.respond`. Protect the server's files, because a
  stolen scramble logs in to that server.
- Website sign-in and shared accounts: [websites](guide:websites).

## A working bank

<!-- extras -->
The `business` [example](guide:examples) is one model: a bank keeps real items in chests, a shop sends the buyer to it,
the buyer confirms on their phone, and the shop asks the bank for a signed receipt, then checks the order, account and
amount before handing over once. Your own design needs the same checks.
<!-- /extras -->
<!-- no-extras -->
A bank is a program you write: it keeps real items in chests, the buyer [confirms on their phone](#confirm-on-the-phone), and the shop checks the bank's answer (order, account and amount) before it hands over, once. [trunkline.ops](api:ops) keeps a journal of moves which must not happen twice.
<!-- /no-extras -->


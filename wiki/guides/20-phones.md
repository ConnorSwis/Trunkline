---
title: Phones, calls and texts
purpose: Get a number, call and text, use a desk phone or a SIM card.
keywords: phone, cellphone, number, call, text, sms, voice, desk phone, telephone, sim, pin, forwarding, conference, tower
group: Phones
---

A [[cellphone]] is a computer on your network which you carry. It joins Wi-Fi and radio towers. To have a short number which works anywhere it needs a **phone exchange**, the in-game phone company: a program on some player's computer. If nobody near you runs one, [start your own](guide:phone-company).

<!-- extras -->
Somebody has to run it. On the computer which is to be the exchange, `pastebin run 9J8g5YaS exchange` installs the ready one.
<!-- /extras -->
<!-- no-extras -->
**The mod brings no exchange**: somebody has to [write one](guide:phone-company). Until then phones still reach each other on one network, or by address ([without an exchange](#without-an-exchange)).
<!-- /no-extras -->

```
you dial 1001
1 you to exchange: where is
  1001?
2 exchange to 1001: a call is
  coming
3 exchange to you: its address
4 you to 1001: ring, talk

you dial
1000@phone.north.craft
your exchange says "ask North",
and North does steps 1 to 4
```

A tower or access point only puts the phone on the network; from there the call crosses the same routers as any other traffic. The exchange introduces the two phones and then drops out, and it never hears them. The voices need the Simple Voice Chat mod; without it calls connect silently.

## Get a number

1. Join the network. The phone prefers known Wi-Fi over a tower and changes over by itself, never during a call.
2. Where the network's owner has named an exchange, the home screen offers **Get a number**. Press it. Otherwise open **Settings**, **My number** and type the exchange's domain.

![The cellphone after getting a number](screen:phone-got-number)

A [[sim_card]] does both steps at once: hold the phone, put the card in your other hand and right-click. The number, Wi-Fi and contacts come with it. **Settings**, **SIM card**, **Take SIM out** removes it again, number included. Whoever holds the card has the number.

## Call and text

Open **Keypad**, type the number and press **Call**. The other phone rings; answer with **Accept**, or press **Y** while it is put away. Only a person can answer and open a microphone, never a program.

| Dial | Reaches |
|---|---|
| `1001` | a number at your exchange |
| `1001@phone.north.craft` | a number at another company |
| `ip:10.0.1.20` | a phone or computer at that address, with no exchange |

![An incoming call with Accept and Decline](screen:phone-incoming-call)

During a call you have **Mute**, **Speaker**, **Hold**, **Keypad** and **Hang up**, and under **More** transfer and **Add call** (up to 7 others). Forwarding (always, or when busy or unanswered) and blocked numbers are under **Settings**.

Received texts are under **Texts**, where you reply. A new conversation starts from an `sms:` link on a web page or from an [app](guide:phone-apps). A text to a phone which is off waits at the exchange for 7 days.

A **check mark** beside a caller means their company signed for the number. **Unverified** means it is only what the caller claims.

## Without an exchange

1. Join both phones to the network: **Settings**, **Networks**.
2. On each open **Settings**, **My number**, **Manual setup**, type a number and leave the rest empty.
3. Dial that number. It reaches a phone on the same network. A phone further away is dialled by address, such as `ip:10.0.1.20` (**Settings**, **About** shows it). Neither gets through another house's home router.

Texts travel the same way. Texts to a phone which is off, forwarding and check marks need an exchange.

## A desk phone

A [[phone]] block is a fixed telephone on a cable.

1. Get a number and password from the exchange's owner.
2. Cable the phone, open its **Number** tab, **Manual setup**, and enter the number, the exchange and the password. Without an exchange, the number alone is enough.
3. Dial on **Keys**.

![A telephone block on a log](scene:desk-phone)

Anyone at the block can answer. Walk more than 8 blocks away and your microphone closes; you have 30 seconds to use the phone again. **Speaker** plays the call aloud for 12 blocks, and the block gives redstone while ringing.

## When it does not work

| The phone says | It means |
|---|---|
| Exchange not found | wrong domain, or the name has no address |
| No response. Check that the exchange is running. | the program is stopped, or your provider has not switched this phone on |
| Unavailable | the other phone is off, out of range, or blocked you |
| Only customers of its carriers may use this network | this tower needs a SIM of a company it works with |

Somebody who picks up your phone can read your texts and contacts. The PIN only guards [approvals](guide:money) which sites ask for.

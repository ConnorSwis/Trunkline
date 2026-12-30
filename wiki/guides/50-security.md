---
title: Who can do what
purpose: Owners, passwords and approval, what a stranger can do, and what nothing protects.
keywords: security, password, owner, operator, rights, approval, lock, protect, claim, tap
group: Help
---

Each block remembers who placed it. Without a password, that owner and server operators can change it, and everybody else gets a reduced, read-only screen. Once you set a password, everyone types it, you included, and whoever knows it has full control. Server operators can always read the world's files, keys and saved passwords included, so never use a real one.

A password does not stop someone mining the block. That is a separate switch, **Only the owner can remove it** (router **Access** page; **Settings** on towers and the Registry Node). It also protects the cables you placed which join that block: others cannot cut, dye, extend or tap them, though a customer may still plug a home router in. Cables placed by commands or structures have no owner. Lockers are always the owner's. Computers, disk drives and network interfaces cannot be protected: use a land claim mod.

With nothing set up, a stranger can:

- cable into your wire, get an address and reach your computers;
- read passing traffic with a [[cable_tap]];
- join an open access point;
- add a router which routes into your networks;
- pick up your blocks.

To stop that:

1. On your router, **Access**, set an **Access password** and switch **Only the owner can remove it** on.
2. Switch **New devices wait for approval** on if only your own machines belong there. A new device gets nothing, not even an address, until you press **Approve**. Switches have the same setting.
3. Give every access point and tower a password.
4. Use [https](guide:https) for anything with a sign-in. Plain `http`, chat, mail and texts can be read on the cable.

![The router Access page](screen:router-access)

## Programs

A program on a computer beside a device which somebody placed sees little more than a stranger does (a block with no owner and no password obeys any computer). Either it calls `unlock("password")`, or it asks with `requestAccess` and you press **Allow** on the device's **Computers** page, which grants only the rights it asked for (**lines**, **routes** or **settings**) and keeps your password out of its files. Whoever can read a computer's files can read what it stores, your domain keys among them.

A program can never answer a call, open a microphone or give rights to another computer.

## If you lose the password

The owner or an operator runs `/trunkline password clear <x> <y> <z>`.

# Your locker on a website

One `_site.lua`: sign in, see the six slots, make a new code, free an empty slot.

1. Copy `app/_site.lua` to `/locker/app/_site.lua` on a web server computer.
2. On the locker press **Manage**, open **Network** and press **Show key**.
3. `edit /srv/sites/locker/config` and put in `{ address = "192.168.1.20", key = "THE-KEY" }` with yours.
4. `site use /locker`, then `site owner alex` makes your account.
5. Serve `/locker` over https: `secure = true` for it in `/etc/webd.cfg`, a name pointing here
   and `cert <name>` ([https](../../wiki/guides/32-https.md)).

The key opens the whole locker: keep that computer yours. A code is shown once; collecting stays at the block.

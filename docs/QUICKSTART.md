# Quick start: from blocks to a website

You need: 1 router, 1 registry node, 2 network interfaces, 3 or more copper cables, 2 advanced computers
(basic computers work too). Recipes are in [Gameplay](GAMEPLAY.md). In creative, use the Trunkline tab.

## 1. Place the blocks

Seen from above:

```
[computer][interface][cable][ router ][cable][interface][computer]
                            [ cable  ]
                            [registry]
```

1. Place the router.
2. Put one cable on each of three sides of it (runs can be longer).
3. Put a network interface at the end of two cables, and a computer against each interface (sneak when you place
   a block against a computer, or its screen opens instead).
4. Put the registry node at the end of the third cable.

A new router is a **home router**: everything cabled to it is one private network and gets an address
automatically. Right-click the router to see what is on each side; the pill at the top says **Ready** or
**Needs attention**.

## 2. Check the address

Turn on the first computer and run `ip`. You should see something like:

```
eth0 up wired dhcp
 addr 192.168.1.10/24
 gw   192.168.1.1
 dns  10.255.0.53
```

The last number may differ. The router's **Devices** page lists the computer, and you can give it a name there.

## 3. Start a website

On the first computer run `netsetup` and answer:

| Question | Answer |
|---|---|
| Set a fixed address? (y/N) | Enter |
| Name (blank to skip) | `acme.craft` |
| Point it here? (Y/n) | Enter |

`netsetup` registers the name and points it at this computer; it installs no server. The last question comes
because this router has no line to a provider yet: the name then works inside your own network. Then start the web
server:

```
webd init
service enable webd
reboot
```

`webd init` writes `/www/index.html`. An enabled service starts with the computer: after the reboot,
`service status` shows `webd: running`.

For people outside your house, the router needs a line to a provider. Then:

1. Run `netsetup` again and answer `y` at **Do both now?**. It points the name at your router's outside address and
   tells you the port forward: on the router, **Internet**, **Add**, port 443 to this computer.
2. Only port 443 is forwarded, so the site needs a padlock: run `cert acme.craft`, then put
   `sites = { ["acme.craft"] = { root = "/www", secure = true } },` into `/etc/webd.cfg` above the `default` line, and run
   `service restart webd`.

Others then visit `https://acme.craft`.

## 4. Visit it

On the second computer run:

```
browser acme.craft
```

Press `q` to quit. Then edit `/www/index.html` on the first computer and press `r` in the browser to reload.

## If it does not work

On the second computer run `diagnose acme.craft 80`. It checks each step and says where it fails.
Also see [Troubleshooting](TROUBLESHOOTING.md).

## Keep it running

A computer only runs while its chunk is loaded. To keep a server running when nobody is near, place a
server rack in the same chunk.

## Next: something of your own

- The same site on a cellphone, with sign-in, saved notes and an app: [website and phone app](../wiki/guides/33-phone-apps.md).
- Sell internet and phone service to others: [internet providers](../wiki/guides/11-providers.md).
- Earn something with a web page: the [toll bridge](BUSINESS.md#a-toll-bridge).
- Small examples and projects: the [handbook](HANDBOOK.md). Chat, mail and phones: [Services](SERVICES.md).

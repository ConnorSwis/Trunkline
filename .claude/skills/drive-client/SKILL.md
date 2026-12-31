---
name: drive-client
description: See the mod in a real Minecraft client - run the screen tests with pictures, or start a test server with one or two clients and click, type and look around by command. Use to check how something looks or works for a player.
---
# Looking at the real game

It opens game windows on the owner's machine: ask first, unless they asked for it. Needs a desktop session, and for the
server the EULA (`docs/STATUS.md`). Never touches the owner's own Minecraft.

**Pictures of the device screens** (minutes): `scripts/verify.py screens --loader fabric`. Then open the pictures in
`reports/client/ui2/` and read `results.txt`. Other sets (phone, fax, blocks) are the `-P...Shots` switches explained in
`gradle/loader.gradle`.

**A session you control.** Start the long-running commands in the background and keep their process ids:

```sh
scripts/build.sh --loader fabric && ./gradlew :fabric:clientDriveLaunch
export TRUNKLINE_ACCEPT_EULA=true
python3 scripts/client-test/session.py server          # background; throwaway world, loopback only
python3 scripts/client-test/session.py client Ann      # background; a second one, Ben, for two players
python3 scripts/client-test/session.py rcon 'gamemode creative Ann'
python3 scripts/client-test/session.py do Ann 'state; shot first'
python3 scripts/client-test/session.py stop
```

The commands for `do` are the `case` lines of `common/src/clientshots/java/dev/trunkline/shots/InputDriver.java`. After each action
ask for the state or a picture, and open the picture: a command which gave no error may have hit nothing.

End with `session.py stop`, close the clients you started, and delete the session's folder below `.work/`.
What this cannot show: sound, and how two people find it. Say so in your report.

# Verifying without a person

How each part of the project is checked by a program, what stands in for the outside world, and what still needs a person.
The tests themselves are described in [TESTING.md](TESTING.md).

## One command

```sh
scripts/doctor.py                # is this machine ready?
scripts/verify.py --changed      # what your changes can break
scripts/verify.py                # quick set: minutes, no game
scripts/verify.py --full         # everything: about an hour, both loaders
```

Targets which do not share files run side by side. A failure is printed as test, message, place in our code (`at`) and the
command which repeats it (`again`). The same is in `reports/verify/summary.json`, with whole logs beside it. Exit status: 0 passed,
1 failed, 2 wrong use, 3 something could not run, which is not a pass. Run one from two terminals of the same checkout and they
disturb each other; in two worktrees they do not (game servers wait for each other).

## Which target proves what

| Part | Fast check | Whole check | What is proved |
|---|---|---|---|
| Network engine | `core --tests '*NameTest'` | `core` | Routing, streams, names, phones, limits, on simulated networks with loss; random changes compared with a full rebuild |
| Lua global | `luabridge --tests ...` | `luabridge` | Arguments, errors, limits of what programs may call |
| Lua libraries and programs | `lua --tests '*PureLuaTest'` | `lua` | On real CC computers, one or many on one network, disk and restarts included; the tutorials' own code |
| Blocks, rights, saves, packets | `fabric --tests lockergametests` | `fabric`, `neoforge` | In a running Minecraft server, with several (simulated) players; then the same without the voice mod in CI |
| Assets, recipes, settings, API shape | `common --tests ...` | `common` | Nothing missing or unnamed; the boundaries between the modules |
| Both loaders alike | | `parity` | Same content in both jars, same tests run on both |
| Player journeys | `e2e --loader fabric --tests slice` | `e2e` | The built jar in a production server: network, domain, website, mail, phones, shop and bank examples, rack, devices; a restart, and what is left after it |
| Screens: logic | `fabric --tests screengametests` | | What each player sees and may do |
| Screens: looks | | `screens` (opens a window) | Clicks and typing in a real client at several window sizes, pictures |
| Website, wiki | `web --tests NAME` | `web` | Every page in Chromium at phone width, no fault in the console, no broken picture, nothing wider than the screen, search, download buttons |
| Documentation server | `mcp` | `web` | Its tools, then a real client over HTTP |
| Scripts, generated docs | `scripts`, `docs` | | The generators; dead links; that generated files are current |

Longer trials, run when their subject changes: `scripts/robustness/` (kills, damaged saves), `scripts/load/`, `scripts/perf/`,
`scripts/verify_release.py` (a release as a stranger gets it).

## Environment

- **Services.** `scripts/services.py` builds and starts the website, the wiki and the documentation server in Cloudflare's own
  runtime on free ports, waits until each answers, and stops them. `run -- COMMAND` does all of it around a command.
- **Game servers** are installed from scratch below `.work/`, bound to loopback, with random ports and a random password, and
  are stopped and checked for errors in their log.
- **Databases.** There is none. The state is a Minecraft world: tests make their own, and stale ones are deleted first.
- **Worktrees.** `scripts/worktree.sh add NAME` makes one which compiles in seconds: Gradle's remapped Minecraft and the npm packages
  are cloned from this checkout. `remove NAME` deletes it with its output, unless it holds uncommitted work.
- **Seeds.** Core simulations get their time in ticks and their chance from a fixed seed. GameTests build their own blocks.
  `/trunkline demo` in test runs builds a whole town in one command.
- **Stand-ins.** The voice mod's API (automated tests), chests and phones in Lua suites ([TESTING.md](TESTING.md)), players without a
  client, and the hosts of the website: the browser tests send `trunklinemc.us` to the local services and refuse every
  other address. Pastebin's upload is tested with pretend answers.
- **Health.** `scripts/services.py status` as JSON; `scripts/doctor.py` for the machine.

## Needs a person

| What | Why a program cannot |
|---|---|
| Accepting the Minecraft EULA | A legal agreement of the owner with Mojang. Recorded in [STATUS.md](STATUS.md); without it `neoforge` and `e2e` say "not run" |
| Pushing, tagging, releasing | Public and not to be undone; the owner decides when |
| CurseForge upload and its review | The owner's account, and moderators there; no key is stored here |
| Pastebin upload (`scripts/pastebin.py upload`) | Asks for the owner's key and password |
| Deploying the sites | The owner's Cloudflare sign-in, and it changes the live site. All before that step is tested with `--build` |
| Mail to the contact address | Cloudflare and mail accounts; whether a mail arrives shows only in the mailbox |
| A voice call by ear | Tests prove who may hear whom, not whether it sounds right or is in time. No microphone is opened by tests |
| Two people playing together | Two driven clients work ([session.py](../scripts/client-test/session.py)), but not misunderstanding, impatience or a real connection |
| Whether it looks good, is fun, is clear | Judgement. Pictures are made for you; the owner decides on art |
| Windows, Linux with a screen, Intel Macs | No such machine here. CI runs the server side on Linux |
| Safari, Firefox, real phones | Only Chromium is installed |
| Hours of load on a real server | Possible with `scripts/load/`, but it occupies the machine: ask first |
| The list "In game" in [TESTING.md](TESTING.md) | Other mods (claims, wrenches), creative handling, crashes at chosen moments |
| Adding a block, removing a feature, changing prices of recipes | Decisions about the game, not facts |

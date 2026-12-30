# How the views and screens are taken

`python3 scripts/wiki_pictures.py` takes every picture listed in `wiki/pictures.json`. Items need nothing more.
The `*.txt` files here take the `scene` and `screen` pictures: each builds something in an empty flat world and
takes one or more of them. A file is run as a whole and every picture it takes is kept, so `--id` runs the files
which take a named picture. A new picture goes into the file which already builds what it needs, or a new file.
Do not register the same domain name in two files: they share one world. One command per line; lines starting with `#` are comments. Positions are blocks from a fresh origin on the ground:
x is east, y is up (0 stands on the grass), z is south. The player starts at the origin, creative and flying.

| Command | Does |
|---|---|
| `wiki place X Y Z trunkline:router[facing=north]` | puts a block down, owned by the player (use this for Trunkline blocks) |
| `wiki cmd setblock ~1 ~ ~3 minecraft:chest` | any server command; `~` is relative to the origin |
| `wiki cmd item replace entity @p weapon.mainhand with trunkline:cellphone` | puts an item in the hand |
| `wiki camera X Y Z TX TY TZ` | stands the player with feet at X Y Z, looking at TX TY TZ (decimals allowed) |
| `wiki use X Y Z [north]` | right-clicks that face of a block |
| `install 100 mail members` | copies those folders of `examples/` to `/pkg/` of computer 100 before the file runs; give the computer its id with `...[facing=south]{ComputerId:100}` |
| `put 100 town/site/index.html /www/index.html` | copies a file of wiki/shots onto that computer |
| `town` | builds the town of `town/build_town.py` around the origin |
| `photo site-ID` | the website's picture: the whole view at 1920x1080 (the game's screenshot key), kept as scene ID |
| `wiki useitem` | uses the item in the hand |
| `wait 40` | waits 40 ticks (2 seconds) |
| `screen` | lists the widgets of the open screen, into the log |
| `clickw 0 Label` | clicks the first widget with that label |
| `click X Y`, `type text`, `press escape`, `scroll -1` | mouse and keys, in GUI units |
| `scale 3`, `size 1280 720` | GUI scale and window size, if a screen needs others |
| `wiki shot scene ID` | the picture: the whole view, at most 1280 wide, without the HUD |
| `wiki shot screen ID` | the picture: the open screen, cut to its panel; add `full` or `X Y W H` for another cut |

A picture is only taken where a file has its `wiki shot` line. Screen click positions assume GUI scale 3. Far things must be within a few chunks of the origin.

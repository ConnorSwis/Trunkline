# Trunkline demo world

`scripts/release.py` makes one demonstration world for each loader, `trunkline-demo-world-fabric.zip` and
`trunkline-demo-world-neoforge.zip`, from nothing: it starts a throwaway production server on a flat world, runs
`/trunkline demo build` at the place given in `world.json`, waits until every demonstration computer is ready,
saves, stops the server and turns cheats on in `level.dat`.

To play it, install the modpack of your loader from the same release (`Trunkline-<version>-fabric.mrpack` or
`Trunkline-<version>-neoforge.mrpack`), unzip the world of the same loader into that instance's `saves` folder and
open "Trunkline Demo" in singleplayer. You start in creative mode beside the demonstration, looking at it. The
computers are saved switched on and start when the world loads. `/trunkline demo status` reports on them, and the
signs give the router passwords, which are random and only protect this demonstration.

Moving a world from one loader to the other is not supported. The world holds no player data.

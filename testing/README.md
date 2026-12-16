# Testing

The rig starts a real Paper server with the plugin on it and plays scripted clients against it. A client logs in over a socket and sends the moves a game would send or the moves a cheat would send. The rig then asks the server where it holds the player and counts how often the client was set back. Nothing here ships. The jar is built from `src/main` alone.

| Path | What it holds |
| --- | --- |
| `rig.gradle` | The gradle tasks. `build.gradle.kts` applies it. |
| `src/java` | The rig and its cases. |
| `src/resources` | The `plugin.yml` of the rig. |

## Running it

```
./gradlew rig                               every case
./gradlew rig -Prig.filter=lunge            every case whose name holds the word
./gradlew rig -Prig.filter="flight,climb"   every case whose name holds one of the words
./gradlew rig -Prig.name=mine               name the result folder
./gradlew rig -Prig.port=25600              the port the test server listens on
```

A run takes about a minute. The server is the one the plugin is built against and needs no download of its own. It runs in `build/rig-server` in offline mode on `127.0.0.1` with a fresh flat world and the settings the plugin ships. Starting it accepts the [Minecraft EULA](https://aka.ms/MinecraftEULA).

Results land in a folder under `build/rig`. It is named after the moment the run began unless you name it. The file `build/rig/latest.txt` holds the path of the last one.

| File | What it holds |
| --- | --- |
| `summary.txt` | What passed and what failed with what each case saw. |
| `results.jsonl` | One line a case. |

The log of the server is `build/rig-server/logs/latest.log`. A server that crashed leaves no summary and the run fails for that alone.

## The cases

Every case gets a client and a strip of ground of its own and they all play at once.

| Kind | What it proves |
| --- | --- |
| Honest moves | A walk and a sprint and a sprint with jumps and with Speed II. A fall. A shove from the server. A spear with Lunge III used on the ground and in the air and whilst falling. Four lunges in a row with wings opened on the last. A glide on wings with a rocket. A long dive on wings that ends up faster than the config lets wings go. A boat on blue ice. A ride at the pace of a fast horse. Plain moves after a teleport. A sprint that goes on after one setback. None may draw a setback and the client and the server must end up agreed. |
| Cheats that are put up with | Flight at creative speed and at sprint speed. A climb at 1.7 times creative speed. A run at twice a sprint. Wings nearly twice as fast as a rocket. A ride at twice the pace of a fast horse. A walk in a game that runs at twice its pace. Flight low over the ground and along it. A descent off a ledge with sneak held. Flight whose moves arrive a second late and all at once. Creative mode at any speed. No setback either. |
| Cheats that are stopped | A step through iron bars with sneak held. Flight and a climb far past the speeds the config allows. Flight that answers each setback from eight blocks further on. A climb that claims to stand on ground. A run at five times a sprint. Wings at three times a rocket. A boat on blue ice at twice its speed. A ride at five times the pace of a fast horse. Flight and a hover under flight enforcement. Both must end on the ground. A sprint in a game that runs at four times its pace. Each must be set back and the server may let it no further than the config allows. A rider must keep its seat. |
| Bad positions | A move of a hundred blocks in one packet. A move to outside the world or to no number at all. A far move sent in the moment a teleport is taken. The server must not move the player and must stay up and plain moves must work again afterwards. A second position in one tick must be left out and the client must not be kicked for it. |

## Writing a case

A case is one method in `Cases` that gets a `Run` and reads like the thing it proves.

```java
private static void sprint(Run run) {
    sprinting(run);
    Vec3 start = run.bot().position();
    run.ticks(RUN_TICKS, () -> run.mover().walk(true, false));
    run.note("A sprint went %.1f blocks", run.bot().position().x - start.x);
    run.expectNoSetback();
    run.expectAgreement();
}
```

- `run.mover()` moves the client one tick and sends where it ended up. `walk` is the game's own movement on flat ground and carries a jump and a fall and whatever speed the server sent. `glide` is the same for wings. `fly` takes any step at all and is how a cheat moves. `ride` steers a boat once `run.board` has seated the player in one.
- `run.bot()` is the client. It answers teleports and pings by itself the way a game does. `sendPositionAt` sends a position the client does not hold.
- `run.stage()` is the server's side. It hands out items and effects and teleports and tells where the server holds the player.
- `run.ticks` keeps the pace of a game. `run.until` plays ticks until something holds and fails with what it waited for.
- `run.expect` fails the case with what was seen. `run.note` adds a measured value to the result.
- `run.place` teleports the player and counts setbacks from then on.

Prove a new case both ways. Take the fix out and the case must fail. Put it back and it must pass.

## What the rig cannot see

- A real game. The honest moves are the game's movement code written out again for flat ground. A new version that changes that code needs the change made in `Mover` as well.
- Water and ladders. No case swims or climbs yet.
- Real vehicles. A boat goes where the case steers it and stands in for every mount.
- Ping. The clients sit on the same machine as the server.

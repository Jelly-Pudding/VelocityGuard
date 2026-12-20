# VelocityGuard Plugin
**VelocityGuard** is a lenient anti-cheat plugin for Minecraft Paper 26.4.1. It keeps players from travelling too fast and nothing more. Players can still fly and use speed cheats as long as they stay below a few speed limits you set. The limits as they ship stop nothing a vanilla player can do. Although it was custom built for [minecraftoffline.net](https://www.minecraftoffline.net), any server can use it. A developer API is also provided for other plugins to enforce flight checks on specific players on demand (e.g. within a no-fly zone).

## Features
- **Straightforward Settings**: Six speed limits in blocks per second. One each for going on foot and flying and climbing and gliding and riding and riding on ice.
- **Vanilla Movement Is Left Alone**: Minecraft's own movement equations are run for every packet on foot. A player who legitimately goes faster than a limit (ice and potions and knockback and dives) is not stopped.
- **Ping-Independent Timer Check**: Each movement packet represents one game tick (50 ms). VelocityGuard accumulates that claimed time and compares it against real time anchored to a server clock the client cannot speed up. A packet that is ahead of real time is ignored and a sped up game is held to the same speed limits as everyone else.
- **Transaction-Based Timing**: A ping/pong (transaction) packet is sent to each player every tick; the forced echo gives a server-anchored clock used to keep timing honest under network jitter.
- **Direct Detection**: Detects cheating at the packet level on the Netty thread before the server processes the move.
- **Violation Buffer**: Excess displacement accumulates in a buffer that decays on clean packets so a single lag spike should not trigger a false positive.
- **Setback Enforcement**: On a confirmed violation the player is returned to the position the server holds for them. A setback never goes to a position the client claimed and the position a client sends back with a teleport is not taken either. A rider keeps the seat and the boat or mount is put back instead.
- **Adaptive Exemptions**: Handles knockback, spear lunges, explosion launches (wind charges, wind burst maces, TNT), velocity set by other plugins, riptide, geysers, elytra landing, potions, boats, horses, swimming, levitation, and happy ghasts automatically.
- **Tolerated Cheats**: Flight and speed cheats below the limits are left alone. Anything faster is stopped. Set `flying` and `climbing` to 0 to stop all flight.
- **No Kick For Extra Positions**: The server kicks a modified client that sends two positions in one tick. The second one is left out instead and the player stays on.
- **One Judge Of Speed**: The server has a speed check of its own that counts blocks per server tick. Moves that pile up behind a stall trip it and the player is thrown back. A move VelocityGuard has passed is not judged a second time.
- **Developer API**: Lets other plugins enforce no-fly zones on specific players on demand.

## Installation
1. Download the latest release [here](https://github.com/Jelly-Pudding/velocityguard/releases/latest).
2. Place the `.jar` file in your Minecraft server's `plugins` folder.
3. Restart your server.

## Configuration
In `config.yml`:
```yaml
# VelocityGuard keeps players from travelling too fast. It is lenient on purpose.
# A cheat is put up with for as long as it stays below the speeds here. A player who
# keeps going faster is set back. The speeds as they ship stop nothing vanilla can do.

# Speeds are in blocks per second.
max-speed:
  # Walking and sprinting with the feet on the ground. A vanilla sprint with jumps is about 7.
  # Ice and potions and knockback take a vanilla player past this and are still allowed.
  on-foot: 12

  # Anything off the ground without wings. Creative flight is about 11 and about 22 at a sprint.
  flying: 22

  # Climbing straight up through the air. Creative flight climbs at 7.5.
  # Set this and flying to 0 to stop all flight.
  climbing: 15

  # Gliding on wings. Rockets reach about 34. A dive may go faster for a moment and is allowed to.
  gliding: 105

  # Riding or steering anything. The fastest horse reaches about 14.
  riding: 40

  # A boat on ice. Blue ice reaches about 73.
  riding-on-ice: 80

# Leaves out moves that a sped up game sends ahead of real time. Such a game is then held to the speeds above.
timer-check: true

# The server kicks a modified game that sends two positions in one tick.
# This leaves the second one out and the player is not kicked.
drop-extra-moves: true

# Logs every decision. Only for testing.
debug: false
```

A `config.yml` from a version before 3.9 has a different layout. It is moved to `config-old.yml` on the first start and a new one with the defaults takes its place.

## How It Works
1. The plugin intercepts `ServerboundMovePlayerPacket` on the Netty thread before the server processes it. Each position-changing packet is treated as exactly one game tick.
2. A transaction (ping) packet is sent to each player every server tick; the client must echo it back immediately, giving a server-anchored clock the client cannot speed up. Each movement packet adds 50 ms to a running balance. A packet that would put the balance ahead of real time comes from a client that sends more than 20 a second and is ignored. The next packet that is on time carries its distance and is checked like any other.
3. Minecraft's ground/air movement equations are run for the tick, applying block friction (normal, ice, blue ice, slime), air drag, sprint/jump boost, water drag, and Speed/Slowness potion modifiers. The result is the most a vanilla player could move in that single tick. The player is allowed the larger of that and the configured limit for how they are moving. Only a player who stands on a block and reports it is held to `on-foot`. Everything else off the ground is held to `flying` and that takes in low flight. A glide only goes past `gliding` on speed it built up by diving. Anything a player rides or steers is held to `riding` or `riding-on-ice` alone.
4. The player's Y velocity is simulated under gravity (`vy = (vy − 0.08) × 0.98` per tick), predicting the maximum upward displacement from the last known velocity. A climb counts as excess once it is beyond both that prediction and `climbing`.
5. Any excess accumulates in a per-player violation buffer that decays on clean packets. When the buffer is full the offending packet is dropped and the player is set back to where the server holds them. Tracking resumes from there once the client has confirmed the teleport. A rider is not teleported. The boat or mount is put back the way vanilla does it and the rider stays on.

## Commands
- `/velocityguard reload`: Reloads the plugin configuration (requires the `velocityguard.admin` permission).

## Permissions
`velocityguard.admin`: Allows reloading the plugin configuration (default: op).

## Developer API

**Setup** - add to your `plugin.yml`:
```yaml
softdepend: [VelocityGuard]
```
Add the VelocityGuard jar to your compile classpath, then get the API instance:
```java
import com.jellypudding.velocityGuard.VelocityGuard;
import com.jellypudding.velocityGuard.api.VelocityGuardAPI;

VelocityGuard vg = (VelocityGuard) Bukkit.getPluginManager().getPlugin("VelocityGuard");
if (vg == null) return;
VelocityGuardAPI api = vg.getAPI();
```

**Methods:**
```java
// Enable flight enforcement for a player (e.g. on zone entry).
// Defaults: ground on violation, strict sensitivity (~1 s),
// and a periodic check every ~0.5 s for players who fly up and go stationary.
api.enableFlightEnforcement(player);

// Control what happens on violation:
//   true  = teleport to the ground below the player (default)
//   false = standard VelocityGuard setback behaviour
api.enableFlightEnforcement(player, false);

// Also control sensitivity via air-tick threshold.
// One tick ≈ 50 ms at 20 TPS. A normal jump lands by ~tick 15,
// so values below 15 risk false positives. Named constants are provided:
//   STRICT_AIR_TICK_THRESHOLD  = 20  (~1 s, recommended for zones)
//   DEFAULT_AIR_TICK_THRESHOLD = 40  (~2 s, matches the global config default)
api.enableFlightEnforcement(player, true, VelocityGuardAPI.STRICT_AIR_TICK_THRESHOLD);

// fourth parameter disables the stationary check if unwanted.
// (groundOnViolation, airTickThreshold, groundWhenStationary)
api.enableFlightEnforcement(player, true, VelocityGuardAPI.STRICT_AIR_TICK_THRESHOLD, false);

// Remove enforcement (e.g. on zone exit).
api.disableFlightEnforcement(player);

// Query whether enforcement is currently active for a player.
api.isFlightEnforcementActive(player);
```

A `PlayerGroundedEvent` is fired each time a player is put on the ground this way.

Player data is cleaned up automatically on disconnect, so you only need to call `disableFlightEnforcement` on zone exit, not on quit.

## Testing
`./gradlew rig` starts a Paper server with the plugin on it and plays scripted clients against it. See [testing/README.md](https://github.com/Jelly-Pudding/VelocityGuard/blob/main/testing/README.md).

## Support Me
[![ko-fi](https://ko-fi.com/img/githubbutton_sm.svg)](https://ko-fi.com/K3K715TC1R)

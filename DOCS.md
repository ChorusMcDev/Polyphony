# Using Polyphony

## Files

| File | What for |
|---|---|
| `config/polyphony-server.yml` | Settings for the whole server |
| `config/polyphony-worlds.yml` | Defaults for every world |
| `<world folder>/polyphony-patch.yml` | Settings for one dimension, wins over the defaults |
| `config/paper-global.yml`, `config/paper-world-defaults.yml`, `bukkit.yml`, `spigot.yml` | As on Paper |

Coming from Canvas? `canvas-server.yml`, `canvas-worlds.yml` and `canvas-patch.yml` are renamed on the first start and keep their settings.

## Commands

| Command | What for |
|---|---|
| `/polyphony` | Main command, `/polyphony help` lists everything. `/canvas` works too |
| `/polyphony reload` | Reads the Polyphony settings again |
| `/tps` | TPS of the slowest region, yours and all others, load and pauses. `/tps all`, `/tps region` and `/tps pauses` say more |
| `/regiontps` | All regions in detail |
| `/mspt` | Tick times of the slowest region and yours |
| `/plugins` | As on Paper, with a `~` before plugins that run through the compatibility layer |
| `/polyphony status` | Whether the compatibility layer is on, and who uses it |
| `/polyphony pauses` | What made regions wait in the last minute, and which plugin |
| `/polyphony plugin <name>` | How a plugin runs and how long regions waited for it |
| `/restart` | As on Paper |
| `/version` | Polyphony version and the Canvas state it is based on. Add this to every bug report |

Permissions are named `polyphony.command.<name>`.

## Compatibility mode

A plugin with `folia-supported: true` in its `plugin.yml` runs as on Folia: in parallel, with all of Folia's rules.
Every other plugin runs in compatibility mode. The log says so at startup:

```
Polyphony: Essentials v2.22.1 is not marked folia-supported, running it in compatibility mode
```

This is not an error. It means:

- Its code never runs at the same time as other plugins in compatibility mode, so it can work as if there were one main thread.
- Events that stay inside one region do not hold up the other regions. When a plugin needs more, for example in a timer or for a player far away, only the regions it touches pause. All of them pause only for calls about the whole world.
- Calls that Folia removed work again, such as `BukkitScheduler`, `teleport`, scoreboards and `unloadWorld`.
- Calls from the plugin's own background threads behave mostly as on Paper.

**What it costs:** in a test with 100 spread-out players and typical plugins, regions waited about 3% of the time. A plugin that does slow work in a timer holds up everyone, as on Paper.

To turn it off and refuse such plugins, set `enabled: false` under `compatibility` in `config/polyphony-server.yml` and restart.

### For plugin developers

If your plugin supports Folia, mark it with `folia-supported: true`. It then skips compatibility mode completely.

### Start flags

| Flag | What for |
|---|---|
| `--add-modules=jdk.incubator.vector` | Faster math for some operations, recommended |
| `-Dpolyphony.pauseStats=true` | Writes to `pauses.tsv` what made the regions pause and for how long |
| `-Dpolyphony.ownRegionEvents=false` | Pauses all regions for every event. Slower, only for finding bugs |

The `-D` flags and `--add-modules` go before `-jar`.

### Memory

Give a server for 100 players at least 10 GB. With Java's default settings the whole server can stop for about a second now and then, because Java cleans up its memory too late. Paper has the same defaults. Use one of these instead:

- **Players mostly spread out:** `-Xms10G -Xmx10G -XX:+UseZGC`. Shortest stops.
- **Players often in one place:** `-Xms10G -Xmx10G` and the [flags recommended for Paper](https://docs.papermc.io/paper/aikars-flags/).

Measured once each with 100 simulated players and 10 GB:

| | Default | Flags for Paper | ZGC |
|---|---:|---:|---:|
| Longest tick, spread out | 1,040 ms | 121 ms | 38 ms |
| Longest tick, one crowd | 228 ms | 215 ms | 164 ms |
| TPS, one crowd | 10.9 | 11.1 | 9.9 |

## Known limits

- **One crowded place** is one region and uses one thread. More cores do not help there.
- **Timers:** when one region is slow, plugin timers keep their normal speed. After a freeze, Paper makes up the missed ticks quickly, Polyphony skips them.
- **Unusual plugins can fail:** those that call server internals directly, load code with their own class loader or build method handles in unusual ways.
- **OpenJ9 (IBM Semeru):** use a normal Java 25 instead, such as Eclipse Temurin. OpenJ9 25.0.5 fails while unpacking the server on the first start, with "block overrun". Paper's jar fails the same way.
- **Stability over days** and larger groups of real players are not tested yet.

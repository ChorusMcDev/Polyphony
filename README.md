# Polyphony

A Minecraft server based on [Canvas](https://github.com/CraftCanvasMC/Canvas) (a fork of Folia) that also runs plugins written for Paper.
Regions tick in parallel, and a compatibility layer runs plugins without Folia support the way they expect it.

**Status: in testing, not production ready.** Do not use it on a live server without a backup.

- Minecraft 26.3, Java 25
- Plugins with Folia support run as on Folia. All others run in compatibility mode, which can be turned off with `compatibility.enabled` in `config/polyphony-server.yml`.
- Main command: `/polyphony`

## Comparison

As of December 24, 2026. The columns for the other projects come from their own documentation and source code, not from tests. We have only run Paper and Polyphony side by side, so there are no speed numbers for the others here.

### Overview

| | Paper | Folia | Canvas | ShreddedPaper | **Polyphony** |
|---|---|---|---|---|---|
| Based on | Spigot | Paper | Folia, takes updates directly from Paper | Purpur | Canvas |
| Newest Minecraft version in the source | 26.4.1 (beta) | 26.3 | 26.3 (26.4 in development) | 26.3 | 26.3 |
| Maturity | The standard, very widely used | Released, for servers set up for it | Released, for servers already on Folia | Calls itself a public beta | **In testing, not production ready** |
| Meant for | Almost every server | Many players spread far apart | Folia servers that want more fixes and options | Paper servers that need more threads | Paper servers that want regions and keep their plugins |

### How the world ticks

| | Paper | Folia | Canvas | ShreddedPaper | **Polyphony** |
|---|---|---|---|---|---|
| Threads for game logic | One main thread | One per region at a time, regions in parallel | Like Folia | Several, per group of chunks | Like Folia |
| How the world is split | Not at all | Regions form around loaded chunks, merge and split | Like Folia | Fixed squares, 8x8 chunks by default. Neighbours are locked while one ticks | Like Folia |
| Players spread out | Share one thread | **Scales with cores** | **Scales with cores** | **Scales with cores** | **Scales with cores** |
| Everyone in one place | One thread | One region, so one thread | One region, so one thread | Can still be split if the crowd covers enough squares | One region, so one thread |
| A slow area slows down | The whole server | Only its region | Only its region | The tick, which waits for all chunks | Its region. Plugins in compatibility mode can make others wait |

### Plugins

| | Paper | Folia | Canvas | ShreddedPaper | **Polyphony** |
|---|---|---|---|---|---|
| Plugins without `folia-supported: true` | ✅ Normal | ❌ Not loaded | ❌ Not loaded | ⚠️ Run, "not guaranteed" to work | ✅ Run in compatibility mode |
| How they are kept safe | One thread | – | – | A lock per plugin and its dependencies | All regions pause when needed. Events inside one region do not pause the others |
| Plugins with Folia support | ✅ | ✅ | ✅ | ✅ Most. Folia checks by class name fail | ✅ Parallel, without compatibility mode |
| `BukkitScheduler` | ✅ | ❌ | ❌ | ✅ With its plugin locks | ✅ |
| `Entity#teleport` | ✅ | ❌ `teleportAsync` only | ❌ `teleportAsync` only | ✅ Paper's | ✅ |
| Scoreboard API | ✅ | ❌ | ⚠️ Only on the right thread | ✅ Paper's | ✅ |
| `unloadWorld` | ✅ | ❌ | ❌ Has its own `unloadWorldAsync` | ✅ Paper's | ✅ |
| Paper API calls from a plugin's own thread | Many are refused | Refused if the thread does not own the region | Refused if the thread does not own the region | Not checked by us | Mostly as on Paper, see the numbers below |

### Extras

| | Paper | Folia | Canvas | ShreddedPaper | **Polyphony** |
|---|---|---|---|---|---|
| Purpur gameplay options | ❌ | ❌ | ⚠️ A few | ✅ | ⚠️ The ones from Canvas |
| Fixes for vanilla bugs | Paper's | Paper's | Paper's and 16 optional ones | Paper's and Purpur's | Same as Canvas |
| Profiling single regions | – | Own profiler | spark | Not documented | spark, from Canvas |
| License | GPL-3.0, parts MIT | GPL-3.0 | GPL-3.0 | GPL-3.0 | GPL-3.0 |

### Measured: Polyphony against Paper

Same machine (i7-11800H), same world, same set of typical plugins, 100 simulated players:

| | Paper 26.3 build 278 | **Polyphony** |
|---|---:|---:|
| Players spread out | 5.7 and 5.9 TPS | **19.2 and 19.1 TPS** |
| Players crowded together | 5.7 TPS | **8.35 TPS** (one run) |

| Paper's public API methods (13,451, all tested) that behave the same | Main thread | Background threads |
|---|---:|---:|
| Everything counted | 99.62% | 98.17% |
| Without expected differences, such as the server's name or random results | 99.81% | 99.19% |

- The second row also leaves out calls from background threads that work here but not on Paper, and values that differ only because a tick passed during the call.
- We also ran 195 popular plugins on both servers. As many started on Polyphony as on Paper. 160 of 9,295 test steps gave a different result, and we have not reviewed those yet.
- These numbers come from builds shortly before the current one.
- Plugins that reach deep into server internals or load code in unusual ways can still fail.

### Which one should you use?

- **Paper** for almost everyone, and always when stability matters most.
- **Folia or Canvas** when players are spread out and every plugin supports Folia.
- **ShreddedPaper** when you want Purpur features and several threads, and can live with a beta.
- **Polyphony** when players are spread out and you need plugins without Folia support. Not on a live server yet.

## Build

```bash
./gradlew applyAllPatches
./gradlew :canvas-server:createPaperclipJar
```

The jar is written to `canvas-server/build/libs`. It holds only patches and downloads the original server from Mojang on its first start.

## Credits and license

Built on the work of Canvas, Folia, Paper, Spigot and CraftBukkit. Licensed under the [GPL-3.0](LICENSE), like Canvas.
Please do not ask the Canvas or Paper teams for support with Polyphony.

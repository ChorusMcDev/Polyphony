# Changelog

## 0.1.3

> **Beta, not production ready.** Try it on a test server with a copy of your world, and keep backups. Do not use it on a live server yet.

- Runs on Minecraft 26.4.1. This version is still a beta, on Paper too. A world opened with it can not go back to 26.3, and plugins that use server internals need a version for 26.4.1.
- The spark profiler is gone, as in Canvas for 26.4.1. Canvas' own profiler replaces it.
- When a player is kicked because of a keepalive timeout, a second line in the log says where it got stuck: on the server, on the way to the client, or at the client.
- When a start fails, for example because the port is in use, the server exits like Paper does. Before, the process stayed and a panel did not start it again.
- After a crash, force loaded chunks, the world border, raids and data that plugins keep in a world are as they were at the last save. Before, only a clean stop saved them. Without a plugin in compatibility mode this covers only force loaded chunks.
- `/save-all flush` writes to disk once at the end instead of once per region, no longer blocks the server while it waits, and only reports success when every region is saved. Two saves at the same time no longer skip regions.

## 0.1.2

> **Beta, not production ready.** Try it on a test server with a copy of your world, and keep backups. Do not use it on a live server yet.

- Plugins that support Folia but need one that does not now run in compatibility mode together with it. WorldGuard did not start with FastAsyncWorldEdit, so regions were not protected.

## 0.1.1

> **Beta, not production ready.** Try it on a test server with a copy of your world, and keep backups. Do not use it on a live server yet.

- Shapeless recipes work like on Paper again. Recipes whose ingredients overlap could fail depending on where the items lay.
- Plugins that delete their downloaded libraries after loading them, such as AxGraves, AxTrade and AxVaults, no longer fail to load.
- The server no longer crashes when a plugin removes an entity through server internals, such as Disasterpiece.
- The server no longer hangs when a plugin on the main thread loads a chunk while chunks in other regions are being finished. Random teleport plugins such as EzRTP could trigger it.
- The server no longer hangs while stopping with squaremap or Pl3xMap. A plugin that waits on the main thread is woken up again.
- BKCommonLib, which TrainCarts and others need, can register all entity types.
- A task that a plugin hands to the server and that fails no longer stops the whole server. It is logged, as on Paper.
- Functions of data packs work, including `load`, `tick` and `/schedule`. They run while a plugin without Folia support is loaded.
- Plugins such as PlayerCulling that show an entity again through server internals no longer crash the server.
- Chunks and teleports that a plugin asks for in the background call back on the main thread, as JustRTP expects.
- The constructor of a plugin runs on the main thread, which No Flight In PVP needs to load.
- Plugins in compatibility mode see the server name "Paper". Some, such as vzBackpack and NoLag, refuse to run on servers they do not know.
- OptimizationUtils and other plugins that take the list of ticking entities out of a world find it.
- When a tick hangs, the log now also says which chunk it waits for and what the other stuck ticks are doing.
- `/tps all` no longer shows empty headings when no chunks are loaded.
- `/version` tells you whether there is a newer Polyphony release.
- Updated to the newest Canvas for 26.3, with its Paper updates. The locator bar no longer shows players who left the world.
- Checked again against Paper: about 99.9% of the 13,451 public API methods behave the same on the main thread and on background threads, without expected differences. Paper compared with itself gets about the same.
- Tested with about 1,500 popular plugins next to Paper. Every plugin that starts on Paper also starts here.
- New, off by default: `lag-relief` in the world settings. A region that cannot keep up lowers its view and simulation distance, spawns fewer mobs or updates far mobs less often, until it is calm again. Mobs that plugins spawned are left alone. With 100 players in one overloaded region, the TPS went from 12 to 20 in our test. [Recommended](https://github.com/ChorusMcDev/Polyphony/blob/main/DOCS.md#recommended-lag-relief) if many players gather in one place.

## 0.1.0

First public version, for Minecraft 26.3 and Java 25.

> **In testing, not production ready.** Try it with a copy of your world, not on a live server.

**What it does**
- Based on Canvas, a fork of Folia: parts of the world that are far apart tick at the same time on different threads.
- Plugins without Folia support run in compatibility mode, without changes to the plugin. Only the regions a plugin touches pause.
- `/polyphony`, a `/tps` that shows every region, and a mark in `/plugins` for plugins in compatibility mode.

**Speed**
- Mobs, the locator bar, biome lookups and world generation take less work than in Canvas, with the same results.

**Fixed compared to Paper**
- Players on a slow connection are no longer kicked with "Timed out" while they join.

**Checked against Paper**
- All 13,451 public API methods: 99.8% behave the same on the main thread and 99.5% on background threads, without expected differences.
- Players with 1.8.8, 1.12.2 and 1.21.4 through ViaVersion, ViaBackwards and ViaRewind.
- FastAsyncWorldEdit: copy, cut, paste, move, stack and undo with chests, signs, spawners and hoppers.

**Known limits**
- One crowded place is one region and uses one thread.
- Not yet tested over several days or with larger groups of real players.
- OpenJ9 (IBM Semeru) cannot unpack the jar. Use a normal Java 25, such as Eclipse Temurin.

**Start it**

```bash
java -Xms4G -Xmx4G --add-modules=jdk.incubator.vector -jar polyphony-26.3-0.1.0.jar nogui
```

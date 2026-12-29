<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset=".github/assets/logo-on-dark.svg">
    <img src=".github/assets/logo-on-light.svg" alt="Polyphony" width="520">
  </picture>
</p>

<p align="center"><b>Your Paper plugins, on a server that uses all your cores.</b></p>

<p align="center">Minecraft 26.4.1 (beta) · Java 25 · GPL-3.0 · made for the Chorus network</p>

<p align="center">
  <a href="https://github.com/ChorusMcDev/Polyphony/releases"><img src="https://img.shields.io/github/v/release/ChorusMcDev/Polyphony?include_prereleases&label=download" alt="Newest release"></a>
  <a href="https://github.com/ChorusMcDev/Polyphony/actions/workflows/release.yml"><img src="https://github.com/ChorusMcDev/Polyphony/actions/workflows/release.yml/badge.svg" alt="Release build"></a>
</p>

> [!WARNING]
> Polyphony is in **beta and not production ready**. Try it on a test server with a copy of your world, and keep backups. Do not use it on a live server yet.

Polyphony is a Minecraft server based on [Canvas](https://github.com/CraftCanvasMC/Canvas), a fork of Folia. Parts of the world that are far apart tick at the same time on different threads.
Normally that means giving up most of your plugins. Polyphony has a compatibility layer that runs plugins made for Paper the way they expect.

- **Fast when players spread out:** 19 TPS with 100 simulated players where Paper had 6. [See the numbers](#measured-polyphony-against-paper)
- **Keeps your plugins:** plugins without Folia support run in compatibility mode, without changes to the plugin
- **Full speed for Folia plugins:** they skip the compatibility layer and run in parallel
- **Tested against Paper:** all 13,451 public API methods are run on both servers and compared
- **Help for crowded places:** optional [lag relief](DOCS.md#recommended-lag-relief) took one overloaded region from 12 to 20 TPS. Off by default, since 0.1.1
- **Old clients:** 1.8.8, 1.12.2 and 1.21.4 tested through ViaVersion, ViaBackwards and ViaRewind

> [!WARNING]
> Minecraft 26.4.1 support is still a beta, on Paper too, and a world opened with it can't go back to 26.3. For 26.3 use the [`mc/26.3`](https://github.com/ChorusMcDev/Polyphony/tree/mc/26.3) branch and its releases, which still get fixes. The numbers below were measured on 26.3. On 26.4.1, 99.55% of the 13,585 API methods behave like on Paper on the main thread and 98.67% on background threads (99.87% and 99.76% without expected differences), and about 20 plugins gave the same results as on Paper.

## Quick start

1. Install Java 25, for example [Eclipse Temurin](https://adoptium.net/temurin/releases/?version=25). OpenJ9 does not work.
2. Download the jar from the [releases](https://github.com/ChorusMcDev/Polyphony/releases). What changed is in the [changelog](CHANGELOG.md).
3. Start it:

```bash
java -Xms4G -Xmx4G --add-modules=jdk.incubator.vector -jar polyphony-26.4.1-0.1.3.jar nogui
```

The first start downloads the original server from Mojang, so it needs internet. Accept the EULA in `eula.txt` and start it again.
Settings, commands and what compatibility mode does are explained in [DOCS.md](DOCS.md).

> [!TIP]
> Do many of your players gather in one place? Turn on [lag relief](DOCS.md#recommended-lag-relief). It is the setting that helps most there.

To check that a jar was built here from this source, use `gh attestation verify polyphony-26.4.1-0.1.3.jar --repo ChorusMcDev/Polyphony`.

## Comparison

As of December 25, 2026. The columns for the other projects come from their own documentation and source code, not from tests. We have only run Paper and Polyphony side by side, so there are no speed numbers for the others here.

### Overview

| | Paper | Folia | Canvas | ShreddedPaper | **Polyphony** |
|---|---|---|---|---|---|
| Based on | Spigot | Paper | Folia, takes updates directly from Paper | Purpur | Canvas |
| Newest Minecraft version in the source | 26.4.1 (beta) | 26.3 | 26.3 (26.4 in development) | 26.3 | 26.4.1 (beta) |
| Maturity | The standard, very widely used | Released, for servers set up for it | Released, for servers already on Folia | Calls itself a public beta | **Beta, not production ready** |
| Meant for | Almost every server | Many players spread far apart | Folia servers that want more fixes and options | Paper servers that need more threads | Paper servers that want regions and keep their plugins |

### How the world ticks

| | Paper | Folia | Canvas | ShreddedPaper | **Polyphony** |
|---|---|---|---|---|---|
| Threads for game logic | One main thread | One per region at a time, regions in parallel | Like Folia | Several, per group of chunks | Like Folia |
| How the world is split | Not at all | Regions form around loaded chunks, merge and split | Like Folia | Fixed squares, 8x8 chunks by default. Neighbours are locked while one ticks | Like Folia |
| Players spread out | Share one thread | **Scales with cores** | **Scales with cores** | **Scales with cores** | **Scales with cores** |
| Everyone in one place | One thread | One region, so one thread | One region, so one thread | Can still be split if the crowd covers enough squares | One region, so one thread. Optional lag relief lowers the work |
| A slow area slows down | The whole server | Only its region | Only its region | The tick, which waits for all chunks | Its region. Plugins in compatibility mode can make others wait |

### Plugins

| | Paper | Folia | Canvas | ShreddedPaper | **Polyphony** |
|---|---|---|---|---|---|
| Plugins without `folia-supported: true` | ✅ Normal | ❌ Not loaded | ❌ Not loaded | ⚠️ Run, "not guaranteed" to work | ✅ Run in compatibility mode |
| How they are kept safe | One thread | – | – | A lock per plugin and its dependencies | Only the regions a plugin touches pause. Calls about the whole world pause all of them |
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
| Profiling single regions | – | Own profiler | spark | Not documented | Canvas' own profiler |
| License | GPL-3.0, parts MIT | GPL-3.0 | GPL-3.0 | GPL-3.0 | GPL-3.0 |

### Measured: Polyphony against Paper

Same machine (i7-11800H), same world, same set of typical plugins, 100 simulated players:

| | Paper 26.3 build 278 | **Polyphony** |
|---|---:|---:|
| Players spread out | 5.7 and 5.9 TPS | **19.2 and 19.1 TPS** |
| Players crowded together | 5.7 TPS | **8.35 TPS** (one run) |

| Paper's public API methods (13,451, all tested) that behave the same | Main thread | Background threads |
|---|---:|---:|
| Everything counted | 99.57% and 99.56% | 98.85% and 98.97% |
| Without expected differences, such as the server's name or random results | 99.91% and 99.94% | 99.79% and 99.90% |
| Paper compared with itself, for scale, also without them | 99.87% | 99.96% |

- Two numbers are two runs. "Expected differences" also covers our extra commands, ids that change on every start, results that are a tick or two apart, and calls from background threads that work here but not on Paper, or do what Paper does on its main thread. Each of them is only left out after a check of its own.
- We also ran about 1,500 popular plugins on both servers, in groups of about eight, with their commands, tab completions and some player actions. More than 1,200 started, and those were the same ones on both servers. The others started on neither, for example because they need another plugin or internet access. 98.5% of 39,487 test steps gave the same result. We looked at what appeared on only one server: apart from the exceptions below, it was random values, order and timing.
- Known exceptions: LagXpert takes Polyphony for Folia and does not show the tick time. OmniAntiCheat's `/stp` command hangs on both servers.
- This is an automatic test, not a promise that every feature of these plugins works.
- Functions of data packs only run while a plugin without Folia support is loaded. Functions that run every tick briefly pause all regions every tick.
- Plugins in compatibility mode see the server name "Paper", because some refuse to run on servers they do not know. Their statistics count the server as Paper.
- The speed was measured on builds from before 0.1.0. On another, faster machine, later changes raised the crowded result from 11.3 and 11.4 to 11.9 and 12.0 TPS.
- The API methods were measured on the code of 0.1.1. For the last build before 0.1.0 it was 99.8% on the main thread and 99.5% on background threads, with a less exact list of expected differences.
- Plugins that reach deep into server internals or load code in unusual ways can still fail.

### Which one should you use?

- **Paper** for almost everyone, and always when stability matters most.
- **Folia or Canvas** when players are spread out and every plugin supports Folia.
- **ShreddedPaper** when you want Purpur features and several threads, and can live with a beta.
- **Polyphony** when players are spread out and you need plugins without Folia support. Not on a live server yet.

## Build

You need Git and Java 25.

```bash
./gradlew applyAllPatches
./gradlew :canvas-server:createPaperclipJar
```

The jar is written to `canvas-server/build/libs`. It holds patches and open source libraries, no Minecraft code.
`scripts/smoke-test.sh <jar>` starts it once and stops it again. Releases are built and tested the same way by [GitHub Actions](.github/workflows/release.yml).

## More

- [DOCS.md](DOCS.md): settings, commands, compatibility mode, known limits
- [CHANGELOG.md](CHANGELOG.md): what changed in each version
- [CONTRIBUTING.md](CONTRIBUTING.md): how to report problems and change the code
- [UPSTREAM.md](UPSTREAM.md): version numbers and how we follow Canvas
- [SECURITY.md](SECURITY.md): how to report exploits

## Credits and license

Polyphony stands on the work of [Canvas](https://github.com/CraftCanvasMC/Canvas), [Folia](https://github.com/PaperMC/Folia), [Paper](https://github.com/PaperMC/Paper), Spigot and CraftBukkit, and of the projects Canvas takes patches from, such as Purpur, Leaf and Lithium.
If you like what it does, consider [supporting the Canvas developers](https://ko-fi.com/dueris).

Licensed under the [GPL-3.0](LICENSE), like Canvas. Please do not ask the Canvas or Paper teams for help with Polyphony.

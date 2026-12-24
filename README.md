# Polyphony

A Minecraft server based on [Canvas](https://github.com/CraftCanvasMC/Canvas) (a fork of Folia) that also runs plugins written for Paper.
Regions tick in parallel, and a compatibility layer runs plugins without Folia support the way they expect it.

**Status: in testing, not production ready.** Do not use it on a live server without a backup.

- Minecraft 26.3, Java 25
- Plugins with Folia support run as on Folia. All others run in compatibility mode, which can be turned off with `compatibility.enabled` in `config/polyphony-server.yml`.
- Main command: `/polyphony`

## Build

```bash
./gradlew applyAllPatches
./gradlew :canvas-server:createPaperclipJar
```

The jar is written to `canvas-server/build/libs`. It holds only patches and downloads the original server from Mojang on its first start.

## Credits and license

Built on the work of Canvas, Folia, Paper, Spigot and CraftBukkit. Licensed under the [GPL-3.0](LICENSE), like Canvas.
Please do not ask the Canvas or Paper teams for support with Polyphony.

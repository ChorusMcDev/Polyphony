# Versions and following Canvas

Polyphony is a fork of [Canvas](https://github.com/CraftCanvasMC/Canvas) (itself a fork of Folia and Paper), GPL-3.0. New Minecraft versions, Paper patches and fixes come from Canvas and are merged when Canvas releases them. We never port a Minecraft version ourselves first.

## Our version number
`MAJOR.MINOR.PATCH` for our own work, always next to the Minecraft version: `Polyphony 0.1.0 (MC 26.3)`, file `polyphony-26.3-0.1.0.jar`, git tag `26.3-0.1.0`.
- PATCH: fixes. MINOR: new features, a new Canvas state. MAJOR: a change server owners have to act on. 0.x until every point on the way to production ready is done.
- `/version` also names the Canvas commit it was built from, so a bug can be placed.
- What plugins read (`Bukkit.getBukkitVersion()` and the like) keeps Paper's format, `26.3.build.N-stable`. Plugins parse it.

## Rules that keep merging easy
- Our own code lives in its own package (`io.canvasmc.canvas.compat`). In files of others only short edits marked `// Compat`.
- Canvas' packages and class names are not renamed. The brand is set in as few places as possible.
- Everything of ours is one feature patch per source tree, on top of Canvas' own.

## Taking in a new Canvas release
1. Fetch Canvas, merge the new state of its branch (or start `polyphony/<mc version>` from the new branch) and apply the patches.
2. Resolve conflicts. New thread checks: compare with Paper and add them to `ThreadChecks`, new removed methods: compare the API with Paper's.
3. Build, then run everything against the Paper build of the same version: the method test (main and background threads), the real plugins, the load test.
4. Release only if the scores are not lower than before.

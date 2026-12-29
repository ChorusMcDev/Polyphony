# Contributing to Polyphony

## Reporting a problem

The most useful report is a plugin that works on Paper and not on Polyphony. Please include:

1. The output of `/version`
2. The plugin and its version
3. What you did, what happened, and what happens on Paper 26.4.1
4. The full error from `logs/latest.log`, if there is one

If it also happens on Canvas without our compatibility mode, it is probably a Canvas bug. Tell us first, and we pass it on if needed.
Exploits do not belong in an issue, see [SECURITY.md](SECURITY.md).

## Changing the code

```bash
./gradlew applyAllPatches
```

After that you can edit the sources:

| What | Where |
|---|---|
| Our compatibility layer | `canvas-server/src/main/java/io/canvasmc/canvas/compat` |
| Minecraft | `canvas-server/src/minecraft/java` |
| Paper and CraftBukkit | `paper-server` |

Minecraft and Paper sources are kept as patches. Commit your change in the nested repository, then write the patches again:

```bash
./gradlew :canvas-server:rebuildAllServerFeaturePatches
```

### Rules

- Put new code into the `compat` package where possible. In the files of others, keep edits short and mark them with `// Compat`, so that new Canvas versions stay easy to merge.
- **Paper decides what is right.** If the two behave differently, ours is wrong, unless there is a written reason.
- Performance work needs a measurement before and after, and must not change behaviour.
- Plugins with Folia support must not get slower through changes for other plugins.

## Pull requests

- Say what changes, why, and how you tested it.
- Keep it to one topic, without unrelated formatting changes.
- AI tools are fine, see [AI_POLICY.md](AI_POLICY.md).

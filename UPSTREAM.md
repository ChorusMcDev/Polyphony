# Versions and following Canvas

Polyphony is a fork of [Canvas](https://github.com/CraftCanvasMC/Canvas) (itself a fork of Folia and Paper), GPL-3.0. New Minecraft versions, Paper patches and fixes come from Canvas and are merged when Canvas releases them. We never port a Minecraft version ourselves first.

## Two Minecraft versions
| Minecraft | Branch | State |
|---|---|---|
| 26.4.1 | `main` | Follows Canvas' newest version. Beta, because Paper's is too. A world opened with it can't go back to 26.3 |
| 26.3 | `mc/26.3` | Gets our fixes, and those from Paper and Canvas as long as they make them |

- `main` always has the newest Minecraft version, like in Canvas. When Canvas moves on, the old one gets its own branch `mc/<version>`.
- A fix of ours goes into both, first into the one where the bug was found. The two source trees differ, so the change is made in each tree and exported there. Branches are never merged into each other.
- Each branch has its own `gradle.properties`, changelog and tests, and is compared with Paper of the same version.
- Each gets its own releases, for example `26.3-0.1.3` and `26.4.1-0.1.3`. Same number means same fixes of ours.
- When Canvas has nothing new for 26.3 but Paper does, raise only `paperRef` to the newest commit of Paper's `ver/26.3`.

## Our version number
`MAJOR.MINOR.PATCH` for our own work, always next to the Minecraft version: `Polyphony 0.1.0 (MC 26.3)`, file `polyphony-26.3-0.1.0.jar`, git tag `26.3-0.1.0`.
- PATCH: fixes. MINOR: new features, a new Canvas state. MAJOR: a change server owners have to act on. 0.x until every point on the way to production ready is done.
- `/version` also names the Canvas commit it was built from, so a bug can be placed.
- What plugins read (`Bukkit.getBukkitVersion()` and the like) keeps Paper's format, `26.3.build.N-stable`. Plugins parse it.

## Making a release
1. Set `polyphonyVersion` in `gradle.properties` and write a section with that number in `CHANGELOG.md`.
2. Push the branch of that Minecraft version, then push the tag: `git tag -s 26.3-0.1.0 -m "Polyphony 0.1.0"` and `git push origin 26.3-0.1.0`.
3. GitHub Actions builds the jar, starts it once and publishes the release. It stops if the tag, the version or the changelog do not match.

To try the build without publishing, start the "Release" workflow by hand. Versions 0.x are marked as pre-releases.

## Rules that keep merging easy
- Our own code lives in its own package (`io.canvasmc.canvas.compat`). In files of others only short edits marked `// Compat`.
- Canvas' packages and class names are not renamed. The brand is set in as few places as possible.
- Everything of ours is one feature patch per source tree, on top of Canvas' own.

## Taking in a new Canvas release
1. Fetch Canvas, merge the new state of its branch (for a new Minecraft version first branch the old state off as `mc/<version>`) and apply the patches.
2. Resolve conflicts. New thread checks: compare with Paper and add them to `ThreadChecks`, new removed methods: compare the API with Paper's.
3. Build, then run everything against the Paper build of the same version: the method test (main and background threads), the real plugins, the load test.
4. Release only if the scores are not lower than before.

package io.canvasmc.canvas.status;

import io.canvasmc.canvas.region.LagRelief;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.task.ChunkFullTask;
import io.canvasmc.canvas.compat.LegacyPlugins;
import io.canvasmc.canvas.compat.PauseStats;
import io.canvasmc.canvas.status.ServerNumbers.Region;
import io.canvasmc.canvas.status.ServerNumbers.Span;
import io.canvasmc.canvas.status.ServerNumbers.Ticks;
import io.papermc.paper.threadedregions.TickRegions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.BlockCommandSender;
import org.bukkit.command.CommandSender;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.Nullable;

import static io.canvasmc.canvas.status.Theme.count;
import static io.canvasmc.canvas.status.Theme.duration;
import static io.canvasmc.canvas.status.Theme.label;
import static io.canvasmc.canvas.status.Theme.line;
import static io.canvasmc.canvas.status.Theme.muted;
import static io.canvasmc.canvas.status.Theme.percent;
import static io.canvasmc.canvas.status.Theme.text;
import static io.canvasmc.canvas.status.Theme.tickTime;
import static io.canvasmc.canvas.status.Theme.title;
import static io.canvasmc.canvas.status.Theme.perSecond;
import static io.canvasmc.canvas.status.Theme.value;
import static io.canvasmc.canvas.status.Theme.verdict;

/** What the commands about the state of the server say. */
public final class StatusView {
    private static final double MINUTE = 60.0E9;
    /** So many regions, causes and plugins are listed. */
    private static final int WORST = 3;
    private static final int LISTED = 8;

    private StatusView() {}

    // ---- /tps

    public static void tps(final CommandSender sender) {
        final Object here = regionOf(sender);
        Theme.answer(sender, () -> {
            final ServerNumbers numbers = ServerNumbers.take();
            final List<Component> lines = new ArrayList<>();
            lines.add(paperLine(numbers));
            if (!Theme.isPerson(sender)) {
                return lines; // whoever reads this with a program expects what Paper says
            }
            for (final Region region : numbers.regions()) {
                if (here != null && region.handle() == here) {
                    lines.add(line(label("Your region: "), speed(numbers, region)));
                }
            }
            lines.add(line(label("Global region: "), speed(numbers, numbers.global())));
            if (!numbers.regions().isEmpty()) {
                lines.add(line(label("All regions: "), spread(numbers, Span.S15)));
                lines.add(worst(sender, numbers, numbers.regions().getFirst(), "Busiest: "));
            }
            lines.add(load(numbers));
            lines.add(pauseLine());
            lines.add(line(muted("More: "), command("/tps all"), muted(", "), command("/tps region"), muted(", "), command("/tps pauses")));
            return lines;
        });
    }

    public static void tpsAll(final CommandSender sender) {
        Theme.answer(sender, () -> {
            final ServerNumbers numbers = ServerNumbers.take();
            final List<Component> lines = new ArrayList<>();
            lines.add(title("All regions"));
            final boolean any = !numbers.regions().isEmpty();
            if (any) {
                lines.add(label("TPS, lowest / median / highest region"));
                for (final Span span : Span.values()) {
                    final double[] tps = numbers.sorted(span, Ticks::tps);
                    if (tps.length != 0) {
                        lines.add(line(text("  " + span.text + ": "), perSecond(tps[0], numbers.target()), muted(" / "), perSecond(median(tps), numbers.target()),
                            muted(" / "), perSecond(tps[tps.length - 1], numbers.target()), verdict(tps[0], numbers.target())));
                    }
                }
                lines.add(label("Milliseconds per tick of the slowest region, average / 95% are below / longest"));
                for (final Span span : Span.values()) {
                    final Ticks ticks = numbers.slowest(span);
                    if (ticks != null) {
                        lines.add(line(text("  " + span.text + ": "), times(numbers, ticks)));
                    }
                }
            } else {
                lines.add(text("There are none right now, because no chunks are loaded."));
            }
            lines.add(line(label("Global region: "), speed(numbers, numbers.global())));
            if (any) {
                lines.add(label("Busiest regions"));
                for (final Region region : numbers.regions().subList(0, Math.min(WORST + 2, numbers.regions().size()))) {
                    lines.add(worst(sender, numbers, region, "  "));
                }
                final long relieved = numbers.regions().stream().filter(region -> region.relief() > 0).count();
                if (relieved > 0) {
                    lines.add(line(label("Lag relief: "), text("at work in "), count((int) relieved, "region")));
                }
                lines.add(label("Worlds"));
                for (final ServerLevel level : MinecraftServer.getServer().getAllLevels()) {
                    final List<Region> regions = numbers.regions().stream().filter(region -> region.level() == level).toList();
                    if (!regions.isEmpty()) {
                        lines.add(line(value("  " + level.getWorld().getName()), text(": "), totals(regions)));
                    }
                }
            }
            lines.add(load(numbers));
            final long now = System.nanoTime();
            lines.add(line(label("Chunks per second: "), value(Theme.decimal(ChunkFullTask.loadRate(now))), text(" loaded, "),
                value(Theme.decimal(ChunkFullTask.genRate(now))), text(" generated")));
            lines.add(memory());
            lines.add(pauseLine());
            return lines;
        });
    }

    /** Everything about the region that the sender is in. */
    public static void tpsRegion(final CommandSender sender) {
        final Object here = regionOf(sender);
        if (here == null) {
            sender.sendMessage(text("You are not in a region. Use /tps all for a list of all of them."));
            return;
        }
        Theme.answer(sender, () -> {
            final ServerNumbers numbers = ServerNumbers.take();
            final Region region = numbers.regions().stream().filter(one -> one.handle() == here).findFirst().orElse(null);
            if (region == null) {
                return List.of(text("Your region just merged with another one or split up. Try again."));
            }
            final List<Component> lines = new ArrayList<>();
            lines.add(line(title("Your region"), text(" around " + place(region))));
            lines.add(label("TPS, then milliseconds per tick: average / 95% are below / longest"));
            for (final Span span : Span.values()) {
                final Ticks ticks = region.ticks(span);
                if (ticks != null) {
                    lines.add(line(text("  " + span.text + ": "), perSecond(ticks.tps(), numbers.target()), verdict(ticks.tps(), numbers.target()),
                        muted(", "), times(numbers, ticks)));
                }
            }
            lines.add(line(label("Busy: "), percent(region.load(), 0.8, 1.0), text(" of the time")));
            lines.add(line(label("Has "), count(region.players(), "player"), text(", "), entities(region.entities()), text(", "), count(region.chunks(), "chunk")));
            if (region.relief() > 0) {
                lines.add(line(label("Lag relief: "), text("level "), value(String.valueOf(region.relief())), text(" of " + LagRelief.MOST + ", see lag-relief in the world settings")));
            }
            return lines;
        });
    }

    /** The words Paper uses, because some programs read them. */
    private static Component paperLine(final ServerNumbers numbers) {
        return line(label("TPS from last 1m, 5m, 15m: "), perSecond(numbers.lowestTps(Span.M1), numbers.target()), muted(", "), perSecond(numbers.lowestTps(Span.M5), numbers.target()),
            muted(", "), perSecond(numbers.lowestTps(Span.M15), numbers.target()))
            .hoverEvent(HoverEvent.showText(text("The slowest region. Every region ticks on its own.")));
    }

    private static Component speed(final ServerNumbers numbers, final Region region) {
        final Ticks ticks = region.ticks(Span.S15);
        if (ticks == null) {
            return text("has not ticked yet");
        }
        return line(perSecond(ticks.tps(), numbers.target()), text(" TPS"), verdict(ticks.tps(), numbers.target()), text(", "),
            tickTime(ticks.average(), numbers.budget()), text(" ms per tick"));
    }

    private static Component spread(final ServerNumbers numbers, final Span span) {
        final double[] tps = numbers.sorted(span, Ticks::tps);
        if (tps.length == 0) {
            return text("have not ticked yet");
        }
        return line(text("lowest "), perSecond(tps[0], numbers.target()), text(", median "), perSecond(median(tps), numbers.target()), text(", highest "),
            perSecond(tps[tps.length - 1], numbers.target()), text(" TPS (last " + span.text + ")"));
    }

    private static Component times(final ServerNumbers numbers, final Ticks ticks) {
        return line(tickTime(ticks.average(), numbers.budget()), muted(" / "), tickTime(ticks.p95(), numbers.budget()), muted(" / "),
            tickTime(ticks.greatest(), numbers.budget()), text(" ms"));
    }

    private static Component worst(final CommandSender sender, final ServerNumbers numbers, final Region region, final String before) {
        final Component line = line(label(before), value(place(region)), text(": "), speed(numbers, region), text(", busy "),
            percent(region.load(), 0.8, 1.0), text(", "), count(region.players(), "player"), text(", "), entities(region.entities()));
        if (region.center() == null || !(sender instanceof Entity) || !sender.hasPermission("minecraft.command.execute") || !sender.hasPermission("minecraft.command.teleport")) {
            return line;
        }
        final String teleport = "/minecraft:execute as @s in " + region.level().getWorld().getKey() + " run minecraft:tp "
            + region.center().getMiddleBlockX() + ".5 80 " + region.center().getMiddleBlockZ() + ".5";
        return line.append(Component.text(" [go there]", Theme.LABEL)).clickEvent(ClickEvent.runCommand(teleport))
            .hoverEvent(HoverEvent.showText(text("Click to teleport into this region")));
    }

    /** A region that ended a moment ago has no chunks left. */
    private static String place(final Region region) {
        return region.level().getWorld().getName() + (region.center() == null ? " (just unloaded)"
            : " " + region.center().getMiddleBlockX() + ", " + region.center().getMiddleBlockZ());
    }

    private static Component load(final ServerNumbers numbers) {
        final int threads = TickRegions.getScheduler().getTotalThreadCount();
        final double used = numbers.regions().stream().mapToDouble(Region::load).sum() + numbers.global().load();
        return line(label("Load: "), Component.text(Theme.decimal(used), used < threads * 0.7 ? Theme.GOOD : used < threads * 0.9 ? Theme.WARN : Theme.BAD),
            text(" of "), count(threads, "thread"), text(" for "), totals(numbers.regions()));
    }

    private static Component totals(final List<Region> regions) {
        return line(count(regions.size(), "region"), text(", "), count(regions.stream().mapToInt(Region::players).sum(), "player"), text(", "),
            entities(regions.stream().mapToInt(Region::entities).sum()), text(", "), count(regions.stream().mapToInt(Region::chunks).sum(), "chunk"));
    }

    private static Component entities(final int count) {
        return line(value(String.format(Locale.ROOT, "%,d", count)), text(count == 1 ? " entity" : " entities"));
    }

    private static Component memory() {
        final Runtime runtime = Runtime.getRuntime();
        final long mega = 1024L * 1024L;
        return line(label("Memory: "), value((runtime.totalMemory() - runtime.freeMemory()) / mega), text(" of "), value(runtime.maxMemory() / mega),
            text(" MB used, garbage included"));
    }

    private static double median(final double[] sorted) {
        final int middle = sorted.length / 2;
        return sorted.length % 2 == 0 ? (sorted[middle - 1] + sorted[middle]) / 2.0 : sorted[middle];
    }

    private static Component command(final String command) {
        return Component.text(command, Theme.LABEL).clickEvent(ClickEvent.suggestCommand(command));
    }

    /** The region at the sender, by what schedules it. Null for senders without a place. */
    private static @Nullable Object regionOf(final CommandSender sender) {
        final Location at = sender instanceof Entity entity ? entity.getLocation()
            : sender instanceof BlockCommandSender block ? block.getBlock().getLocation() : null;
        if (at == null) {
            return null;
        }
        final var region = ((CraftWorld) at.getWorld()).getHandle().regioniser.getRegionAtSynchronised(at.getBlockX() >> 4, at.getBlockZ() >> 4);
        return region == null ? null : region.getData().getRegionSchedulingHandle();
    }

    // ---- /mspt

    public static void mspt(final CommandSender sender) {
        final Object here = regionOf(sender);
        Theme.answer(sender, () -> {
            final ServerNumbers numbers = ServerNumbers.take();
            final List<Component> lines = new ArrayList<>();
            lines.add(line(label("Server tick times "), text("(avg/min/max)"), label(" from last 5s, 15s, 1m:")));
            lines.add(line(label("◴ "), paperTimes(numbers, numbers.slowest(Span.S5)), muted(", "), paperTimes(numbers, numbers.slowest(Span.S15)),
                muted(", "), paperTimes(numbers, numbers.slowest(Span.M1)))
                .hoverEvent(HoverEvent.showText(text("The slowest region. Every region ticks on its own."))));
            if (!Theme.isPerson(sender)) {
                return lines;
            }
            final Ticks slowest = numbers.slowest(Span.M1);
            if (slowest != null) {
                lines.add(line(text("That is the slowest region. In the last minute 95% of its ticks took under "), tickTime(slowest.p95(), numbers.budget()),
                    text(" ms, and "), value(Theme.decimal(numbers.budget())), text(" ms is the limit.")));
            }
            for (final Region region : numbers.regions()) {
                if (here != null && region.handle() == here && region.ticks(Span.M1) != null) {
                    lines.add(line(label("Your region: "), paperTimes(numbers, region.ticks(Span.S5)), muted(", "),
                        paperTimes(numbers, region.ticks(Span.S15)), muted(", "), paperTimes(numbers, region.ticks(Span.M1))));
                }
            }
            return lines;
        });
    }

    private static Component paperTimes(final ServerNumbers numbers, final @Nullable Ticks ticks) {
        final Ticks shown = ticks == null ? new Ticks(0.0, 0.0, 0.0, 0.0, 0.0, 0.0) : ticks;
        return line(tickTime(shown.average(), numbers.budget()), muted("/"), tickTime(shown.least(), numbers.budget()), muted("/"),
            tickTime(shown.greatest(), numbers.budget()));
    }

    // ---- pauses

    private static Component pauseLine() {
        final PauseStats.Sum stops = PauseStats.stops();
        final Component skipped = line(text(", "), count(PauseStats.skippedTicks(), "skipped tick"));
        if (stops.count() == 0L) {
            return line(label("Last minute: "), text("no pauses"), skipped);
        }
        return line(label("Last minute: "), text("everything stopped "), count(stops.count(), "time"), text(" for "), stopped(stops),
            text(", longest "), value(duration(stops.longest())), skipped);
    }

    /** How long, and which part of the minute that is. */
    private static Component stopped(final PauseStats.Sum stops) {
        final long time = stops.waited() + stops.stopped();
        return line(value(duration(time)), text(" ("), percent(time / MINUTE, 0.05, 0.2), text(" of the time)"));
    }

    public static void pauses(final CommandSender sender) {
        Theme.answer(sender, () -> {
            final List<Component> lines = new ArrayList<>();
            lines.add(line(title("Pauses"), text(" in the last minute")));
            final PauseStats.Sum all = PauseStats.all();
            final PauseStats.Sum stops = PauseStats.stops();
            if (all.count() == 0L) {
                lines.add(text(LegacyPlugins.any() ? "Nothing had to wait for a plugin." : "None: no plugin uses the compatibility layer."));
                lines.add(line(label("Skipped ticks: "), value(String.format(Locale.ROOT, "%,d", PauseStats.skippedTicks()))));
                return lines;
            }
            lines.add(line(label("Everything stopped: "), count(stops.count(), "time"), text(", "), stopped(stops), text(", longest "),
                value(duration(stops.longest()))));
            lines.add(line(text("  "), value(duration(stops.waited())), text(" until all regions stood still, then "), value(duration(stops.stopped())),
                text(" of work")));
            lines.add(line(label("Work while other regions went on: "), count(all.count() - stops.count(), "time"), text(", "),
                value(duration(Math.max(0L, all.held() - all.stopped())))));
            lines.add(line(label("Skipped ticks: "), value(String.format(Locale.ROOT, "%,d", PauseStats.skippedTicks()))));
            final List<Map.Entry<PauseStats.Cause, PauseStats.Sum>> causes = PauseStats.causes();
            if (!causes.isEmpty()) {
                lines.add(label("What stopped everything"));
                causes.stream().limit(LISTED).forEach(entry -> lines.add(cause(entry.getKey(), entry.getValue(), true)));
                more(lines, causes.size());
            }
            final List<Map.Entry<String, PauseStats.Sum>> plugins = PauseStats.plugins();
            if (!plugins.isEmpty()) {
                lines.add(label("Plugins, by how long they held regions"));
                final long held = plugins.stream().mapToLong(entry -> entry.getValue().held()).sum();
                plugins.stream().limit(LISTED).forEach(entry -> lines.add(line(value("  " + entry.getKey()), text(": "),
                    value(duration(entry.getValue().held())), text(" (" + percent(share(entry.getValue().held(), held)) + "), everything stopped for "),
                    value(duration(entry.getValue().stopped())), text(" of it, "), count(entry.getValue().count(), "call"))
                    .clickEvent(ClickEvent.suggestCommand("/polyphony plugin " + entry.getKey()))));
                more(lines, plugins.size());
            }
            return lines;
        });
    }

    private static void more(final List<Component> lines, final int size) {
        if (size > LISTED) {
            lines.add(muted("  and " + (size - LISTED) + " more"));
        }
    }

    private static Component cause(final PauseStats.Cause cause, final PauseStats.Sum sum, final boolean withPlugin) {
        final int end = cause.what().indexOf(" < ");
        final String what = (end < 0 ? cause.what() : cause.what().substring(0, end)).replaceAll("lambda\\$(\\w+)\\$\\d+", "$1");
        final Component line = line(value("  " + (withPlugin ? (cause.plugin() == null ? "Server" : cause.plugin()) + ", " : "") + what), text(": "),
            count(sum.count(), "time"), text(", "), value(duration(sum.waited() + sum.stopped())), text(", longest "), value(duration(sum.longest())));
        return end < 0 ? line : line.hoverEvent(HoverEvent.showText(text("Called from " + cause.what().substring(end + 3))));
    }

    private static double share(final long part, final long whole) {
        return whole == 0L ? 0.0 : (double) part / whole;
    }

    // ---- /polyphony

    public static void status(final CommandSender sender) {
        Theme.answer(sender, () -> {
            final Plugin[] plugins = Bukkit.getPluginManager().getPlugins();
            final List<Plugin> through = Arrays.stream(plugins).filter(plugin -> LegacyPlugins.isLegacy(plugin.getPluginMeta())).toList();
            final List<Component> lines = new ArrayList<>();
            lines.add(line(title("Polyphony"), text(" for Minecraft " + Bukkit.getMinecraftVersion())));
            lines.add(line(label("Compatibility layer: "), !LegacyPlugins.enabled() ? value("off")
                : LegacyPlugins.any() ? Component.text("on, in use", Theme.GOOD) : value("on, not needed by any plugin")));
            if (LegacyPlugins.enabled()) {
                lines.add(line(label("Plugins that run through it: "), value(through.size()), text(" of "), value(plugins.length),
                    through.isEmpty() ? Component.empty() : text(" (" + through.stream().map(Plugin::getName).sorted().limit(LISTED).collect(Collectors.joining(", "))
                        + (through.size() > LISTED ? ", ..." : "") + ")")));
                for (final Map.Entry<String, Boolean> entry : LegacyPlugins.switches().entrySet()) {
                    lines.add(line(text("  " + entry.getKey() + ": "), value(entry.getValue() ? "on" : "off")));
                }
            }
            lines.add(pauseLine());
            lines.add(line(muted("More: "), command("/polyphony pauses"), muted(", "), command("/polyphony plugin"), muted(", "), command("/tps")));
            return lines;
        });
    }

    public static void plugin(final CommandSender sender, final String name) {
        final Plugin plugin = Bukkit.getPluginManager().getPlugin(name);
        if (plugin == null) {
            sender.sendMessage(text("There is no plugin called \"" + name + "\"."));
            return;
        }
        Theme.answer(sender, () -> {
            final List<Component> lines = new ArrayList<>();
            lines.add(line(title(plugin.getName()), text(" " + plugin.getPluginMeta().getVersion() + (plugin.isEnabled() ? "" : ", disabled"))));
            if (!LegacyPlugins.isLegacy(plugin.getPluginMeta())) {
                lines.add(line(label("Runs: "), value("natively"), text(plugin.getPluginMeta().isFoliaSupported()
                    ? ", it was made for servers with regions and never stops them" : ", the compatibility layer is off")));
                return lines;
            }
            lines.add(line(label("Runs: "), value("through the compatibility layer"), text(", like on a server with one main thread")));
            final String needed = LegacyPlugins.needed(plugin.getPluginMeta());
            if (needed != null) {
                lines.add(line(label("Why: "), text("it supports regions, but needs " + needed + ", which does not")));
            }
            final PauseStats.Sum mine = PauseStats.plugin(plugin.getName());
            if (mine.count() == 0L && mine.held() == 0L) {
                lines.add(line(label("Last minute: "), text("it did nothing on the main thread")));
                return lines;
            }
            long waited = 0L;
            long held = 0L;
            for (final Map.Entry<String, PauseStats.Sum> entry : PauseStats.plugins()) {
                waited += entry.getValue().waited();
                held += entry.getValue().held();
            }
            lines.add(line(label("Last minute: "), count(mine.count(), "call"), text(", longest "), value(duration(mine.longest()))));
            lines.add(line(label("Held regions: "), value(duration(mine.held())), text(" (" + percent(share(mine.held(), held)) + " of all plugins)")));
            lines.add(line(label("Of that everything stopped: "), value(duration(mine.stopped()))));
            lines.add(line(label("Waited for its turn: "), value(duration(mine.waited())), text(" (" + percent(share(mine.waited(), waited)) + " of all plugins)")));
            final List<Map.Entry<PauseStats.Cause, PauseStats.Sum>> causes = PauseStats.causes().stream()
                .filter(entry -> plugin.getName().equals(entry.getKey().plugin())).toList();
            if (!causes.isEmpty()) {
                lines.add(label("What made it stop everything"));
                causes.stream().limit(LISTED).forEach(entry -> lines.add(cause(entry.getKey(), entry.getValue(), false)));
                more(lines, causes.size());
            }
            return lines;
        });
    }
}

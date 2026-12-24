package io.canvasmc.canvas.compat;

import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import io.papermc.paper.threadedregions.TickRegions;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAccumulator;
import java.util.concurrent.atomic.LongAdder;
import org.jspecify.annotations.Nullable;

/**
 * Measures how long the main thread keeps regions waiting, and for which plugin. The last minute is always known, for the commands.
 * With {@code -Dpolyphony.pauseStats=true} the sums since the start are also written to {@code pauses.tsv} every ten seconds.
 *
 * <p>Waiting is the time until the main thread could start, holding the time it kept its regions, and stopped the part of that in which
 * every region stood still.
 *
 * <p>Only the owner of the main thread writes, so nothing here needs a lock. Commands read while it writes, and a number that is a moment
 * old is good enough for them.
 */
public final class PauseStats {
    static final boolean ENABLED = Boolean.getBoolean("polyphony.pauseStats");

    /** What the main thread did in the last minute. All times in nanoseconds. */
    public record Sum(long count, long waited, long held, long stopped, long longest) {}

    /** Who stopped every region, and with what. */
    public record Cause(@Nullable String plugin, String what) {}

    /** One slot per second of the last minute. */
    static final class Minute {
        private static final int SECONDS = 60;
        private static final int VALUES = 5;
        private final long[] second = new long[SECONDS];
        private final long[] values = new long[SECONDS * VALUES];

        Minute() {
            java.util.Arrays.fill(this.second, Long.MIN_VALUE);
        }

        void add(final long now, final long count, final long waited, final long held, final long stopped, final long longest) {
            final long current = Math.floorDiv(now, 1_000_000_000L);
            final int slot = (int) Math.floorMod(current, (long) SECONDS);
            final int at = slot * VALUES;
            final long[] values = this.values;
            if (this.second[slot] != current) {
                java.util.Arrays.fill(values, at, at + VALUES, 0L);
                this.second[slot] = current;
            }
            values[at] += count;
            values[at + 1] += waited;
            values[at + 2] += held;
            values[at + 3] += stopped;
            values[at + 4] = Math.max(values[at + 4], longest);
        }

        Sum sum(final long now) {
            final long current = Math.floorDiv(now, 1_000_000_000L);
            final long[] sum = new long[VALUES];
            for (int slot = 0; slot < SECONDS; slot++) {
                final long age = current - this.second[slot];
                if (this.second[slot] == Long.MIN_VALUE || age >= SECONDS) {
                    continue;
                }
                final int at = slot * VALUES;
                for (int i = 0; i < VALUES - 1; i++) {
                    sum[i] += this.values[at + i];
                }
                sum[4] = Math.max(sum[4], this.values[at + 4]);
            }
            return new Sum(sum[0], sum[1], sum[2], sum[3], sum[4]);
        }
    }

    /** Beyond this many different causes the rest is counted together. */
    private static final int MAX_CAUSES = 256;
    private static final Cause OTHER = new Cause(null, "other causes");

    private static final Minute ALL = new Minute();
    private static final Minute STOPS = new Minute();
    private static final Map<String, Minute> PLUGINS = new ConcurrentHashMap<>();
    private static final Map<Cause, Minute> CAUSES = new ConcurrentHashMap<>();
    /** Ticks that started so late that others were left out. Written by any region, but rarely. */
    private static final Minute SKIPPED = new Minute();

    // Everything below belongs to the owner of the main thread.
    private static long asked;
    private static long since;
    /** Since when every region stands still, or 0. */
    private static long stoppedSince;
    /** How long it took until every region stood still. */
    private static long stopWait;
    private static @Nullable Object source;
    private static String kind = "";
    private static @Nullable String stopPlugin;
    private static @Nullable String stopWhat;
    /** Waiting that the next plugin is charged for. */
    private static long unpaidWait;
    private static @Nullable String plugin;
    private static long pluginSince;
    /** Calls that {@link #plugin} was not charged for yet, and when the last plugin ended. */
    private static long unpaidCalls;
    private static long pluginEnd;
    private static @Nullable String lastPlugin;
    private static @Nullable Minute lastMinute;

    private PauseStats() {}

    // ---- what the main thread reports

    /** For {@link #entered}: every region stands still. */
    static final String ALL_REGIONS = "";
    /** For {@link #entered}: only the region that the thread ticks stands still. */
    static final String OWN_REGION = "own region: ";
    /** For {@link #entered}: nothing stands still yet. */
    static final String NO_REGION = "no pause: ";

    /** The current thread became the main thread. */
    static void entered(final String kind, final Object source, final long asked) {
        final long now = System.nanoTime();
        final boolean all = kind.isEmpty();
        PauseStats.kind = kind;
        PauseStats.source = source;
        PauseStats.asked = asked;
        since = now;
        unpaidWait = now - asked;
        plugin = null;
        pluginEnd = 0L;
        stopPlugin = null;
        stopWhat = null;
        stoppedSince = all ? now : 0L;
        stopWait = all ? now - asked : 0L;
    }

    /** From here on every region stands still, not only the ones that were needed until now. */
    static void stoppedAll(final long asked) {
        final long now = System.nanoTime();
        if (stoppedSince == 0L) {
            stoppedSince = now;
            stopWait = now - asked;
            stopPlugin = plugin;
            stopWhat = caller();
        }
        if (ENABLED) {
            Totals.add("all regions for " + stopWhat, asked, now, now);
        }
    }

    /** The current thread is about to give up the main thread. */
    static void left() {
        final Object source = PauseStats.source;
        if (source == null) {
            return;
        }
        PauseStats.source = null;
        if (plugin != null) {
            end(null);
        }
        // an event is over when its last listener is, and there are so many of them that asking for the time again would show
        final long now = pluginEnd != 0L && kind == OWN_REGION ? pluginEnd : System.nanoTime();
        if (ENABLED) {
            Totals.add(kind + name(source), asked, since, now);
        }
        if (!TickRegions.hasStarted()) {
            return; // nobody waits while the server starts
        }
        final long stopped = stoppedSince == 0L ? 0L : now - stoppedSince;
        ALL.add(now, 1L, since - asked, now - since, stopped, now - asked);
        if (stoppedSince != 0L) {
            STOPS.add(now, 1L, stopWait, stopped, stopped, stopWait + stopped);
            Cause cause = new Cause(stopPlugin, stopWhat != null ? stopWhat : name(source));
            Minute minute = CAUSES.get(cause);
            if (minute == null) {
                cause = CAUSES.size() < MAX_CAUSES ? cause : OTHER;
                minute = CAUSES.computeIfAbsent(cause, key -> new Minute());
            }
            minute.add(now, 1L, stopWait, stopped, stopped, stopWait + stopped);
        }
    }

    /**
     * Code of this plugin runs from here on, until {@link #end} is called with the result of this method. Does nothing when the current
     * thread is not the main thread.
     */
    public static @Nullable String begin(final @Nullable String name) {
        final String previous = plugin;
        if (name == null || name.equals(previous) || !MainThread.isOwner()) {
            return previous;
        }
        final long now = previous == null && pluginEnd == 0L && kind == OWN_REGION ? since : System.nanoTime();
        if (previous != null) {
            charge(previous, now);
        } else if (stopPlugin == null && stopWhat == null) {
            stopPlugin = name; // if everything stands still already, then for this one
        }
        plugin = name;
        pluginSince = now;
        unpaidCalls = 1L;
        return previous;
    }

    /** @param previous what {@link #begin} returned */
    public static void end(final @Nullable String previous) {
        final String current = plugin;
        if (current == null || current.equals(previous) || !MainThread.isOwner()) {
            return;
        }
        final long now = System.nanoTime();
        charge(current, now);
        plugin = previous;
        pluginSince = now;
        pluginEnd = now;
    }

    private static void charge(final String name, final long now) {
        final long calls = unpaidCalls;
        final long waited = unpaidWait;
        unpaidCalls = 0L;
        unpaidWait = 0L;
        if (!TickRegions.hasStarted()) {
            return;
        }
        Minute minute = lastMinute;
        if (!name.equals(lastPlugin) || minute == null) {
            minute = PLUGINS.computeIfAbsent(name, key -> new Minute());
            lastPlugin = name;
            lastMinute = minute;
        }
        final long held = now - pluginSince;
        minute.add(now, calls, waited, held, stoppedSince == 0L ? 0L : now - Math.max(pluginSince, stoppedSince), held);
    }

    /** A region left out ticks because it was late. */
    public static void skipped(final long ticks) {
        synchronized (SKIPPED) {
            SKIPPED.add(System.nanoTime(), 1L, ticks, 0L, 0L, ticks);
        }
    }

    // ---- what the commands show, always about the last minute

    /** Every time that something had the main thread. */
    public static Sum all() {
        return ALL.sum(System.nanoTime());
    }

    /** Only the times when every region stood still, {@link Sum#waited} is how long it took to get there. */
    public static Sum stops() {
        return STOPS.sum(System.nanoTime());
    }

    public static long skippedTicks() {
        synchronized (SKIPPED) {
            return SKIPPED.sum(System.nanoTime()).waited();
        }
    }

    public static Sum plugin(final String name) {
        final Minute minute = PLUGINS.get(name);
        return minute == null ? new Sum(0L, 0L, 0L, 0L, 0L) : minute.sum(System.nanoTime());
    }

    /** Plugins that had the main thread, the one that had it longest first. */
    public static List<Map.Entry<String, Sum>> plugins() {
        return sorted(PLUGINS, Comparator.comparingLong(sum -> -sum.waited() - sum.held()));
    }

    /** What stopped every region, the longest first. */
    public static List<Map.Entry<Cause, Sum>> causes() {
        return sorted(CAUSES, Comparator.comparingLong(sum -> -sum.waited() - sum.stopped()));
    }

    private static <K> List<Map.Entry<K, Sum>> sorted(final Map<K, Minute> minutes, final Comparator<Sum> order) {
        final long now = System.nanoTime();
        final List<Map.Entry<K, Sum>> ret = new ArrayList<>();
        minutes.forEach((key, minute) -> {
            final Sum sum = minute.sum(now);
            if (sum.count() != 0L || sum.held() != 0L) {
                ret.add(Map.entry(key, sum));
            }
        });
        ret.sort(Map.Entry.comparingByValue(order));
        return ret;
    }

    // ---- names

    /** The server method that asked for something, for finding out what is worth improving. */
    static String caller() {
        return StackWalker.getInstance().walk(frames -> frames
            .filter(f -> !f.getClassName().startsWith("io.canvasmc.canvas.compat.") && !f.getClassName().endsWith(".TickThread") && !f.getClassName().endsWith(".TickGuard"))
            .limit(3).map(f -> f.getClassName().substring(f.getClassName().lastIndexOf('.') + 1) + "." + f.getMethodName())
            .collect(java.util.stream.Collectors.joining(" < ")));
    }

    /** The plugin whose code the current thread runs, for threads that nobody told us about. */
    static @Nullable String callingPlugin() {
        final Calling known = CALLING.get();
        final long now = System.nanoTime();
        if (now - known.since > 50_000_000L) { // looking at the stack takes longer than many a call, and it is only for the statistics
            known.since = now;
            known.plugin = findCallingPlugin();
        }
        return known.plugin;
    }

    private static final class Calling {
        private long since = System.nanoTime() - 1_000_000_000L;
        private @Nullable String plugin;
    }

    private static final ThreadLocal<Calling> CALLING = ThreadLocal.withInitial(Calling::new);

    private static @Nullable String findCallingPlugin() {
        return StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).walk(frames -> frames
            .map(f -> pluginOf(f.getDeclaringClass())).filter(java.util.Objects::nonNull).findFirst().orElse(null));
    }

    static @Nullable String pluginOf(final Class<?> type) {
        return type.getClassLoader() instanceof ConfiguredPluginClassLoader loader && loader.getConfiguration() != null
            ? loader.getConfiguration().getName() : null;
    }

    /** A given name, or for a lambda the class it was written in. */
    private static String name(final Object source) {
        if (source instanceof String given) {
            return given;
        }
        final String type = source.getClass().getName();
        final int lambda = type.indexOf("$$Lambda");
        return lambda < 0 ? type : type.substring(type.lastIndexOf('.', lambda) + 1, lambda);
    }

    // ---- the file

    /** The sums since the start, only with the switch. */
    static final class Totals {
        private record Entry(LongAdder count, LongAdder waited, LongAdder held, LongAccumulator longest) {
            Entry() {
                this(new LongAdder(), new LongAdder(), new LongAdder(), new LongAccumulator(Math::max, 0L));
            }
        }

        private static final Map<String, Entry> ENTRIES = new ConcurrentHashMap<>();

        static {
            Thread.ofPlatform().daemon().name("Polyphony pause stats").start(Totals::write);
        }

        static void add(final String source, final long asked, final long entered, final long left) {
            final Entry entry = ENTRIES.computeIfAbsent(source, name -> new Entry());
            entry.count.increment();
            entry.waited.add(entered - asked);
            entry.held.add(left - entered);
            entry.longest.accumulate(left - asked);
        }

        private static void write() {
            final long start = System.nanoTime();
            while (true) {
                try {
                    Thread.sleep(10_000L);
                    final StringBuilder text = new StringBuilder("source\tcount\twaited_ms\theld_ms\tlongest_ms\n");
                    ENTRIES.entrySet().stream()
                        .sorted(Comparator.comparingLong(e -> -e.getValue().waited.sum() - e.getValue().held.sum()))
                        .forEach(e -> text.append(e.getKey()).append('\t').append(e.getValue().count.sum())
                            .append('\t').append(e.getValue().waited.sum() / 1_000_000L)
                            .append('\t').append(e.getValue().held.sum() / 1_000_000L)
                            .append('\t').append(e.getValue().longest.get() / 1_000_000L).append('\n'));
                    text.append("# seconds measured\t").append((System.nanoTime() - start) / 1_000_000_000L).append('\n');
                    Files.writeString(Path.of("pauses.tsv"), text);
                } catch (final InterruptedException e) {
                    return;
                } catch (final IOException e) {
                    // the next round tries again
                }
            }
        }
    }
}

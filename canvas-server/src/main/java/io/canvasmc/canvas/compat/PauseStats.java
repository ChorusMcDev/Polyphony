package io.canvasmc.canvas.compat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAccumulator;
import java.util.concurrent.atomic.LongAdder;

/**
 * Measures what pauses the regions. Off unless the server is started with {@code -Dpolyphony.pauseStats=true}, then the sums since the start
 * are written to {@code pauses.tsv} every ten seconds. Waiting is the time until all regions stood still, holding the time they were kept so.
 */
final class PauseStats {
    static final boolean ENABLED = Boolean.getBoolean("polyphony.pauseStats");

    private record Entry(LongAdder count, LongAdder waited, LongAdder held, LongAccumulator longest) {
        Entry() {
            this(new LongAdder(), new LongAdder(), new LongAdder(), new LongAccumulator(Math::max, 0L));
        }
    }

    private static final Map<String, Entry> ENTRIES = new ConcurrentHashMap<>();

    static {
        if (ENABLED) {
            Thread.ofPlatform().daemon().name("Polyphony pause stats").start(PauseStats::write);
        }
    }

    private PauseStats() {}

    static void add(final Object source, final long asked, final long entered, final long left) {
        final Entry entry = ENTRIES.computeIfAbsent(name(source), name -> new Entry());
        entry.count.increment();
        entry.waited.add(entered - asked);
        entry.held.add(left - entered);
        entry.longest.accumulate(left - asked);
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

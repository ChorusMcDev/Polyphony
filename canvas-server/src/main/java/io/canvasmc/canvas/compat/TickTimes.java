package io.canvasmc.canvas.compat;

import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.server.MinecraftServer;

/** Tick times of the server as a whole. Paper has one tick; here the slowest region decides how long that would have been. */
public final class TickTimes {
    private static final AtomicLong SLOWEST = new AtomicLong();
    /** Only used by the global tick. */
    private static long previousStart;

    private TickTimes() {}

    /** Called by every region after its tick, the global region included. */
    public static void regionTicked(final long nanos) {
        if (MainThread.isActive()) {
            SLOWEST.accumulateAndGet(nanos, Math::max);
        }
    }

    /** Called when a global tick starts: records what happened since the one before it. */
    public static void globalTick(final MinecraftServer server, final long start) {
        if (!MainThread.isActive()) {
            return;
        }
        if (previousStart != 0L) {
            server.compat$recordTick(previousStart, start, SLOWEST.getAndSet(0L));
        }
        previousStart = start;
    }
}

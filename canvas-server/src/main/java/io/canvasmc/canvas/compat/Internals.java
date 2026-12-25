package io.canvasmc.canvas.compat;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.LockSupport;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.bukkit.craftbukkit.block.CraftBlockState;
import org.jspecify.annotations.Nullable;

/**
 * Replacements for what legacy plugins use below the API and what region threading moved or changed. {@link CallRewriter} puts them in
 * place of the original instruction.
 */
public final class Internals {
    private Internals() {}

    // ---- the main thread as an object. Plugins remember Thread.currentThread() and compare with it later

    static final Set<String> THREAD_METHODS = Set.of(
        "getStackTrace", "getContextClassLoader", "setContextClassLoader", "interrupt", "isInterrupted", "isAlive", "getState",
        "join");

    /** The same object for whichever thread is the main thread right now, the one that also started the server. */
    public static Thread currentThread() {
        if (MainThread.isPrimary()) {
            final MinecraftServer server = MinecraftServer.getServer();
            if (server != null) {
                return server.getRunningThread();
            }
        }
        return Thread.currentThread();
    }

    /** The thread that really runs what this thread object stands for. */
    private static Thread real(final Thread thread) {
        final MinecraftServer server = MinecraftServer.getServer();
        if (server == null || thread != server.getRunningThread()) {
            return thread;
        }
        final Thread owner = MainThread.owner();
        return owner == null ? thread : owner;
    }

    public static StackTraceElement[] getStackTrace(final Thread thread) {
        final Thread real = real(thread);
        final StackTraceElement[] trace = real.getStackTrace();
        // plugins count frames from the top to find their caller, so this method must not show up
        return real == Thread.currentThread() && trace.length > 1 ? withoutSecond(trace) : trace;
    }

    private static StackTraceElement[] withoutSecond(final StackTraceElement[] trace) {
        final StackTraceElement[] result = new StackTraceElement[trace.length - 1];
        result[0] = trace[0];
        System.arraycopy(trace, 2, result, 1, result.length - 1);
        return result;
    }

    public static @Nullable ClassLoader getContextClassLoader(final Thread thread) {
        return real(thread).getContextClassLoader();
    }

    public static void setContextClassLoader(final Thread thread, final @Nullable ClassLoader loader) {
        real(thread).setContextClassLoader(loader);
    }

    public static void interrupt(final Thread thread) {
        real(thread).interrupt();
    }

    public static boolean isInterrupted(final Thread thread) {
        return real(thread).isInterrupted();
    }

    /** The start-up thread ends once the regions tick, but the main thread it stands for lives as long as the server. */
    public static boolean isAlive(final Thread thread) {
        final MinecraftServer server = MinecraftServer.getServer();
        return thread.isAlive() || server != null && thread == server.getRunningThread() && !server.hasStopped();
    }

    public static void join(final Thread thread) throws InterruptedException {
        join(thread, 0L);
    }

    /** A plugin's own thread that waits for the server to stop. */
    public static void join(final Thread thread, final long millis) throws InterruptedException {
        final long start = System.nanoTime();
        thread.join(millis);
        while (isAlive(thread)) {
            final long left = millis == 0L ? 50L : millis - (System.nanoTime() - start) / 1_000_000L;
            if (left <= 0L) {
                return;
            }
            Thread.sleep(Math.min(left, 50L));
        }
    }

    public static void join(final Thread thread, final long millis, final int nanos) throws InterruptedException {
        if (millis < 0L || nanos < 0 || nanos > 999999) {
            throw new IllegalArgumentException("timeout out of range");
        }
        join(thread, nanos > 0 && millis < Long.MAX_VALUE ? millis + 1L : millis);
    }

    public static boolean join(final Thread thread, final java.time.Duration time) throws InterruptedException {
        join(thread, Math.max(1L, time.toMillis()));
        return !isAlive(thread);
    }

    public static Thread.State getState(final Thread thread) {
        final Thread.State state = real(thread).getState();
        return state == Thread.State.TERMINATED && isAlive(thread) ? Thread.State.TIMED_WAITING : state;
    }

    /**
     * Wakes whoever waits as the main thread. Plugins remember {@link #currentThread} before they wait, and the thread it stands for is not
     * the one that sleeps. Waking one too many is allowed, everyone has to check the reason after waking up.
     */
    public static void unpark(final @Nullable Thread thread) {
        LockSupport.unpark(thread);
        final MinecraftServer server = MinecraftServer.getServer();
        if (thread != null && server != null && thread == server.getRunningThread()) {
            MainThread.unpark();
        }
    }

    /** Paper has the main thread in there. The thread that started the server is gone by now, and the real one has another name. */
    public static Map<Thread, StackTraceElement[]> getAllStackTraces() {
        final Map<Thread, StackTraceElement[]> traces = Thread.getAllStackTraces();
        final MinecraftServer server = MinecraftServer.getServer();
        if (server != null && isAlive(server.getRunningThread())) {
            traces.put(server.getRunningThread(), getStackTrace(server.getRunningThread()));
        }
        return traces;
    }

    // ---- fields of Level that are per region now

    private static final Map<String, String> LEVEL_FIELDS = Map.of(
        "captureBlockStates", "Z", "captureTreeGeneration", "Z", "populating", "Z", "captureDrops", "Ljava/util/List;",
        "capturedBlockStates", "Ljava/util/Map;", "capturedBlockEntities", "Ljava/util/Map;");

    static boolean isMovedField(final String owner, final String name, final String desc) {
        return (owner.equals("net/minecraft/server/level/ServerLevel") || owner.equals("net/minecraft/world/level/Level"))
            && desc.equals(LEVEL_FIELDS.get(name));
    }

    public static boolean captureBlockStates(final Level level) {
        return level.getCurrentWorldData().captureBlockStates;
    }

    public static void captureBlockStates(final Level level, final boolean value) {
        level.getCurrentWorldData().captureBlockStates = value;
    }

    public static boolean captureTreeGeneration(final Level level) {
        return level.getCurrentWorldData().captureTreeGeneration;
    }

    public static void captureTreeGeneration(final Level level, final boolean value) {
        level.getCurrentWorldData().captureTreeGeneration = value;
    }

    public static boolean populating(final Level level) {
        return level.getCurrentWorldData().populating;
    }

    public static void populating(final Level level, final boolean value) {
        level.getCurrentWorldData().populating = value;
    }

    public static @Nullable List<ItemEntity> captureDrops(final Level level) {
        return level.getCurrentWorldData().captureDrops;
    }

    public static void captureDrops(final Level level, final @Nullable List<ItemEntity> value) {
        level.getCurrentWorldData().captureDrops = value;
    }

    public static Map<BlockPos, CraftBlockState> capturedBlockStates(final Level level) {
        return level.getCurrentWorldData().capturedBlockStates;
    }

    public static Map<BlockPos, BlockEntity> capturedBlockEntities(final Level level) {
        return level.getCurrentWorldData().capturedBlockEntities;
    }
}

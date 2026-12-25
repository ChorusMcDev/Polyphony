package io.canvasmc.canvas.compat;

import ca.spottedleaf.concurrentutil.scheduler.SchedulableTick;
import ca.spottedleaf.moonrise.common.util.TickThread;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkHolderManager;
import ca.spottedleaf.moonrise.patches.chunk_system.ticket.ChunkSystemTicketType;
import io.papermc.paper.threadedregions.RegionShutdownThread;
import io.papermc.paper.threadedregions.RegionizedServer;
import io.papermc.paper.threadedregions.RegionizedWorldData;
import io.papermc.paper.threadedregions.ThreadedRegionizer.ThreadedRegion;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import io.papermc.paper.threadedregions.TickRegionScheduler.TickThreadRunner;
import io.papermc.paper.threadedregions.TickRegions.TickRegionData;
import io.papermc.paper.threadedregions.TickRegions.TickRegionSectionData;
import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.phys.AABB;
import org.bukkit.Location;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.block.CraftBlock;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The single main thread that legacy plugins expect.
 *
 * <p>Whichever thread is inside {@link #run} is the main thread: every region is paused at a safe point, so it may touch anything.
 * What it touches decides which region's data it works on, see {@link #enter}.
 *
 * <p>{@link TickGate} decides when that is possible.
 */
public final class MainThread {

    private record Context(@Nullable ThreadedRegion<TickRegionData, TickRegionSectionData> region, @Nullable SchedulableTick task) {}

    private record Ticket(ServerLevel world, int chunkX, int chunkZ, Long id) {}

    private static final Logger LOGGER = LoggerFactory.getLogger("Compatibility");
    /** Apart, because plugin code can ask {@link #isCurrent} before the registries exist. */
    private static final class Tickets {
        private static final TicketType<Long> KEEP_REGION = ChunkSystemTicketType.create("compat_keep_region", Long::compareTo);
    }

    /** How long a background thread waits at first before it looks again whether the main thread waits for it, and at most. */
    private static final long LOOK_AGAIN_NANOS = java.util.concurrent.TimeUnit.MICROSECONDS.toNanos(50);
    private static final long LOOK_AGAIN_MAX_NANOS = java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(16);

    private static volatile @Nullable Thread owner;
    /** The main thread while it waits in plugin code and a background thread has its role. */
    private static volatile @Nullable Thread lender;
    private static final java.util.concurrent.locks.ReentrantLock LENDING = new java.util.concurrent.locks.ReentrantLock();
    /** Whether the other regions still tick, because the owner has not left its own region yet. Only the owner changes it. */
    private static volatile boolean shared;
    /** With 100 spread out players this takes the ticks per second from 11 to 18. {@code false} is for finding out whether a problem comes from it. */
    static final boolean OWN_REGION_EVENTS = !"false".equals(System.getProperty("polyphony.ownRegionEvents"));
    /** Whether plugin tasks start without stopping anything. {@code false} is for finding out whether a problem comes from it. */
    static final boolean SINGLE_REGIONS = !"false".equals(System.getProperty("polyphony.singleRegionPauses"));
    /** Reaching over more sections than this stops all regions instead. */
    private static final int MAX_SECTIONS = 64;
    /** Whether the owner is a background thread. */
    private static volatile boolean background;

    // Everything below belongs to the owner.
    private static int depth;
    /** Whether the owner did something since {@link #beginTask} that all regions have to stand still for. */
    private static boolean neededAll;
    /** Regions the owner was in or asked for since {@link #beginTask}. */
    private static java.util.Set<ThreadedRegion<TickRegionData, TickRegionSectionData>> touched = newRegionSet();
    /** Regions the owner stopped one by one while the others go on. */
    private static final java.util.Set<Object> OWNED = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    private static long ticketIds;
    /** Regions taken out of scheduling until the outermost run ends. A region that is held cannot be merged away or split under us. */
    private static final List<ThreadedRegion<TickRegionData, TickRegionSectionData>> HELD = new ArrayList<>();
    private static final List<Ticket> TICKETS = new ArrayList<>();
    /** The current region of an owner that has no field for it: the startup thread. */
    private static @Nullable ThreadedRegion<TickRegionData, TickRegionSectionData> otherThreadRegion;
    /** The region whose tick the owner was in when it became the main thread. */
    private static @Nullable ThreadedRegion<TickRegionData, TickRegionSectionData> ownRegion;

    private MainThread() {}

    /** Whether this plugin was not written for region threading, so its code needs {@link #run}. */
    public static boolean isLegacy(final @Nullable Plugin plugin) {
        return plugin != null && LegacyPlugins.isLegacy(plugin.getPluginMeta());
    }

    /** Whether any loaded plugin is legacy. */
    public static boolean isActive() {
        return LegacyPlugins.any();
    }

    /**
     * Whether the current thread is the main thread right now. Such a thread passes every thread check, so if it was only in its own region
     * until now, this stops all others first.
     */
    public static boolean isCurrent() {
        if (!isOwner()) {
            return false;
        }
        neededAll = true;
        if (shared) {
            makeAlone();
        }
        return true;
    }

    private static void makeAlone() {
        neededAll = true;
        final long asked = System.nanoTime();
        TickGate.makeAlone();
        shared = false;
        PauseStats.stoppedAll(asked);
    }

    /**
     * Whether the current thread is the main thread and may touch this region of a world. Stops only that region if the others still tick.
     */
    public static boolean reach(final ServerLevel level, final int chunkX, final int chunkZ) {
        if (!isOwner()) {
            return false;
        }
        if (shared && !isInOwnRegion(level, chunkX, chunkZ) && own(level, chunkX, chunkZ) == null) {
            makeAlone();
        }
        return true;
    }

    /** {@link #reach} for all chunks from one corner to the other. */
    public static boolean reach(final ServerLevel level, final int fromChunkX, final int fromChunkZ, final int toChunkX, final int toChunkZ) {
        if (!isOwner()) {
            return false;
        }
        if (!shared) {
            return true;
        }
        final int shift = level.regioniser.sectionChunkShift;
        final int fromX = fromChunkX >> shift, fromZ = fromChunkZ >> shift, toX = toChunkX >> shift, toZ = toChunkZ >> shift;
        if ((toX - fromX + 1L) * (toZ - fromZ + 1L) > MAX_SECTIONS) {
            makeAlone();
            return true;
        }
        for (int z = fromZ; z <= toZ; z++) {
            for (int x = fromX; x <= toX; x++) {
                reach(level, x << shift, z << shift);
            }
        }
        return true;
    }

    /** {@link #reach} for the region an entity is in. */
    public static boolean reach(final net.minecraft.world.entity.Entity entity) {
        if (!isOwner()) {
            return false;
        }
        if (shared && !isInOwnRegion(entity) && own(entity) == null) {
            makeAlone();
        }
        return true;
    }

    /** Stops the region at this chunk, or returns null if there is none or it cannot be had alone. */
    private static @Nullable ThreadedRegion<TickRegionData, TickRegionSectionData> own(final ServerLevel level, final int chunkX, final int chunkZ) {
        for (int tries = 0; tries < 8; tries++) {
            // the others may merge and split meanwhile, only a region that stands still stays what it is
            final ThreadedRegion<TickRegionData, TickRegionSectionData> region = level.regioniser.getRegionAtSynchronised(chunkX, chunkZ);
            if (region == null) {
                return null;
            }
            touched.add(region);
            if (isOwned(region)) {
                return region;
            }
            final long asked = PauseStats.ENABLED ? System.nanoTime() : 0L;
            if (!TickGate.hold(region)) {
                if (!region.tryMarkTicking(() -> false)) {
                    if (region.isDead()) {
                        continue;
                    }
                    return null; // waits to be merged into another one
                }
                HELD.add(region);
            }
            OWNED.add(region);
            if (PauseStats.ENABLED) {
                PauseStats.Totals.add("one more region", asked, System.nanoTime(), System.nanoTime());
            }
            if (level.regioniser.getRegionAtSynchronised(chunkX, chunkZ) == region) {
                return region;
            }
        }
        return null;
    }

    private static @Nullable ThreadedRegion<TickRegionData, TickRegionSectionData> own(final net.minecraft.world.entity.Entity entity) {
        for (int tries = 0; tries < 8; tries++) {
            if (!(entity.level() instanceof ServerLevel level)) {
                return null;
            }
            final int chunkX = entity.chunkPosition().x();
            final int chunkZ = entity.chunkPosition().z();
            final ThreadedRegion<TickRegionData, TickRegionSectionData> region = own(level, chunkX, chunkZ);
            if (region == null) {
                return null;
            }
            // it may have moved on before its region stood still
            if (entity.level() == level && entity.chunkPosition().x() == chunkX && entity.chunkPosition().z() == chunkZ) {
                return region;
            }
        }
        return null;
    }

    private static boolean isOwned(final ThreadedRegion<TickRegionData, TickRegionSectionData> region) {
        return OWNED.contains(region) || region == ownRegion;
    }

    /** {@link #isCurrent} for code that does not touch anything outside of the current region. */
    public static boolean isOwner() {
        final Thread thread = Thread.currentThread();
        // the last check is for a role that came back between the first two
        return owner == thread || lender == thread && awaitReturn(thread) || owner == thread;
    }

    private static boolean awaitReturn(final Thread thread) {
        while (owner != thread) {
            if (lender != thread) {
                return owner == thread;
            }
            LockSupport.parkNanos(50_000L);
        }
        return true;
    }

    static @Nullable Thread owner() {
        return owner;
    }

    // ---- region ticks

    /** @param region what is about to tick, null for the global region */
    public static void beginTick(final @Nullable TickRegionData region) {
        TickGate.beginTick(region == null ? null : region.region);
        ((TickThreadRunner) Thread.currentThread()).compatInTick = true;
    }

    public static void endTick(final @Nullable TickRegionData region) {
        ((TickThreadRunner) Thread.currentThread()).compatInTick = false;
        TickGate.endTick(region == null ? null : region.region);
    }

    /** Called by region ticks between two entities or block entities, so legacy code does not wait for a whole tick. */
    public static void safePoint() {
        if (!isOwner()) {
            TickGate.safePoint(TickRegionScheduler.getCurrentRegion());
        }
    }

    // ---- legacy code

    /** Pauses all regions and runs the task as the main thread. Reentrant. Callable from region, global and other server threads. */
    public static void run(final Runnable task) {
        run(task, task);
    }

    /** {@link #run} for something that takes a lock which plugin code may hold too. A background thread also has to become the main thread first. */
    public static void runLocked(final Object source, final Runnable task) {
        if (!isActive() || isOwner()) {
            task.run();
        } else if (Thread.currentThread() instanceof TickThread) {
            run(source, task);
        } else {
            callFromBackground(() -> {
                task.run();
                return null;
            });
        }
    }

    /** @param source what the pause is for, a name or an object of the class that asks for it. Only used by {@link PauseStats}. */
    public static void run(final Object source, final Runnable task) {
        call(source, () -> {
            task.run();
            return null;
        });
    }

    public static <T> T call(final Supplier<T> task) {
        return call(task, task);
    }

    /** {@link #run} for a listener in the middle of a region tick, about something in that region. The other regions go on if possible. */
    public static void runInOwnRegion(final Object source, final Runnable task) {
        if (!OWN_REGION_EVENTS || isOwner() || !TickGate.isInRegionTick()) {
            runOutside(source, task);
            return;
        }
        final long asked = System.nanoTime();
        TickGate.enterShared();
        PauseStats.entered(PauseStats.OWN_REGION, source, asked);
        shared = true;
        own(() -> {
            task.run();
            return null;
        }, true);
    }

    /**
     * {@link #run} for plugin tasks between the steps of the global tick. All regions go on, and only those that the tasks touch stop.
     */
    public static void runTasks(final Object source, final Runnable task) {
        runTasks(source, List.of(), task);
    }

    private static java.util.Set<ThreadedRegion<TickRegionData, TickRegionSectionData>> newRegionSet() {
        return java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    }

    /** The regions that a plugin task touched last time, by class or name. It will most likely touch them again. */
    private static final java.util.Map<Object, java.util.Set<ThreadedRegion<TickRegionData, TickRegionSectionData>>> TOUCHED = java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    /** What to stop before the task starts, so that it does not find these regions in the middle of an event. */
    public static java.util.Collection<ThreadedRegion<TickRegionData, TickRegionSectionData>> expectedRegions(final @Nullable Object key) {
        final var last = key == null ? null : TOUCHED.get(key);
        if (last == null) {
            return List.of();
        }
        return last.stream().filter(region -> !region.isDead()).toList();
    }

    /** Whether nothing more has to be stopped for this task than what is already. */
    public static boolean hasExpectedRegions(final @Nullable Object key) {
        return !shared || expectedRegions(key).stream().allMatch(MainThread::isOwned);
    }

    /** Remembers for the next time what the task touched since {@link #beginTask}. */
    public static void endTask(final @Nullable Object key) {
        if (key == null) {
            return;
        }
        if (touched.isEmpty()) {
            TOUCHED.remove(key);
        } else {
            TOUCHED.put(key, touched);
            touched = newRegionSet();
        }
    }

    public static void runTasks(final Object source, final java.util.Collection<ThreadedRegion<TickRegionData, TickRegionSectionData>> first, final Runnable task) {
        if (!SINGLE_REGIONS || isOwner() || TickGate.isInRegionTick() || !canShareFromOutside()) {
            run(source, task);
            return;
        }
        final long asked = System.nanoTime();
        final java.util.Set<Object> parked = TickGate.enterSharedFromOutside(first);
        PauseStats.entered(PauseStats.NO_REGION, source, asked);
        shared = true;
        own(() -> {
            for (final var region : first) {
                if (parked.contains(region)) {
                    OWNED.add(region);
                } else if (region.tryMarkTicking(() -> false)) {
                    HELD.add(region);
                    OWNED.add(region);
                } // else it died or waits to be merged since we looked
            }
            task.run();
            return null;
        }, true);
    }

    /** Not while the server starts or stops: nothing ticks then, or not reliably. */
    private static boolean canShareFromOutside() {
        return Thread.currentThread() instanceof TickThreadRunner runner ? runner.compatInTick : !(Thread.currentThread() instanceof TickThread);
    }

    /** What needed all regions to stand still when it last ran outside of a region. */
    private static final java.util.Set<Object> NEED_ALL = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * Runs plugin code like {@link #run}, but only stops the regions it touches. In a region tick it starts in that region, elsewhere in none.
     *
     * @param source what this is for. What needed all regions once starts with a pause of all the next time, unless it is in a region.
     */
    public static void runSharing(final Object source, final Runnable task) {
        if (SINGLE_REGIONS && !isOwner() && TickGate.isInRegionTick()) {
            runInOwnRegion(source, task);
        } else {
            runOutside(source, task);
        }
    }

    private static void runOutside(final Object source, final Runnable task) {
        if (!SINGLE_REGIONS || isOwner() || TickGate.isInRegionTick() || !canShareFromOutside()) {
            run(source, task);
            return;
        }
        final Object key = source instanceof String ? source : source.getClass();
        final boolean all = NEED_ALL.contains(key);
        final Runnable remembering = () -> {
            beginTask();
            try {
                task.run();
            } finally {
                endTask(key);
                if (neededAll != all) {
                    if (neededAll) NEED_ALL.add(key); else NEED_ALL.remove(key);
                }
            }
        };
        if (all) {
            run(source, remembering);
        } else {
            runTasks(source, expectedRegions(key), remembering);
        }
    }

    /** From here on {@link #neededAll} is about one plugin task. */
    public static void beginTask() {
        neededAll = false;
        touched = newRegionSet();
    }

    /** Whether the plugin task needed all regions to stand still, so that next time it better starts like that. */
    public static boolean neededAll() {
        return neededAll;
    }

    private static <T> T call(final Object source, final Supplier<T> task) {
        if (isOwner()) {
            final Context before = context();
            depth++;
            try {
                return task.get();
            } finally {
                depth--;
                restore(before);
            }
        }

        final long asked = System.nanoTime();
        final boolean gate = TickGate.enter();
        PauseStats.entered(PauseStats.ALL_REGIONS, source, asked);
        return own(task, gate);
    }

    private static <T> T own(final Supplier<T> task, final boolean entered) {
        owner = Thread.currentThread();
        depth = 1;
        final Context before = context();
        ownRegion = before.region;
        try {
            return task.get();
        } finally {
            LENDING.lock(); // a background thread that borrowed the role has to be done before it ends
            try {
                restore(before);
                background = false;
                release();
            } finally {
                PauseStats.left();
                depth = 0;
                shared = false;
                ownRegion = null;
                OWNED.clear();
                owner = null;
                if (entered) {
                    TickGate.leave();
                }
                LENDING.unlock();
            }
        }
    }

    /** Wakes the thread that waits in plugin code as the main thread. While it lends its role, it is the lender and not the owner. */
    static void unpark() {
        LockSupport.unpark(owner);
        LockSupport.unpark(lender);
        LockSupport.unpark(owner); // it may have got the role back between the two
    }

    // ---- background threads

    /** A background thread did something that needs {@link #callFromBackground}. An error like any other if nobody handles it. */
    static final class NeedsPause extends IllegalStateException {
        NeedsPause(final String reason) {
            super(reason);
        }
    }

    /**
     * Called for a failed check. Paper lets a plugin's own thread do much more, such as a scoreboard that reads the health of players.
     * Region threads stay strict, there the check finds real mistakes.
     *
     * @return whether to go on
     */
    public static boolean allowsFromBackground(final String reason) {
        if (!isBackground()) {
            return false;
        }
        if (ThreadChecks.READS.contains(reason)) {
            return true;
        }
        if (ThreadChecks.CHANGES.contains(reason)) {
            throw new NeedsPause(reason);
        }
        return false;
    }

    /** Whether Paper refuses this to the background thread that has the regions paused right now. */
    public static boolean refusesBackground(final String reason) {
        return background && owner == Thread.currentThread() && !ThreadChecks.CHANGES.contains(reason) && !ThreadChecks.READS.contains(reason);
    }

    /** Whether this is no thread of the server's ticks while legacy plugins are around, so probably one of theirs. */
    public static boolean isBackground() {
        return !(Thread.currentThread() instanceof TickThread) && isActive() && !isCurrent();
    }

    /** Whether plugins should see this thread as the main thread. Not so for a background thread that only has the regions paused. */
    public static boolean isPrimary() {
        return isOwner() && !background;
    }

    /**
     * Pauses all regions for a background thread. It may touch everything like the main thread, but it is still refused what Paper refuses
     * to a background thread. If the main thread is waiting for something in plugin code, maybe for this very thread, it lends its role.
     */
    static <T> T callFromBackground(final Supplier<T> task) {
        if (isCurrent()) {
            return task.get();
        }
        final String plugin = PauseStats.callingPlugin();
        final long asked = System.nanoTime();
        // Without a wait at first: a plugin whose main thread waits for this one may make thousands of calls here.
        long wait = 0L;
        while (!TickGate.tryEnter(wait)) {
            wait = Math.min(Math.max(wait * 2, LOOK_AGAIN_NANOS), LOOK_AGAIN_MAX_NANOS);
            final Thread main = owner;
            if (main != null && waitsInPlugin(main) && LENDING.tryLock()) {
                try {
                    lender = main;
                    if (owner == main) {
                        owner = Thread.currentThread();
                        // It may have woken up before it lost the role and be in the middle of something. If it still waits in plugin code
                        // now, it cannot do anything to the server until it has the role back.
                        if (waitsInPlugin(main)) {
                            return borrow(main, task);
                        }
                        owner = main;
                    }
                } finally {
                    lender = null;
                    LENDING.unlock();
                }
            }
        }
        background = true;
        PauseStats.entered(PauseStats.ALL_REGIONS, "background thread", asked);
        try {
            return own(() -> {
                PauseStats.begin(plugin);
                return task.get();
            }, true);
        } finally {
            background = false;
        }
    }

    private static <T> T borrow(final Thread main, final Supplier<T> task) {
        final boolean wasBackground = background;
        final int previousDepth = depth;
        final ThreadedRegion<TickRegionData, TickRegionSectionData> previousRegion = otherThreadRegion;
        owner = Thread.currentThread();
        background = true;
        otherThreadRegion = null;
        try {
            if (shared && ownRegion != null) {
                makeAlone(); // for the main thread, which stands still in its tick
            }
            return task.get(); // regions it takes stay held until the main thread is done
        } finally {
            otherThreadRegion = previousRegion;
            depth = previousDepth;
            background = wasBackground;
            owner = main;
        }
    }

    private static boolean waitsInPlugin(final Thread thread) {
        final Thread.State state = thread.getState();
        if (state != Thread.State.WAITING && state != Thread.State.TIMED_WAITING && state != Thread.State.BLOCKED) {
            return false;
        }
        for (final StackTraceElement frame : thread.getStackTrace()) {
            final String name = frame.getClassName();
            // Internals only stands in for what the plugin called, such as Thread.join
            if (!name.startsWith("java.") && !name.startsWith("jdk.") && !name.startsWith("sun.") && !name.equals(Internals.class.getName())) {
                // waiting inside the server, for a chunk for example, ends by itself and must not be disturbed
                return !name.startsWith("net.minecraft.") && !name.startsWith("ca.spottedleaf.") && !name.startsWith("io.canvasmc.") && !CallSites.isApi(name);
            }
        }
        return false;
    }

    /** What Paper hands over to the main thread, such as loading a chunk, while a background thread has the role. */
    public static <T> T asPrimary(final Supplier<T> task) {
        if (!background || !isCurrent()) {
            return task.get();
        }
        background = false;
        try {
            return task.get();
        } finally {
            background = true;
        }
    }

    // ---- the server as an executor

    /** Runs the task now if this is the main thread, otherwise with the next global tick. There a failing task is only logged, as in vanilla. */
    public static void execute(final Runnable task) {
        if (isPrimary()) {
            task.run();
        } else {
            RegionizedServer.getInstance().addTask(() -> {
                try {
                    run(task);
                } catch (final Exception thrown) {
                    LOGGER.error("Error executing task on Server", thrown);
                    if (net.minecraft.util.thread.BlockableEventLoop.isNonRecoverable(thrown)) {
                        throw thrown;
                    }
                }
            });
        }
    }

    public static <T> java.util.concurrent.CompletableFuture<T> submit(final Supplier<T> task) {
        return isCurrent()
            ? java.util.concurrent.CompletableFuture.completedFuture(asPrimary(task))
            : java.util.concurrent.CompletableFuture.supplyAsync(task, MainThread::execute);
    }

    /** Runs the task as the main thread and waits for its result. A tick thread becomes the main thread itself, waiting for another one could hang. */
    public static <T> T await(final Supplier<T> task) {
        return Thread.currentThread() instanceof TickThread ? call(task) : submit(task).join();
    }

    /**
     * Whether a region tick is about to reach out of its region, for example for an entity that a plugin made very fast. Folia calls that an
     * error, on Paper it is normal. With legacy plugins around, the caller does it inside {@link #call} instead.
     */
    public static boolean reachesOut(final ServerLevel level, final AABB box) {
        return canPause() && !TickThread.isTickThreadFor(level, box);
    }

    public static boolean reachesOut(final ServerLevel level, final int chunkX, final int chunkZ) {
        return canPause() && !TickThread.isTickThreadFor(level, chunkX, chunkZ);
    }

    private static boolean canPause() {
        return Thread.currentThread() instanceof TickThreadRunner runner && runner.compatInTick && !isOwner() && isActive();
    }

    // ---- switching regions

    /**
     * Switches the main thread to the region owning {@code target}, creating the region if nothing is loaded there. Always pair with
     * {@link #exit} in a finally block. Does nothing and returns null if the current thread is not the main thread.
     *
     * @param target a Bukkit or NMS entity, block, block state, chunk, location, inventory holder or world. Null means the global region.
     * @return what {@link #exit} needs to switch back
     */
    public static @Nullable Object enter(final @Nullable Object target) {
        if (!isOwner() || shared && isInOwnRegion(target)) {
            return null;
        }
        return switch (target) {
            case null -> enterGlobal();
            case CraftEntity entity -> enterEntity(entity.getHandleRaw());
            case net.minecraft.world.entity.Entity entity -> enterEntity(entity);
            case CraftBlock block -> block.getLevel() instanceof ServerLevel level ? enterBlock(level, block.getPosition()) : null;
            case ServerLevel level -> enterWorld(level);
            case Location location -> location.isWorldLoaded() && location.getWorld() != null ? enter(location.getWorld(), location.getBlockX(), location.getBlockZ()) : null;
            // Written by a plugin: asking it for its place would run plugin code, and whatever it calls switches by itself
            case Object own when own.getClass().getClassLoader() instanceof ConfiguredPluginClassLoader -> null;
            case org.bukkit.block.Block block -> enter(block.getWorld(), block.getX(), block.getZ());
            case org.bukkit.block.BlockState state -> state.isPlaced() ? enter(state.getWorld(), state.getX(), state.getZ()) : null;
            case org.bukkit.Chunk chunk -> enterChunk(level(chunk.getWorld()), chunk.getX(), chunk.getZ());
            case org.bukkit.World world -> enterWorld(level(world));
            case BlockEntity entity -> entity.getLevel() instanceof ServerLevel level ? enterBlock(level, entity.getBlockPos()) : null;
            case ChunkAccess chunk -> chunk instanceof net.minecraft.world.level.chunk.LevelChunk full && full.getLevel() instanceof ServerLevel level ? enterChunk(level, chunk.getPos().x(), chunk.getPos().z()) : null;
            case org.bukkit.inventory.InventoryView view -> enter(view.getPlayer());
            case org.bukkit.inventory.Inventory inventory -> {
                final Location location = inventory.getLocation();
                yield location == null ? null : enter(location);
            }
            case org.bukkit.block.DoubleChest chest -> enter(chest.getLocation());
            default -> null; // not tied to a place
        };
    }

    /** {@link #enter} for a position in a Bukkit world. */
    public static @Nullable Object enter(final org.bukkit.World world, final int blockX, final int blockZ) {
        return enterChunk(level(world), blockX >> 4, blockZ >> 4);
    }

    /** Remembers the current region, for code that switches on the way without switching back. */
    public static @Nullable Object mark() {
        return isOwner() ? context() : null;
    }

    public static void exit(final @Nullable Object previous) {
        if (previous != null) {
            restore((Context) previous);
        }
    }

    /** Only for what is quick to find out. Everything else counts as outside. */
    private static boolean isInOwnRegion(final @Nullable Object target) {
        return switch (target) {
            case CraftEntity entity -> isInOwnRegion(entity.getHandleRaw());
            case net.minecraft.world.entity.Entity entity -> isInOwnRegion(entity.level(), entity.chunkPosition().x(), entity.chunkPosition().z());
            case CraftBlock block -> block.getLevel() instanceof ServerLevel level && isInOwnRegion(level, block.getX() >> 4, block.getZ() >> 4);
            case Location location -> location.isWorldLoaded() && isInOwnRegion(level(location.getWorld()), location.getBlockX() >> 4, location.getBlockZ() >> 4);
            case org.bukkit.craftbukkit.CraftChunk chunk -> isInOwnRegion(level(chunk.getWorld()), chunk.getX(), chunk.getZ());
            case null, default -> false;
        };
    }

    private static boolean isInOwnRegion(final net.minecraft.world.level.@Nullable Level level, final int chunkX, final int chunkZ) {
        final ThreadedRegion<TickRegionData, TickRegionSectionData> region = TickRegionScheduler.getCurrentRegion();
        return region != null && region.regioniser.world == level && region.regioniser.getRegionAtUnsynchronised(chunkX, chunkZ) == region;
    }

    private static @Nullable ServerLevel level(final org.bukkit.World world) {
        return world instanceof CraftWorld craft ? craft.getHandle() : null;
    }

    private static @Nullable Object enterBlock(final ServerLevel level, final BlockPos pos) {
        return enterChunk(level, pos.getX() >> 4, pos.getZ() >> 4);
    }

    private static @Nullable Object enterEntity(final net.minecraft.world.entity.Entity entity) {
        if (!(entity.level() instanceof ServerLevel level)) {
            return null;
        }
        if (shared) {
            final ThreadedRegion<TickRegionData, TickRegionSectionData> one = own(entity);
            if (one != null) {
                return enterRegion(one);
            }
            makeAlone();
        }
        final RegionizedWorldData current = TickRegionScheduler.getCurrentRegionizedWorldData();
        if (current != null && current.world == level && current.hasEntity(entity)) {
            return null;
        }
        return enterChunk(level, entity.chunkPosition().x(), entity.chunkPosition().z());
    }

    /** World-wide calls work from any region of that world, so stay if possible. */
    private static @Nullable Object enterWorld(final @Nullable ServerLevel level) {
        if (level == null || !isCurrent()) {
            return null;
        }
        final ThreadedRegion<TickRegionData, TickRegionSectionData> current = TickRegionScheduler.getCurrentRegion();
        if (current != null && current.regioniser.world == level) {
            return null;
        }
        final ThreadedRegion<TickRegionData, TickRegionSectionData> any = anyRegion(level);
        if (any != null) {
            return enterRegion(any);
        }
        final BlockPos spawn = level.getRespawnData().pos();
        return enterBlock(level, level.getRespawnData().dimension() == level.dimension() ? spawn : BlockPos.ZERO);
    }

    private static @Nullable ThreadedRegion<TickRegionData, TickRegionSectionData> anyRegion(final ServerLevel level) {
        for (final var region : HELD) {
            if (region.regioniser.world == level && !region.isDead()) {
                return region;
            }
        }
        final List<ThreadedRegion<TickRegionData, TickRegionSectionData>> regions = new ArrayList<>(1);
        level.regioniser.computeForAllRegionsUnsynchronised(region -> {
            if (regions.isEmpty()) {
                regions.add(region);
            }
        });
        return regions.isEmpty() ? null : regions.getFirst();
    }

    /** Switches to a chunk of a world. For server code that already works with chunk positions. */
    public static @Nullable Object enterChunk(final @Nullable ServerLevel level, final int chunkX, final int chunkZ) {
        if (level == null || !isOwner() || shared && isInOwnRegion(level, chunkX, chunkZ)) {
            return null;
        }
        if (shared) {
            final ThreadedRegion<TickRegionData, TickRegionSectionData> one = own(level, chunkX, chunkZ);
            if (one != null) {
                return enterRegion(one);
            }
            makeAlone();
        }
        ThreadedRegion<TickRegionData, TickRegionSectionData> region = level.regioniser.getRegionAtUnsynchronised(chunkX, chunkZ);
        if (region == null) {
            // A ticket without a load level creates the chunk holder, and with it the region, but loads nothing.
            final Ticket ticket = new Ticket(level, chunkX, chunkZ, ++ticketIds);
            final ChunkHolderManager chunks = level.moonrise$getChunkTaskScheduler().chunkHolderManager;
            chunks.addTicketAtLevel(Tickets.KEEP_REGION, chunkX, chunkZ, ChunkHolderManager.MAX_TICKET_LEVEL, ticket.id);
            asPrimary(() -> {
                chunks.processTicketUpdates(chunkX, chunkZ);
                return null;
            });
            TICKETS.add(ticket);
            region = level.regioniser.getRegionAtUnsynchronised(chunkX, chunkZ);
            if (region == null) {
                throw new IllegalStateException("Could not create a region at chunk " + chunkX + ", " + chunkZ + " in " + level.dimension());
            }
        }
        return enterRegion(region);
    }

    private static @Nullable Object enterRegion(final ThreadedRegion<TickRegionData, TickRegionSectionData> region) {
        if (region == TickRegionScheduler.getCurrentRegion()) {
            return null;
        }
        final Context before = context();
        // False if a paused tick has it, or if it waits to be merged into a region that is held. Both keep it alive just as well.
        if (region.tryMarkTicking(() -> false)) {
            HELD.add(region);
        }
        set(region, region.getData().getRegionSchedulingHandle());
        return before;
    }

    private static @Nullable Object enterGlobal() {
        if (TickRegionScheduler.getCurrentRegion() == null) {
            return null;
        }
        if (shared && !(ownRegion == null && Thread.currentThread() instanceof TickThreadRunner)) {
            makeAlone(); // the global region ticks by itself
        }
        final Context before = context();
        set(null, RegionizedServer.getGlobalTickData());
        return before;
    }

    private static Context context() {
        return new Context(TickRegionScheduler.getCurrentRegion(), TickRegionScheduler.getCurrentTickingTask());
    }

    private static void restore(final Context context) {
        set(context.region, context.task);
    }

    private static void set(final @Nullable ThreadedRegion<TickRegionData, TickRegionSectionData> region, final @Nullable SchedulableTick task) {
        switch (Thread.currentThread()) {
            case TickThreadRunner runner -> {
                runner.currentTickingRegion = region;
                runner.currentTickingWorldRegionizedData = region == null ? null : region.regioniser.world.worldRegionData.get();
                runner.currentTickingTask = task;
            }
            case RegionShutdownThread shutdown -> shutdown.shuttingDown = region;
            default -> otherThreadRegion = region;
        }
    }

    /** Gives every region back to the scheduler. Merges and splits that were put off happen here. */
    private static void release() {
        for (final Ticket ticket : TICKETS) {
            guarded(() -> ticket.world.moonrise$getChunkTaskScheduler().chunkHolderManager.removeTicketAtLevel(Tickets.KEEP_REGION, ticket.chunkX, ticket.chunkZ, ChunkHolderManager.MAX_TICKET_LEVEL, ticket.id));
        }
        TICKETS.clear();
        for (final var region : HELD) {
            guarded(region::markNotTicking);
        }
        HELD.clear();
    }

    /** One region that cannot be given back, for example in a world that was just unloaded, must not keep the others from ticking. */
    private static void guarded(final Runnable step) {
        try {
            step.run();
        } catch (final Throwable thrown) {
            LOGGER.error("Could not give a region back to the scheduler", thrown);
        }
    }

    // ---- for the server's own lookups

    /** The current region if the main thread is not a region thread. */
    public static @Nullable ThreadedRegion<TickRegionData, TickRegionSectionData> otherThreadRegion() {
        return isOwner() ? otherThreadRegion : null;
    }

    /** Region data of this world for main thread code that is in another world or in none. */
    public static @Nullable RegionizedWorldData anyWorldData(final ServerLevel level) {
        // Plugins such as BKCommonLib make a world without calling its constructor, only to create entities and look at them
        if (level.regioniser == null || !isCurrent()) {
            return null;
        }
        final Object before = enterWorld(level);
        try {
            return TickRegionScheduler.getCurrentRegionizedWorldData();
        } finally {
            exit(before);
        }
    }

    /**
     * Runs one waiting chunk task of any region in this world. While the main thread waits for a chunk nobody else runs these, and
     * loading a chunk can depend on chunks of a neighbouring region.
     */
    public static boolean runChunkTask(final ServerLevel level) {
        return asPrimary(() -> runChunkTask0(level));
    }

    private static boolean runChunkTask0(final ServerLevel level) {
        if (level.taskQueueRegionData.executeGlobalChunkTask()) {
            return true;
        }
        final List<ThreadedRegion<TickRegionData, TickRegionSectionData>> regions = new ArrayList<>();
        level.regioniser.computeForAllRegionsUnsynchronised(regions::add);
        final ChunkHolderManager chunks = level.moonrise$getChunkTaskScheduler().chunkHolderManager;
        for (final var region : regions) {
            // A task may only note that a chunk is done. The last step then waits in the data of its region, which does not tick now.
            final boolean hasTasks = !region.isDead() && region.getData().getTaskQueueData().hasTasks();
            if (region.isDead() || !hasTasks && !region.getData().getHolderManagerRegionData().compat$hasPendingFullUpdate()) {
                continue;
            }
            final Object before = enterRegion(region);
            try {
                final boolean ran = hasTasks && region.getData().getTaskQueueData().executeChunkTask();
                if (chunks.processTicketUpdates() || ran) {
                    return true;
                }
            } finally {
                exit(before);
            }
        }
        return false;
    }
}

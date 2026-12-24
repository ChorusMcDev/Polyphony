package io.canvasmc.canvas.compat;

import io.papermc.paper.threadedregions.RegionShutdownThread;
import io.papermc.paper.threadedregions.RegionizedServer;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import io.papermc.paper.threadedregions.TickRegionScheduler.TickThreadRunner;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import org.jspecify.annotations.Nullable;

/**
 * Lets either any number of region ticks run, or one piece of legacy code.
 *
 * <p>There are two ways to be alone. An event listener is called in the middle of a tick, so it may run as soon as all other ticks are
 * finished or are waiting to call a listener too. Waiting for them to finish would hang when two ticks do it at once. Everything else,
 * such as scheduled tasks and commands, must not see a tick that is only half done and waits until there is none.
 *
 * <p>A listener that stays in its own region does not even need that: it only takes the gate {@link #enterShared shared}, so no other
 * legacy code runs but the other regions go on. {@link #makeAlone} stops them when it turns out to need more.
 *
 * <p>Whoever has the gate shared can also {@link #hold} single regions. Only one thread has the gate and a region never waits for another
 * one, so nobody can wait in a circle.
 */
final class TickGate {
    private static final ReentrantLock LOCK = new ReentrantLock();
    private static final Condition CHANGED = LOCK.newCondition();

    private static int ticks;
    private static int ticksWaiting;
    private static int othersWaiting;
    private static boolean taken;
    /** Whether the ticks go on although the gate is taken. */
    private static boolean shared;
    /** Ticks that wait to take the gate shared. They stand still like the other waiting ones, but nobody has to stop for them. */
    private static int ticksWaitingShared;
    /** Read by ticks at their safe points without taking the lock. */
    private static volatile boolean wanted;

    /** The regions in the middle of a tick, apart from the ones in {@link #PARKED}. */
    private static final Set<Object> RUNNING = Collections.newSetFromMap(new IdentityHashMap<>());
    /** Regions whose tick stands still at a safe point or waits for the gate. It cannot go on before the gate is free again. */
    private static final Set<Object> PARKED = Collections.newSetFromMap(new IdentityHashMap<>());
    /** Those of {@link #PARKED} that are at a safe point, not in the middle of something such as an event. */
    private static final Set<Object> AT_SAFE_POINT = Collections.newSetFromMap(new IdentityHashMap<>());
    /** Regions the one with the shared gate has for itself. They stay here until {@link #leave}. */
    private static final Set<Object> LOCKED = Collections.newSetFromMap(new IdentityHashMap<>());
    /** What {@link #hold} and {@link #enterSharedFromOutside} wait for. */
    private static final List<Set<Object>> WANTED = new ArrayList<>();
    /** All of {@link #WANTED} together, never changed but replaced, so ticks can look at it without the lock. */
    private static volatile Set<Object> wantedRegions = Set.of();
    /** The one with the shared gate waits to be alone. */
    private static boolean aloneWaiting;
    /** Whether the tick of the one with the shared gate counts in {@link #ticks}. */
    private static boolean ownerTicks;
    /** Threads in no region that wait for the shared gate, mostly the global tick. They go first, or many busy regions could keep them out. */
    private static int globalWaiting;

    private TickGate() {}

    /** @param region the region that is about to tick, null for the global one */
    static void beginTick(final @Nullable Object region) {
        LOCK.lock();
        try {
            awaitTick(region);
            ticks++;
            if (region != null) {
                RUNNING.add(region);
            }
        } finally {
            LOCK.unlock();
        }
    }

    private static void awaitTick(final @Nullable Object region) {
        while (taken && !shared || wanted || region != null && (wantedRegions.contains(region) || LOCKED.contains(region))) {
            CHANGED.awaitUninterruptibly();
        }
    }

    static void endTick(final @Nullable Object region) {
        LOCK.lock();
        try {
            ticks--;
            RUNNING.remove(region);
            changed();
        } finally {
            LOCK.unlock();
        }
    }

    static void safePoint(final @Nullable Object region) {
        if (!wanted && (region == null || !wantedRegions.contains(region))) {
            return;
        }
        LOCK.lock();
        try {
            ticks--;
            park(region);
            if (region != null) {
                AT_SAFE_POINT.add(region);
            }
            changed();
            awaitTick(region);
            AT_SAFE_POINT.remove(region);
            unpark(region);
            ticks++;
        } finally {
            LOCK.unlock();
        }
    }

    private static void park(final @Nullable Object region) {
        if (region != null) {
            RUNNING.remove(region);
            PARKED.add(region);
        }
    }

    private static void unpark(final @Nullable Object region) {
        if (region != null) {
            PARKED.remove(region);
            RUNNING.add(region);
        }
    }

    /**
     * Stops a single region for the one that has the gate shared, until {@link #leave}.
     *
     * @return whether its tick has only been stopped on the way. Otherwise it is between two ticks and has to be marked as ticking.
     */
    static boolean hold(final Object region) {
        LOCK.lock();
        try {
            if (RUNNING.contains(region)) {
                final Set<Object> one = want(List.of(region));
                changed();
                while (RUNNING.contains(region)) {
                    CHANGED.awaitUninterruptibly();
                }
                unwant(one);
            }
            LOCKED.add(region);
            final boolean parked = PARKED.contains(region);
            if (PauseStats.ENABLED && parked && !AT_SAFE_POINT.contains(region)) {
                PauseStats.Totals.add("reached into an event", 0L, 0L, 0L);
            }
            return parked;
        } finally {
            LOCK.unlock();
        }
    }

    /** @return whether {@link #leave} has to be called */
    static boolean enter() {
        final boolean inTick = isInRegionTick();
        final Object region = inTick ? TickRegionScheduler.getCurrentRegion() : null;
        final boolean globalTick = !inTick && Thread.currentThread() instanceof TickThreadRunner runner && runner.compatInTick;
        boolean interrupted = false;
        LOCK.lock();
        try {
            if (inTick) {
                ticksWaiting++;
                park(region);
            } else {
                othersWaiting++;
                if (globalTick) {
                    ticks--; // the global tick calls legacy code between its steps, never in the middle of one
                }
            }
            changed();
            long left = Thread.currentThread() instanceof RegionShutdownThread ? TimeUnit.SECONDS.toNanos(15) : Long.MAX_VALUE;
            while (taken || (inTick ? ticks != ticksWaiting + ticksWaitingShared : ticks != 0)) {
                try {
                    left = CHANGED.awaitNanos(left);
                } catch (final InterruptedException e) {
                    // a plugin may have interrupted this thread, which must not make it skip the wait
                    interrupted = true;
                }
                if (left <= 0) {
                    break; // a region that hangs forever must not keep the server from saving and stopping
                }
            }
            if (inTick) {
                ticksWaiting--;
                unpark(region);
            } else {
                othersWaiting--;
            }
            final boolean entered = !taken;
            taken = true;
            changed();
            return entered;
        } finally {
            LOCK.unlock();
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** For a region tick only: no other legacy code runs until {@link #leave}, but the other regions do. */
    static void enterShared() {
        final Object region = TickRegionScheduler.getCurrentRegion();
        LOCK.lock();
        try {
            ticksWaitingShared++;
            park(region);
            changed();
            while (taken || globalWaiting != 0) {
                CHANGED.awaitUninterruptibly();
            }
            ticksWaitingShared--;
            unpark(region);
            taken = true;
            shared = true;
            ownerTicks = true;
        } finally {
            LOCK.unlock();
        }
    }

    private static Set<Object> want(final Collection<?> regions) {
        final Set<Object> set = Collections.newSetFromMap(new IdentityHashMap<>());
        set.addAll(regions);
        WANTED.add(set);
        updateWanted();
        return set;
    }

    private static void unwant(final Set<Object> regions) {
        WANTED.removeIf(set -> set == regions);
        updateWanted();
    }

    private static void updateWanted() {
        final Set<Object> all = Collections.newSetFromMap(new IdentityHashMap<>());
        WANTED.forEach(all::addAll);
        wantedRegions = all;
    }

    /** Whether the region is between two ticks or at a safe point, so not in the middle of an event for example. */
    private static boolean isQuiet(final Object region) {
        return !RUNNING.contains(region) && (!PARKED.contains(region) || AT_SAFE_POINT.contains(region));
    }

    /**
     * Like {@link #enterShared} for code that is in no region: the global tick between its steps, or a thread that does not tick.
     *
     * @param first regions that will be needed. They are stopped like by {@link #hold}, but as nothing runs yet, they can finish what they are at
     * @return those of them whose tick has been stopped on the way
     */
    static Set<Object> enterSharedFromOutside(final Collection<?> first) {
        final boolean globalTick = Thread.currentThread() instanceof TickThreadRunner runner && runner.compatInTick;
        LOCK.lock();
        try {
            globalWaiting++;
            if (globalTick) {
                ticks--; // like in enter, nobody has to wait for this one
            }
            final Set<Object> needed = first.isEmpty() ? Set.of() : want(first);
            changed();
            while (true) {
                if (!needed.stream().allMatch(TickGate::isQuiet)) {
                    // listeners those regions wait for go first
                    globalWaiting--;
                    changed();
                    while (!needed.stream().allMatch(TickGate::isQuiet)) {
                        CHANGED.awaitUninterruptibly();
                    }
                    globalWaiting++;
                }
                if (!taken) {
                    break;
                }
                CHANGED.awaitUninterruptibly();
            }
            final Set<Object> parked = Collections.newSetFromMap(new IdentityHashMap<>());
            if (!needed.isEmpty()) {
                for (final Object region : needed) {
                    LOCKED.add(region);
                    if (PARKED.contains(region)) {
                        parked.add(region);
                    }
                }
                unwant(needed);
            }
            globalWaiting--;
            taken = true;
            shared = true;
            ownerTicks = false;
            changed();
            return parked;
        } finally {
            LOCK.unlock();
        }
    }

    /** Stops the other regions for the one that has the gate shared. */
    static void makeAlone() {
        LOCK.lock();
        try {
            aloneWaiting = true;
            changed();
            while (ticks - (ownerTicks ? 1 : 0) != ticksWaiting + ticksWaitingShared) {
                CHANGED.awaitUninterruptibly();
            }
            aloneWaiting = false;
            shared = false;
            changed();
        } finally {
            LOCK.unlock();
        }
    }

    /** {@link #enter} for a background thread, which gives up after a while so that it can look at who has the gate. */
    static boolean tryEnter(final long nanos) {
        boolean interrupted = false;
        LOCK.lock();
        try {
            othersWaiting++;
            changed();
            long left = nanos;
            while ((taken || ticks != 0) && left > 0) {
                try {
                    left = CHANGED.awaitNanos(left);
                } catch (final InterruptedException e) {
                    interrupted = true;
                }
            }
            othersWaiting--;
            final boolean entered = !taken && ticks == 0;
            if (entered) {
                taken = true;
            }
            changed();
            return entered;
        } finally {
            LOCK.unlock();
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    static void leave() {
        LOCK.lock();
        try {
            taken = false;
            shared = false;
            LOCKED.clear();
            if (!isInRegionTick() && Thread.currentThread() instanceof TickThreadRunner runner && runner.compatInTick) {
                ticks++; // so the global tick goes on without another wait
            }
            changed();
        } finally {
            LOCK.unlock();
        }
    }

    static boolean isInRegionTick() {
        return Thread.currentThread() instanceof TickThreadRunner runner && runner.compatInTick && runner.currentTickingTask != RegionizedServer.getGlobalTickData();
    }

    private static void changed() {
        wanted = aloneWaiting || ticksWaiting + othersWaiting != 0;
        CHANGED.signalAll();
    }
}

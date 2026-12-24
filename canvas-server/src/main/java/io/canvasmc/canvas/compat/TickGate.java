package io.canvasmc.canvas.compat;

import io.papermc.paper.threadedregions.RegionShutdownThread;
import io.papermc.paper.threadedregions.RegionizedServer;
import io.papermc.paper.threadedregions.TickRegionScheduler.TickThreadRunner;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Lets either any number of region ticks run, or one piece of legacy code.
 *
 * <p>There are two ways to be alone. An event listener is called in the middle of a tick, so it may run as soon as all other ticks are
 * finished or are waiting to call a listener too. Waiting for them to finish would hang when two ticks do it at once. Everything else,
 * such as scheduled tasks and commands, must not see a tick that is only half done and waits until there is none.
 */
final class TickGate {
    private static final ReentrantLock LOCK = new ReentrantLock();
    private static final Condition CHANGED = LOCK.newCondition();

    private static int ticks;
    private static int ticksWaiting;
    private static int othersWaiting;
    private static boolean taken;
    /** Read by ticks at their safe points without taking the lock. */
    private static volatile boolean wanted;

    private TickGate() {}

    static void beginTick() {
        LOCK.lock();
        try {
            while (taken || wanted) {
                CHANGED.awaitUninterruptibly();
            }
            ticks++;
        } finally {
            LOCK.unlock();
        }
    }

    static void endTick() {
        LOCK.lock();
        try {
            ticks--;
            changed();
        } finally {
            LOCK.unlock();
        }
    }

    static void safePoint() {
        if (wanted) {
            endTick();
            beginTick();
        }
    }

    /** @return whether {@link #leave} has to be called */
    static boolean enter() {
        final boolean inTick = isInRegionTick();
        final boolean globalTick = !inTick && Thread.currentThread() instanceof TickThreadRunner runner && runner.compatInTick;
        boolean interrupted = false;
        LOCK.lock();
        try {
            if (inTick) {
                ticksWaiting++;
            } else {
                othersWaiting++;
                if (globalTick) {
                    ticks--; // the global tick calls legacy code between its steps, never in the middle of one
                }
            }
            changed();
            long left = Thread.currentThread() instanceof RegionShutdownThread ? TimeUnit.SECONDS.toNanos(15) : Long.MAX_VALUE;
            while (taken || (inTick ? ticks != ticksWaiting : ticks != 0)) {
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
            if (!isInRegionTick() && Thread.currentThread() instanceof TickThreadRunner runner && runner.compatInTick) {
                ticks++; // so the global tick goes on without another wait
            }
            changed();
        } finally {
            LOCK.unlock();
        }
    }

    private static boolean isInRegionTick() {
        return Thread.currentThread() instanceof TickThreadRunner runner && runner.compatInTick && runner.currentTickingTask != RegionizedServer.getGlobalTickData();
    }

    private static void changed() {
        wanted = ticksWaiting + othersWaiting != 0;
        CHANGED.signalAll();
    }
}

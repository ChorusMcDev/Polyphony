package io.canvasmc.canvas.region;

import io.canvasmc.canvas.WorldConfig;
import org.jspecify.annotations.NullMarked;

/**
 * How much a region that cannot keep up does without. Goes up one level at a time while the region lags and down again when it has been
 * calm for a while. If it lags again soon after going down, the next try waits twice as long, so that regions do not split and merge all the time.
 * Belongs to one region and is only used by the thread that ticks it.
 */
@NullMarked
public final class LagRelief {
    public static final int MOST = 4;

    private static final long SECOND = 1_000_000_000L;
    private static final long BETWEEN_STEPS = 5L * SECOND; // the last step needs time to show an effect
    private static final long CALM = 30L * SECOND;
    private static final long MOST_CALM = 600L * SECOND;

    private int level;
    private int ticks;
    private long busy;
    private long since;
    private long calmSince;
    private long changed;
    private long calmNeeded = CALM;
    private boolean wentDown;

    public LagRelief(final long now) {
        this.calmSince = now;
        this.changed = now;
    }

    public int level() {
        return this.level;
    }

    /** After every tick of the region. */
    public void ticked(final WorldConfig.LagRelief config, final long took, final long now) {
        if (!config.lowerDistances && !config.fewerMobSpawns && !config.fewerMobUpdates) {
            this.level = 0;
            this.ticks = 0;
            this.busy = 0L;
            return;
        }
        if (this.ticks == 0) {
            this.since = now - took;
        }
        this.ticks++;
        this.busy += took;
        if (now - this.since < SECOND) {
            return;
        }
        final double average = this.busy / 1.0E6 / this.ticks;
        this.ticks = 0;
        this.busy = 0L;

        if (average > config.startAboveMspt) {
            this.calmSince = now;
            if (this.level < MOST && now - this.changed >= BETWEEN_STEPS) {
                if (this.wentDown && now - this.changed < 2L * CALM) {
                    this.calmNeeded = Math.min(MOST_CALM, this.calmNeeded * 2L);
                }
                this.change(1, now);
            }
        } else if (average > config.startAboveMspt * 0.6) {
            this.calmSince = now; // good enough, but with less relief it would lag again
        } else if (this.level > 0 && now - this.calmSince >= this.calmNeeded) {
            this.change(-1, now);
            this.calmSince = now;
        } else if (this.level == 0 && now - this.changed >= MOST_CALM) {
            this.calmNeeded = CALM;
        }
    }

    private void change(final int by, final long now) {
        this.level += by;
        this.wentDown = by < 0;
        this.changed = now;
    }

    /** Two regions became one, or this one came out of a split: carry on where the other one was. */
    public void takeOver(final LagRelief from) {
        if (from.level > this.level) {
            this.level = from.level;
            this.changed = from.changed;
            this.wentDown = from.wentDown;
        }
        this.calmNeeded = Math.max(this.calmNeeded, from.calmNeeded);
    }

    /** From the normal value at level 0 to the least one at the highest level. */
    public static int lower(final int normal, final int least, final int level) {
        return level == 0 || normal <= least ? normal : normal - Math.round((normal - least) * (float) level / MOST);
    }

    /** Down to half of it. What was more than zero stays more than zero. */
    public static int half(final int normal, final int level) {
        return normal <= 0 ? normal : lower(normal, Math.max(1, normal / 2), level);
    }
}

package io.papermc.paper.region;

import io.canvasmc.canvas.WorldConfig;
import io.canvasmc.canvas.region.LagRelief;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

@Normal
class LagReliefTest {
    private static final long MS = 1_000_000L;

    private final WorldConfig.LagRelief config = new WorldConfig.LagRelief();
    private final LagRelief relief = new LagRelief(0L);
    private long now;

    /** Ticks of that length for that time, 20 per second or as many as fit. */
    private void run(final int seconds, final long mspt) {
        for (final long end = this.now + seconds * 1000L * MS; this.now < end;) {
            this.now += Math.max(50L, mspt) * MS;
            this.relief.ticked(this.config, mspt * MS, this.now);
        }
    }

    @Test
    void offByDefault() {
        this.run(120, 200L);
        assertEquals(0, this.relief.level());
    }

    @Test
    void upWhileLaggingAndDownWhenCalm() {
        this.config.lowerDistances = true;
        this.run(60, 20L);
        assertEquals(0, this.relief.level());
        this.run(12, 90L);
        assertEquals(2, this.relief.level(), 1);
        this.run(60, 90L);
        assertEquals(LagRelief.MOST, this.relief.level());
        this.run(300, 35L); // fine, but close to the limit
        assertEquals(LagRelief.MOST, this.relief.level());
        this.run(200, 10L);
        assertEquals(0, this.relief.level());
    }

    @Test
    void waitsLongerWhenItLagsAgain() {
        this.config.fewerMobSpawns = true;
        this.run(60, 90L);
        this.run(35, 10L);
        assertEquals(LagRelief.MOST - 1, this.relief.level());
        this.run(10, 90L);
        assertEquals(LagRelief.MOST, this.relief.level());
        this.run(45, 10L);
        assertEquals(LagRelief.MOST, this.relief.level()); // 30 seconds are not enough any more
        this.run(25, 10L);
        assertEquals(LagRelief.MOST - 1, this.relief.level());
    }

    @Test
    void values() {
        assertEquals(10, LagRelief.lower(10, 5, 0));
        assertEquals(5, LagRelief.lower(10, 5, LagRelief.MOST));
        assertEquals(3, LagRelief.lower(3, 5, LagRelief.MOST));
        assertEquals(35, LagRelief.half(70, LagRelief.MOST));
        assertEquals(1, LagRelief.half(1, LagRelief.MOST));
        assertEquals(-1, LagRelief.half(-1, LagRelief.MOST));
        assertEquals(0, LagRelief.half(0, LagRelief.MOST));
    }
}

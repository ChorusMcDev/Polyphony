package io.canvasmc.canvas.status;

import ca.spottedleaf.common.time.TickData;
import io.papermc.paper.threadedregions.RegionizedServer;
import io.papermc.paper.threadedregions.ThreadedRegionizer.ThreadedRegion;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import io.papermc.paper.threadedregions.TickRegions;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.ToDoubleFunction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import org.jspecify.annotations.Nullable;

/**
 * The numbers of all regions at one moment. Only reads what regions publish for other threads, so any thread may take it, and a region may
 * end, split or merge meanwhile.
 */
record ServerNumbers(Region global, List<Region> regions, double target) {

    enum Span {
        S5("5s"), S15("15s"), M1("1m"), M5("5m"), M15("15m");

        final String text;

        Span(final String text) {
            this.text = text;
        }

        private TickData.@Nullable TickReportData report(final TickRegionScheduler.RegionScheduleHandle handle, final long now) {
            return switch (this) {
                case S5 -> handle.getTickReport5s(now);
                case S15 -> handle.getTickReport15s(now);
                case M1 -> handle.getTickReport1m(now);
                case M5 -> handle.getTickReport5m(now);
                case M15 -> handle.getTickReport15m(now);
            };
        }
    }

    /** Times in milliseconds. */
    record Ticks(double tps, double average, double least, double p95, double greatest, double utilisation) {
        static @Nullable Ticks of(final TickData.@Nullable TickReportData report) {
            if (report == null) {
                return null; // has not ticked in that time
            }
            final var times = report.timePerTickData();
            return new Ticks(report.tpsData().segmentAll().average(), times.segmentAll().average() / 1.0E6, times.segmentAll().least() / 1.0E6,
                times.segment95PercentBest().greatest() / 1.0E6, times.segmentAll().greatest() / 1.0E6, report.utilisation());
        }
    }

    /** @param level null for the global region */
    record Region(@Nullable ServerLevel level, @Nullable Object handle, @Nullable ChunkPos center, int players, int entities, int chunks, int relief, @Nullable Ticks[] spans) {
        @Nullable Ticks ticks(final Span span) {
            return this.spans[span.ordinal()];
        }

        /** The part of the time that it is busy. */
        double load() {
            final Ticks ticks = this.ticks(Span.S15);
            // the utilisation counts the time before the region existed as idle
            return ticks == null ? 0.0 : Math.max(ticks.utilisation, Math.min(1.0, ticks.average * ticks.tps / 1000.0));
        }
    }

    static ServerNumbers take() {
        final long now = System.nanoTime();
        final List<ThreadedRegion<TickRegions.TickRegionData, TickRegions.TickRegionSectionData>> found = new ArrayList<>();
        final List<Region> regions = new ArrayList<>();
        for (final ServerLevel level : MinecraftServer.getServer().getAllLevels()) {
            found.clear();
            level.regioniser.computeForAllRegions(found::add); // holds a lock, so nothing else in there
            for (final var region : found) {
                regions.add(region(level, region, now));
            }
        }
        // the worst first
        regions.sort(Comparator.comparingDouble(Region::load).reversed());
        return new ServerNumbers(new Region(null, null, null, 0, 0, 0, 0, spans(RegionizedServer.getGlobalTickData(), now)), regions,
            TickRegionScheduler.getTickRate());
    }

    private static Region region(final ServerLevel level, final ThreadedRegion<TickRegions.TickRegionData, TickRegions.TickRegionSectionData> region, final long now) {
        final TickRegions.RegionStats stats = region.getData().getRegionStats();
        final TickRegionScheduler.RegionScheduleHandle handle = region.getData().getRegionSchedulingHandle();
        return new Region(level, handle, region.getCenterChunk(), stats.getPlayerCount(), stats.getEntityCount(), stats.getChunkCount(),
            stats.getLagRelief(), spans(handle, now));
    }

    private static @Nullable Ticks[] spans(final TickRegionScheduler.RegionScheduleHandle handle, final long now) {
        final Ticks[] ret = new Ticks[Span.values().length];
        for (final Span span : Span.values()) {
            ret[span.ordinal()] = Ticks.of(span.report(handle, now));
        }
        return ret;
    }

    double budget() {
        return 1000.0 / this.target;
    }

    /** This number of every region that has ticked in that time, sorted. */
    double[] sorted(final Span span, final ToDoubleFunction<Ticks> number) {
        return this.regions.stream().map(region -> region.ticks(span)).filter(java.util.Objects::nonNull).mapToDouble(number).sorted().toArray();
    }

    /** The region with the longest average tick, the global one included. */
    @Nullable Ticks slowest(final Span span) {
        Ticks ret = this.global.ticks(span);
        for (final Region region : this.regions) {
            final Ticks ticks = region.ticks(span);
            if (ticks != null && (ret == null || ticks.average > ret.average)) {
                ret = ticks;
            }
        }
        return ret;
    }

    /** What Bukkit.getTPS() answers on the main thread: the lowest of all regions, the global one included. */
    double lowestTps(final Span span) {
        double ret = Double.MAX_VALUE;
        if (this.global.ticks(span) != null) {
            ret = this.global.ticks(span).tps;
        }
        for (final Region region : this.regions) {
            if (region.ticks(span) != null) {
                ret = Math.min(ret, region.ticks(span).tps);
            }
        }
        return ret == Double.MAX_VALUE ? 20.0 : ret;
    }
}

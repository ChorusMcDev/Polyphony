package io.canvasmc.canvas.compat;

import io.papermc.paper.threadedregions.RegionizedWorldData;
import io.papermc.paper.threadedregions.ThreadedRegionizer.ThreadedRegion;
import io.papermc.paper.threadedregions.TickRegions.TickRegionData;
import io.papermc.paper.threadedregions.TickRegions.TickRegionSectionData;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerPlayerConnection;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.Vec3;

/** Work of the main thread that spans more than one region. */
public final class RegionWork {
    private RegionWork() {}

    /** Runs the action once in every region of the world, with that region as the current one. */
    public static void forEachRegion(final ServerLevel level, final Runnable action) {
        final List<ThreadedRegion<TickRegionData, TickRegionSectionData>> regions = new ArrayList<>();
        level.regioniser.computeForAllRegions(regions::add);
        final int shift = level.moonrise$getRegionChunkShift();
        for (final ThreadedRegion<TickRegionData, TickRegionSectionData> region : regions) {
            final var sections = region.getOwnedSectionsUnsynchronised();
            if (region.isDead() || !sections.hasNext()) {
                continue;
            }
            final long section = sections.nextLong();
            final Object previous = MainThread.enterChunk(level, (int) section << shift, (int) (section >> 32) << shift);
            try {
                action.run();
            } finally {
                MainThread.exit(previous);
            }
        }
    }

    /**
     * Changes the position of an entity inside its world. Each region keeps its own lists of entities, so if the entity ends up in
     * another region it has to be moved between them, which Folia otherwise only does by removing it and adding a copy.
     */
    public static void moveEntity(final Entity entity, final Vec3 target, final Runnable move) {
        final ServerLevel level = (ServerLevel) entity.level();
        // create the target region first, so that entering it later cannot merge the two regions half way
        MainThread.exit(MainThread.enterChunk(level, Mth.floor(target.x) >> 4, Mth.floor(target.z) >> 4));
        final Object previous = MainThread.enter(entity);
        try {
            final RegionizedWorldData from = level.getCurrentWorldData();
            move.run();
            final Object inner = MainThread.enterChunk(level, entity.chunkPosition().x(), entity.chunkPosition().z());
            try {
                final RegionizedWorldData to = level.getCurrentWorldData();
                if (from != to && from.hasEntity(entity)) {
                    transfer(entity, from, to);
                }
            } finally {
                MainThread.exit(inner);
            }
        } finally {
            MainThread.exit(previous);
        }
    }

    /** For code that changes the position of an entity directly: moves it to the lists of its new region if it left the old one. */
    public static void afterMove(final Entity entity, final int oldChunkX, final int oldChunkZ) {
        final ServerLevel level = (ServerLevel) entity.level();
        final RegionizedWorldData from = worldData(level, oldChunkX, oldChunkZ);
        final RegionizedWorldData to = worldData(level, entity.chunkPosition().x(), entity.chunkPosition().z());
        if (from != to && from.hasEntity(entity)) {
            final Object previous = MainThread.enter(entity);
            try {
                transfer(entity, from, to);
            } finally {
                MainThread.exit(previous);
            }
        }
    }

    private static RegionizedWorldData worldData(final ServerLevel level, final int chunkX, final int chunkZ) {
        final Object previous = MainThread.enterChunk(level, chunkX, chunkZ);
        try {
            return level.getCurrentWorldData();
        } finally {
            MainThread.exit(previous);
        }
    }

    private static void transfer(final Entity entity, final RegionizedWorldData from, final RegionizedWorldData to) {
        final ServerPlayer player = entity instanceof ServerPlayer serverPlayer ? serverPlayer : null;
        final boolean loaded = from.hasLoadedEntity(entity);
        final boolean ticking = from.hasEntityTickingEntity(entity);
        final boolean tracked = from.trackerEntities.contains(entity);
        final boolean connected = player != null && from.hasConnection(player.connection.connection);
        final ChunkMap.TrackedEntity tracker = entity.moonrise$getTrackedEntity();

        // nobody in the old region can see it any more, and it cannot see them
        if (tracker != null) {
            for (final ServerPlayerConnection viewer : List.copyOf(tracker.seenBy)) {
                tracker.removePlayer(viewer.getPlayer());
            }
        }
        if (player != null) {
            for (final Entity other : from.getLocalEntities()) {
                final ChunkMap.TrackedEntity seen = other.moonrise$getTrackedEntity();
                if (seen != null && other != player) {
                    seen.removePlayer(player);
                }
            }
            from.getNearbyPlayers().removePlayer(player);
        }

        if (connected) {
            from.removeConnection(player);
        }
        if (tracked) {
            from.checkIteratingTrackerEntities();
            from.trackerEntities.remove(entity);
        }
        if (loaded && entity instanceof Mob mob) {
            from.removeNavigatingMob(mob);
        }
        if (ticking) {
            from.removeEntityTickingEntity(entity);
        }
        if (loaded) {
            from.removeLoadedEntity(entity);
        }
        from.removeEntity(entity);

        to.addEntity(entity);
        if (loaded) {
            to.addLoadedEntity(entity);
        }
        if (ticking) {
            to.addEntityTickingEntity(entity);
        }
        if (loaded && entity instanceof Mob mob) {
            to.addNavigatingMob(mob);
        }
        if (player != null) {
            to.getNearbyPlayers().addPlayer(player);
        }
        if (connected) {
            to.addConnection(player);
        }
        entity.getBukkitEntity().taskScheduler.registerTo(to.entitySchedulerTickList);
        if (tracked) {
            to.trackerEntities.add(entity);
            if (tracker != null) {
                tracker.updatePlayers(to.getLocalPlayers());
            }
            if (player != null) {
                for (final Entity other : to.trackerEntities) {
                    final ChunkMap.TrackedEntity seen = other.moonrise$getTrackedEntity();
                    if (seen != null && other != player) {
                        seen.updatePlayer(player);
                    }
                }
            }
        }
    }

    /** One list of what every region of the level has. A copy, so changing it changes nothing. */
    public static ca.spottedleaf.moonrise.common.list.ReferenceList<net.minecraft.world.level.chunk.LevelChunk> chunks(
        final ServerLevel level,
        final java.util.function.Function<io.papermc.paper.threadedregions.RegionizedWorldData, ca.spottedleaf.moonrise.common.list.ReferenceList<net.minecraft.world.level.chunk.LevelChunk>> of
    ) {
        final var all = new ca.spottedleaf.moonrise.common.list.ReferenceList<>(new net.minecraft.world.level.chunk.LevelChunk[0]);
        forEachRegion(level, () -> of.apply(level.getCurrentWorldData()).forEach(all::add));
        return all;
    }
}

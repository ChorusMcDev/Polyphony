package io.canvasmc.canvas.compat;

import it.unimi.dsi.fastutil.ints.AbstractInt2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectSet;
import it.unimi.dsi.fastutil.objects.ObjectSets;
import net.minecraft.server.level.ChunkMap.TrackedEntity;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import org.jspecify.annotations.Nullable;

/**
 * What plugins find in {@code ChunkMap.entityMap}. With region threading the tracker is stored in the entity, so this only looks like a map:
 * reads and writes go to the entity. Iterating shows a snapshot.
 */
public final class TrackedEntities extends AbstractInt2ObjectMap<TrackedEntity> {

    private final ServerLevel level;

    public TrackedEntities(final ServerLevel level) {
        this.level = level;
    }

    @Override
    public @Nullable TrackedEntity get(final int id) {
        final Entity entity = this.level.getEntity(id);
        return entity == null ? null : entity.moonrise$getTrackedEntity();
    }

    @Override
    public boolean containsKey(final int id) {
        return this.get(id) != null;
    }

    @Override
    public @Nullable TrackedEntity put(final int id, final TrackedEntity tracker) {
        return this.set(id, tracker);
    }

    @Override
    public @Nullable TrackedEntity remove(final int id) {
        return this.set(id, null);
    }

    private @Nullable TrackedEntity set(final int id, final @Nullable TrackedEntity tracker) {
        final Entity entity = this.level.getEntity(id);
        if (entity == null) {
            return null;
        }
        return MainThread.await(() -> {
            final Object previous = MainThread.enter(entity);
            try {
                final TrackedEntity old = entity.moonrise$getTrackedEntity();
                entity.moonrise$setTrackedEntity(tracker);
                final var ticked = this.level.getCurrentWorldData().trackerEntities;
                if (tracker == null) {
                    ticked.remove(entity);
                } else if (old == null) {
                    ticked.add(entity);
                }
                return old;
            } finally {
                MainThread.exit(previous);
            }
        });
    }

    private Int2ObjectMap<TrackedEntity> snapshot() {
        final Int2ObjectMap<TrackedEntity> all = new Int2ObjectOpenHashMap<>();
        for (final Entity entity : this.level.moonrise$getEntityLookup().getAll()) {
            final TrackedEntity tracker = entity.moonrise$getTrackedEntity();
            if (tracker != null) {
                all.put(entity.getId(), tracker);
            }
        }
        return all;
    }

    @Override
    public int size() {
        return this.snapshot().size();
    }

    @Override
    public ObjectSet<Entry<TrackedEntity>> int2ObjectEntrySet() {
        return ObjectSets.unmodifiable(this.snapshot().int2ObjectEntrySet());
    }
}

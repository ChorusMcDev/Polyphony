package io.canvasmc.canvas.compat;

import java.util.ArrayList;
import java.util.function.Consumer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityTickList;

/** The list of ticking entities of a whole world, for plugins that take it out of the world. Every region has a list of its own, this passes on to them. */
public final class RegionEntityTickList extends EntityTickList {
    private final ServerLevel level;

    public RegionEntityTickList(final ServerLevel level) {
        this.level = level;
    }

    @Override
    public void add(final Entity entity) {
        this.inRegion(entity, () -> this.level.getCurrentWorldData().addEntityTickingEntity(entity));
    }

    @Override
    public void remove(final Entity entity) {
        this.inRegion(entity, () -> this.level.getCurrentWorldData().removeEntityTickingEntity(entity));
    }

    @Override
    public boolean contains(final Entity entity) {
        final boolean[] result = new boolean[1];
        this.inRegion(entity, () -> result[0] = this.level.getCurrentWorldData().hasEntityTickingEntity(entity));
        return result[0];
    }

    @Override
    public void forEach(final Consumer<Entity> output) {
        final ArrayList<Entity> ticking = new ArrayList<>();
        for (final Entity entity : this.level.getEntities().getAll()) {
            if (this.contains(entity)) {
                ticking.add(entity);
            }
        }
        for (final Entity entity : ticking) {
            output.accept(entity);
        }
    }

    private void inRegion(final Entity entity, final Runnable task) {
        final Object before = MainThread.enter(entity);
        try {
            task.run();
        } finally {
            MainThread.exit(before);
        }
    }
}

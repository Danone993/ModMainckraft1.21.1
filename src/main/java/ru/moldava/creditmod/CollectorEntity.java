package ru.moldava.creditmod;

import net.minecraft.entity.EntityType;
import net.minecraft.entity.mob.ZombieEntity;
import net.minecraft.world.World;

/**
 * Dedicated collector entity. It keeps zombie navigation and combat compatibility,
 * but cannot convert into a drowned and inherit drowned water-seeking behavior.
 */
public final class CollectorEntity extends ZombieEntity {
    public CollectorEntity(EntityType<? extends ZombieEntity> type, World world) {
        super(type, world);
    }

    @Override
    protected boolean canConvertInWater() {
        return false;
    }
}

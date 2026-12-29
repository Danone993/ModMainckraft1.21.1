package ru.moldava.creditmod;

import net.minecraft.entity.EntityType;
import net.minecraft.world.World;

/** Dedicated MFO collector entity; never converts into a drowned. */
public final class MfoCollectorEntity extends CollectorEntity {
    public MfoCollectorEntity(EntityType<? extends CollectorEntity> type, World world) {
        super(type, world);
    }
}

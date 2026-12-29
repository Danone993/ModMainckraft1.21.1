package ru.moldava.creditmod;

import net.minecraft.entity.EntityType;
import net.minecraft.world.World;

/** Dedicated bank collector entity; never converts into a drowned. */
public final class BankCollectorEntity extends CollectorEntity {
    public BankCollectorEntity(EntityType<? extends CollectorEntity> type, World world) {
        super(type, world);
    }
}

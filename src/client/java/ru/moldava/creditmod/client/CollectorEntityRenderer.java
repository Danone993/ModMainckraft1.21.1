package ru.moldava.creditmod.client;

import net.minecraft.client.render.entity.EntityRendererFactory;
import net.minecraft.client.render.entity.ZombieEntityRenderer;
import net.minecraft.entity.mob.ZombieEntity;
import net.minecraft.util.Identifier;
import ru.moldava.creditmod.CollectorEntity;
import ru.moldava.creditmod.CreditMod;

public final class CollectorEntityRenderer extends ZombieEntityRenderer {
    private static final Identifier MFO_TEXTURE = Identifier.of(CreditMod.MOD_ID, "textures/entity/collector_mfo.png");
    private static final Identifier BANK_TEXTURE = Identifier.of(CreditMod.MOD_ID, "textures/entity/collector_bank.png");

    public CollectorEntityRenderer(EntityRendererFactory.Context context) {
        super(context);
    }

    @Override
    public Identifier getTexture(ZombieEntity entity) {
        boolean bank = entity.getCommandTags().stream()
            .anyMatch(tag -> tag.startsWith("creditmod_collector_org_bank_"));
        return bank ? BANK_TEXTURE : MFO_TEXTURE;
    }
}

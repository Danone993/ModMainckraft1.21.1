package ru.moldava.creditmod;

import net.minecraft.entity.EntityType;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.mob.ZombieEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.Heightmap;

import java.util.List;

public final class CollectorManager {
    private static final String[] TITLES = {
        "", "Взыскатель I — Новичок", "Взыскатель II — Исполнитель",
        "Взыскатель III — Старший", "Взыскатель IV — Куратор",
        "Взыскатель V — Руководитель"
    };

    private CollectorManager() {}

    public static void tick(MinecraftServer server) {
        long day = CreditStorage.getDayNumber();
        boolean changed = false;

        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            List<DebtRecord> debts = CreditStorage.getAll(player.getUuid());
            for (DebtRecord debt : debts) {
                int stage = stageFor(debt, day);
                if (stage <= debt.collectorStage || stage == 0) continue;
                if (spawnCollector(player, debt, stage)) {
                    debt.collectorStage = stage;
                    player.sendMessage(Text.literal("§c" + TITLES[stage]
                        + " §7прибыл по задолженности в организации §e" + debt.organization + "§7."), false);
                    changed = true;
                }
            }
        }

        if (changed) CreditStorage.save(server);
    }

    private static int stageFor(DebtRecord debt, long day) {
        long age = Math.max(0, day - Math.max(1, debt.createdDay));
        if ("bank".equals(debt.kind)) {
            if (age < 5) return 0;
            return (int) Math.min(5, 1 + (age - 5) / 3);
        }
        if (age < 2) return 0;
        return (int) Math.min(5, age - 2);
    }

    private static boolean spawnCollector(ServerPlayerEntity player, DebtRecord debt, int stage) {
        ServerWorld world = player.getServerWorld();
        int[][] offsets = {{5, 2}, {-5, 2}, {2, 5}, {-2, -5}, {6, -3}};
        int[] offset = offsets[(stage - 1) % offsets.length];
        BlockPos approximate = player.getBlockPos().add(offset[0], 0, offset[1]);
        BlockPos surface = world.getTopPosition(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, approximate);

        ZombieEntity zombie = EntityType.ZOMBIE.create(world);
        if (zombie == null) return false;

        zombie.refreshPositionAndAngles(surface.getX() + 0.5, surface.getY(), surface.getZ() + 0.5,
            player.getYaw() + 180.0F, 0.0F);
        zombie.setPersistent();
        zombie.setCanPickUpLoot(false);
        zombie.setCustomName(Text.literal(TITLES[stage]));
        zombie.setCustomNameVisible(true);
        zombie.addCommandTag("creditmod_collector");
        zombie.addCommandTag("creditmod_collector_owner_" + player.getUuid());
        zombie.addCommandTag("creditmod_collector_org_" + debt.organization);
        zombie.addCommandTag("creditmod_collector_stage_" + stage);
        equip(zombie, stage);
        zombie.setTarget(player);
        return world.spawnEntity(zombie);
    }

    private static void equip(ZombieEntity zombie, int stage) {
        Item helmet;
        Item chest;
        Item legs;
        Item boots;
        Item weapon;

        switch (stage) {
            case 1 -> {
                helmet = Items.LEATHER_HELMET; chest = Items.LEATHER_CHESTPLATE;
                legs = Items.LEATHER_LEGGINGS; boots = Items.LEATHER_BOOTS; weapon = Items.STONE_SWORD;
            }
            case 2 -> {
                helmet = Items.CHAINMAIL_HELMET; chest = Items.CHAINMAIL_CHESTPLATE;
                legs = Items.CHAINMAIL_LEGGINGS; boots = Items.CHAINMAIL_BOOTS; weapon = Items.IRON_SWORD;
            }
            case 3 -> {
                helmet = Items.IRON_HELMET; chest = Items.IRON_CHESTPLATE;
                legs = Items.IRON_LEGGINGS; boots = Items.IRON_BOOTS; weapon = Items.IRON_AXE;
            }
            case 4 -> {
                helmet = Items.DIAMOND_HELMET; chest = Items.DIAMOND_CHESTPLATE;
                legs = Items.DIAMOND_LEGGINGS; boots = Items.DIAMOND_BOOTS; weapon = Items.DIAMOND_SWORD;
            }
            default -> {
                helmet = Items.NETHERITE_HELMET; chest = Items.NETHERITE_CHESTPLATE;
                legs = Items.NETHERITE_LEGGINGS; boots = Items.NETHERITE_BOOTS; weapon = Items.NETHERITE_SWORD;
            }
        }

        zombie.equipStack(EquipmentSlot.HEAD, new ItemStack(helmet));
        zombie.equipStack(EquipmentSlot.CHEST, new ItemStack(chest));
        zombie.equipStack(EquipmentSlot.LEGS, new ItemStack(legs));
        zombie.equipStack(EquipmentSlot.FEET, new ItemStack(boots));
        zombie.equipStack(EquipmentSlot.MAINHAND, new ItemStack(weapon));
        zombie.setEquipmentDropChance(EquipmentSlot.HEAD, 0.0F);
        zombie.setEquipmentDropChance(EquipmentSlot.CHEST, 0.0F);
        zombie.setEquipmentDropChance(EquipmentSlot.LEGS, 0.0F);
        zombie.setEquipmentDropChance(EquipmentSlot.FEET, 0.0F);
        zombie.setEquipmentDropChance(EquipmentSlot.MAINHAND, 0.0F);
    }
}

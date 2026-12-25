package ru.moldava.creditmod;

import net.minecraft.block.Blocks;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.mob.ZombieEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.Heightmap;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class CollectorManager {
    private static final String[] TITLES = {
        "", "Взыскатель I — Новичок", "Взыскатель II — Исполнитель",
        "Взыскатель III — Старший", "Взыскатель IV — Куратор",
        "Взыскатель V — Руководитель"
    };
    private static final Map<UUID, Integer> BRIDGE_BLOCKS = new ConcurrentHashMap<>();
    private static int algorithmTicks;

    private CollectorManager() {}

    public static void tick(MinecraftServer server) {
        if (++algorithmTicks % 10 != 0) return;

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

            ServerWorld world = player.getServerWorld();
            List<ZombieEntity> collectors = world.getEntitiesByClass(ZombieEntity.class,
                player.getBoundingBox().expand(28.0),
                zombie -> zombie.getCommandTags().contains("creditmod_collector")
                    && zombie.getCommandTags().contains("creditmod_collector_owner_" + player.getUuid()));
            for (ZombieEntity collector : collectors) {
                String organization = collector.getCommandTags().stream()
                    .filter(tag -> tag.startsWith("creditmod_collector_org_"))
                    .map(tag -> tag.substring("creditmod_collector_org_".length()))
                    .findFirst().orElse(null);
                if (organization == null || CreditStorage.get(player.getUuid(), organization) == null) {
                    collector.discard();
                    continue;
                }
                if (collector.getTarget() != player) collector.setTarget(player);
                algorithmicTraversal(collector, player, world);
            }
        }

        BRIDGE_BLOCKS.keySet().removeIf(uuid -> {
            for (ServerWorld loadedWorld : server.getWorlds()) {
                if (loadedWorld.getEntity(uuid) instanceof ZombieEntity) return false;
            }
            return true;
        });
        if (changed) CreditStorage.save(server);
    }

    private static void algorithmicTraversal(ZombieEntity zombie, ServerPlayerEntity target, ServerWorld world) {
        int stage = stageFromTags(zombie);
        if (stage < 4 || zombie.age % 40 != 0) return;
        int placed = BRIDGE_BLOCKS.getOrDefault(zombie.getUuid(), 0);
        if (placed >= (stage == 4 ? 6 : 12)) return;

        double dx = target.getX() - zombie.getX();
        double dz = target.getZ() - zombie.getZ();
        double length = Math.sqrt(dx * dx + dz * dz);
        if (length < 0.001) return;
        int stepX = Math.abs(dx / length) > 0.35 ? (int) Math.signum(dx) : 0;
        int stepZ = Math.abs(dz / length) > 0.35 ? (int) Math.signum(dz) : 0;
        if (stepX == 0 && stepZ == 0) return;

        BlockPos front = zombie.getBlockPos().add(stepX, 0, stepZ);
        BlockPos feet = front.down();
        if (world.isOutOfHeightLimit(feet) || !world.isChunkLoaded(feet)) return;

        // A small, bounded bridge/step algorithm: it only fills an empty gap
        // or adds one step against a low wall. It never replaces existing blocks.
        if (world.getBlockState(front).isAir() && world.getBlockState(feet).isAir()
            && world.getBlockState(front.up()).isAir()) {
            if (world.setBlockState(feet, Blocks.COBBLESTONE.getDefaultState(), 3)) {
                BRIDGE_BLOCKS.put(zombie.getUuid(), placed + 1);
            }
        } else if (!world.getBlockState(front).isAir()
            && world.getBlockState(front.up()).isAir()
            && world.getBlockState(front.up(2)).isAir()) {
            if (world.setBlockState(front.up(), Blocks.COBBLESTONE.getDefaultState(), 3)) {
                BRIDGE_BLOCKS.put(zombie.getUuid(), placed + 1);
            }
        }
    }

    private static int stageFromTags(ZombieEntity zombie) {
        for (String tag : zombie.getCommandTags()) {
            if (tag.startsWith("creditmod_collector_stage_")) {
                try { return Integer.parseInt(tag.substring("creditmod_collector_stage_".length())); }
                catch (NumberFormatException ignored) { return 0; }
            }
        }
        return 0;
    }

    private static int stageFor(DebtRecord debt, long day) {
        long age = Math.max(0, day - Math.max(1, debt.createdDay));
        if ("bank".equals(debt.kind)) {
            if (age < 5) return 0;
            return (int) Math.min(5, 1 + (age - 5) / 3);
        }
        if (age < 2) return 0;
        return (int) Math.min(5, age - 1);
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
        zombie.setCanBreakDoors(stage >= 2);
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
        ItemStack helmet;
        ItemStack chest;
        ItemStack legs;
        ItemStack boots;
        switch (stage) {
            case 1 -> {
                helmet = new ItemStack(Items.LEATHER_HELMET); chest = new ItemStack(Items.LEATHER_CHESTPLATE);
                legs = new ItemStack(Items.LEATHER_LEGGINGS); boots = new ItemStack(Items.LEATHER_BOOTS);
            }
            case 2 -> {
                helmet = new ItemStack(Items.CHAINMAIL_HELMET); chest = new ItemStack(Items.CHAINMAIL_CHESTPLATE);
                legs = new ItemStack(Items.CHAINMAIL_LEGGINGS); boots = new ItemStack(Items.CHAINMAIL_BOOTS);
            }
            case 3 -> {
                helmet = new ItemStack(Items.IRON_HELMET); chest = new ItemStack(Items.IRON_CHESTPLATE);
                legs = new ItemStack(Items.IRON_LEGGINGS); boots = new ItemStack(Items.IRON_BOOTS);
            }
            case 4 -> {
                helmet = new ItemStack(Items.DIAMOND_HELMET); chest = new ItemStack(Items.DIAMOND_CHESTPLATE);
                legs = new ItemStack(Items.DIAMOND_LEGGINGS); boots = new ItemStack(Items.DIAMOND_BOOTS);
            }
            default -> {
                helmet = new ItemStack(Items.NETHERITE_HELMET); chest = new ItemStack(Items.NETHERITE_CHESTPLATE);
                legs = new ItemStack(Items.NETHERITE_LEGGINGS); boots = new ItemStack(Items.NETHERITE_BOOTS);
            }
        }
        zombie.equipStack(EquipmentSlot.HEAD, helmet);
        zombie.equipStack(EquipmentSlot.CHEST, chest);
        zombie.equipStack(EquipmentSlot.LEGS, legs);
        zombie.equipStack(EquipmentSlot.FEET, boots);
        zombie.setEquipmentDropChance(EquipmentSlot.HEAD, 0.0F);
        zombie.setEquipmentDropChance(EquipmentSlot.CHEST, 0.0F);
        zombie.setEquipmentDropChance(EquipmentSlot.LEGS, 0.0F);
        zombie.setEquipmentDropChance(EquipmentSlot.FEET, 0.0F);
    }
}

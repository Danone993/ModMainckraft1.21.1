package ru.moldava.creditmod;

import net.minecraft.block.Blocks;
import net.minecraft.block.BlockState;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.mob.ZombieEntity;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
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
    private static int algorithmTicks;

    private CollectorManager() {}

    public static void onDawn(MinecraftServer server, long day) {
        boolean changed = false;
        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            ServerWorld world = player.getServerWorld();
            List<ZombieEntity> oldCollectors = world.getEntitiesByClass(ZombieEntity.class,
                player.getBoundingBox().expand(30000000.0),
                zombie -> zombie.getCommandTags().contains("creditmod_collector")
                    && zombie.getCommandTags().contains("creditmod_collector_owner_" + player.getUuid()));
            for (ZombieEntity collector : oldCollectors) collector.discard();

            for (DebtRecord debt : CreditStorage.getAll(player.getUuid())) {
                int stage = stageFor(debt, day);
                if (stage <= 0) continue;
                int groupSize = stage >= 5 ? 3 : 2;
                int spawned = 0;
                for (int member = 0; member < groupSize; member++) {
                    if (spawnCollector(player, debt, stage, member)) spawned++;
                }
                if (spawned > 0) {
                    debt.collectorStage = Math.max(debt.collectorStage, stage);
                    debt.lastCollectorNight = day;
                    changed = true;
                    player.sendMessage(Text.literal("§c" + TITLES[stage]
                        + " §7группа из " + spawned + " взыскателей прибыла на рассвете по задолженности в §e"
                        + debt.organization + "§7."), false);
                }
            }
        }
        if (changed) CreditStorage.save(server);
    }

    public static void tick(MinecraftServer server) {
        if (++algorithmTicks % 10 != 0) return;

        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            ServerWorld world = player.getServerWorld();
            List<ZombieEntity> collectors = world.getEntitiesByClass(ZombieEntity.class,
                player.getBoundingBox().expand(256.0),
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

    }

    private static void algorithmicTraversal(ZombieEntity zombie, ServerPlayerEntity target, ServerWorld world) {
        int stage = stageFromTags(zombie);
        if (stage < 2) return;

        // Reacquire the target and refresh the path regularly. Vanilla zombie
        // navigation remains responsible for ordinary terrain and melee combat;
        // the rank logic below handles obstacles that normally stall that path.
        double chaseSpeed = stage >= 5 ? 1.45 : stage >= 4 ? 1.30 : stage >= 2 ? 1.15 : 1.0;
        if (zombie.getTarget() != target) zombie.setTarget(target);
        if (zombie.getNavigation().isIdle() || zombie.age % 20 == 0) {
            zombie.getNavigation().startMovingTo(target, chaseSpeed);
        }
        if (zombie.age % 10 != 0) return;

        // Detect a genuine navigation stall instead of jumping or modifying blocks
        // continuously. A moving collector resets its stall counter.
        if (zombie.age % 40 == 0) {
            String positionTag = zombie.getCommandTags().stream()
                .filter(tag -> tag.startsWith("creditmod_collector_lastpos_"))
                .findFirst().orElse(null);
            String currentPosition = Math.round(zombie.getX() * 2) + "_"
                + Math.round(zombie.getY() * 2) + "_" + Math.round(zombie.getZ() * 2);
            int stalls = 0;
            if (positionTag != null) {
                String previous = positionTag.substring("creditmod_collector_lastpos_".length());
                stalls = previous.equals(currentPosition) ? stallCount(zombie) + 1 : 0;
            }
            setStallState(zombie, currentPosition, stalls);
            if (stalls >= 2) {
                zombie.getJumpControl().setActive();
                zombie.getNavigation().startMovingTo(target, chaseSpeed + 0.15);
            }
        }

        double dx = target.getX() - zombie.getX();
        double dz = target.getZ() - zombie.getZ();
        double length = Math.sqrt(dx * dx + dz * dz);
        if (length < 0.001 || length > 14.0) return;
        int stepX = Math.abs(dx / length) > 0.35 ? (int) Math.signum(dx) : 0;
        int stepZ = Math.abs(dz / length) > 0.35 ? (int) Math.signum(dz) : 0;
        if (stepX == 0 && stepZ == 0) return;

        BlockPos front = zombie.getBlockPos().add(stepX, 0, stepZ);
        BlockPos head = front.up();
        BlockPos feet = front.down();
        if (world.isOutOfHeightLimit(feet) || !world.isChunkLoaded(feet)) return;

        // Ranks II-IV can hop a one-block step; rank V also jumps toward elevated
        // targets and attempts jumps more assertively when navigation is obstructed.
        boolean oneBlockStep = !world.getBlockState(front).isAir()
            && world.getBlockState(head).isAir()
            && world.getBlockState(head.up()).isAir();
        if ((stage >= 2 && oneBlockStep)
            || (stage >= 4 && target.getY() > zombie.getY() + 0.6)
            || (stage >= 5 && (!world.getBlockState(front).isAir()
                || !world.getBlockState(head).isAir()))) {
            zombie.getJumpControl().setActive();
        }

        // Stages III-V can clear a narrow, destructible obstruction. Protected blocks,
        // block entities, and very hard blocks are never touched.
        BlockState obstacle = world.getBlockState(front);
        BlockState doorTop = world.getBlockState(head);
        if (stage >= 2 && obstacle.getBlock() instanceof net.minecraft.block.DoorBlock) {
            int doorBreaks = brokenBlocks(zombie);
            if (doorBreaks < (stage == 2 ? 8 : stage == 3 ? 12 : stage == 4 ? 16 : 24)) {
                boolean removed = world.breakBlock(front, false, zombie);
                if (!doorTop.isAir() && doorTop.getBlock() instanceof net.minecraft.block.DoorBlock) {
                    removed = world.breakBlock(head, false, zombie) || removed;
                }
                if (removed) setBrokenBlocks(zombie, doorBreaks + 1);
                return;
            }
        }
        int broken = brokenBlocks(zombie);
        int breakLimit = stage == 3 ? 8 : stage == 4 ? 16 : 24;
        if (!obstacle.isAir() && broken < breakLimit && stage >= 3
            && isBreakableObstacle(world, front, obstacle, stage)) {
            if (world.breakBlock(front, false, zombie)) setBrokenBlocks(zombie, broken + 1);
            return;
        }

        // If the lower block is already clear but the head space is blocked,
        // clear that too; otherwise two-block-high walls can stop the collector.
        BlockState headObstacle = world.getBlockState(head);
        if (obstacle.isAir() && !headObstacle.isAir() && broken < breakLimit && stage >= 3
            && isBreakableObstacle(world, head, headObstacle, stage)) {
            if (world.breakBlock(head, false, zombie)) setBrokenBlocks(zombie, broken + 1);
            return;
        }

        if (stage < 4) return;
        int placed = placedBlocks(zombie);
        int limit = stage == 4 ? 8 : 16;
        if (placed >= limit) return;

        // Stages IV-V build a short bridge or a one-block step. Existing blocks are
        // never replaced, and the per-collector budget is stored on the entity itself.
        if (world.getBlockState(front).isAir() && world.getBlockState(feet).isAir()
            && world.getBlockState(head).isAir()) {
            if (world.setBlockState(feet, Blocks.COBBLESTONE.getDefaultState(), 3)) {
                setPlacedBlocks(zombie, placed + 1);
            }
        } else if (!world.getBlockState(front).isAir()
            && world.getBlockState(head).isAir()
            && world.getBlockState(head.up()).isAir()) {
            if (world.setBlockState(head, Blocks.COBBLESTONE.getDefaultState(), 3)) {
                setPlacedBlocks(zombie, placed + 1);
                if (stage >= 5) zombie.getJumpControl().setActive();
            }
        }
    }

    private static int stallCount(ZombieEntity zombie) {
        for (String tag : zombie.getCommandTags()) {
            if (tag.startsWith("creditmod_collector_stalls_")) {
                try { return Integer.parseInt(tag.substring("creditmod_collector_stalls_".length())); }
                catch (NumberFormatException ignored) { return 0; }
            }
        }
        return 0;
    }

    private static void setStallState(ZombieEntity zombie, String position, int stalls) {
        for (String tag : zombie.getCommandTags().toArray(String[]::new)) {
            if (tag.startsWith("creditmod_collector_lastpos_")
                || tag.startsWith("creditmod_collector_stalls_")) zombie.removeCommandTag(tag);
        }
        zombie.addCommandTag("creditmod_collector_lastpos_" + position);
        zombie.addCommandTag("creditmod_collector_stalls_" + Math.min(stalls, 5));
    }

    private static boolean isBreakableObstacle(ServerWorld world, BlockPos pos, BlockState state, int stage) {
        float hardness = state.getHardness(world, pos);
        return world.getBlockEntity(pos) == null
            && hardness >= 0.0F
            && hardness <= (stage == 3 ? 1.5F : 4.0F)
            && !state.isOf(Blocks.BEDROCK)
            && !state.isOf(Blocks.OBSIDIAN)
            && !state.isOf(Blocks.REINFORCED_DEEPSLATE)
            && !state.isOf(Blocks.BARRIER)
            && !state.isOf(Blocks.END_PORTAL_FRAME);
    }

    private static int brokenBlocks(ZombieEntity zombie) {
        for (String tag : zombie.getCommandTags()) {
            if (tag.startsWith("creditmod_collector_broken_")) {
                try { return Integer.parseInt(tag.substring("creditmod_collector_broken_".length())); }
                catch (NumberFormatException ignored) { return 0; }
            }
        }
        return 0;
    }

    private static void setBrokenBlocks(ZombieEntity zombie, int count) {
        for (String tag : zombie.getCommandTags().toArray(String[]::new)) {
            if (tag.startsWith("creditmod_collector_broken_")) zombie.removeCommandTag(tag);
        }
        zombie.addCommandTag("creditmod_collector_broken_" + count);
    }

    private static int placedBlocks(ZombieEntity zombie) {
        for (String tag : zombie.getCommandTags()) {
            if (tag.startsWith("creditmod_collector_placed_")) {
                try { return Integer.parseInt(tag.substring("creditmod_collector_placed_".length())); }
                catch (NumberFormatException ignored) { return 0; }
            }
        }
        return 0;
    }

    private static void setPlacedBlocks(ZombieEntity zombie, int count) {
        for (String tag : zombie.getCommandTags().toArray(String[]::new)) {
            if (tag.startsWith("creditmod_collector_placed_")) zombie.removeCommandTag(tag);
        }
        zombie.addCommandTag("creditmod_collector_placed_" + count);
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

    private static boolean spawnCollector(ServerPlayerEntity player, DebtRecord debt, int stage, int member) {
        ServerWorld world = player.getServerWorld();
        int[][] offsets = {{5, 2}, {-5, 2}, {2, 5}, {-2, -5}, {6, -3}, {-6, -3}};
        int[] offset = offsets[member % offsets.length];
        BlockPos approximate = player.getBlockPos().add(offset[0], 0, offset[1]);
        BlockPos surface = world.getTopPosition(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, approximate);

        CollectorEntity zombie = "bank".equals(debt.kind)
            ? CreditMod.BANK_COLLECTOR_ENTITY.create(world)
            : CreditMod.MFO_COLLECTOR_ENTITY.create(world);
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
        ItemStack sword;
        switch (stage) {
            case 1 -> {
                helmet = new ItemStack(Items.LEATHER_HELMET); chest = new ItemStack(Items.LEATHER_CHESTPLATE);
                legs = new ItemStack(Items.LEATHER_LEGGINGS); boots = new ItemStack(Items.LEATHER_BOOTS);
                sword = new ItemStack(Items.WOODEN_SWORD);
            }
            case 2 -> {
                helmet = new ItemStack(Items.CHAINMAIL_HELMET); chest = new ItemStack(Items.CHAINMAIL_CHESTPLATE);
                legs = new ItemStack(Items.CHAINMAIL_LEGGINGS); boots = new ItemStack(Items.CHAINMAIL_BOOTS);
                sword = new ItemStack(Items.STONE_SWORD);
            }
            case 3 -> {
                helmet = new ItemStack(Items.IRON_HELMET); chest = new ItemStack(Items.IRON_CHESTPLATE);
                legs = new ItemStack(Items.IRON_LEGGINGS); boots = new ItemStack(Items.IRON_BOOTS);
                sword = new ItemStack(Items.IRON_SWORD);
            }
            case 4 -> {
                helmet = new ItemStack(Items.DIAMOND_HELMET); chest = new ItemStack(Items.DIAMOND_CHESTPLATE);
                legs = new ItemStack(Items.DIAMOND_LEGGINGS); boots = new ItemStack(Items.DIAMOND_BOOTS);
                sword = new ItemStack(Items.DIAMOND_SWORD);
            }
            default -> {
                helmet = new ItemStack(Items.NETHERITE_HELMET); chest = new ItemStack(Items.NETHERITE_CHESTPLATE);
                legs = new ItemStack(Items.NETHERITE_LEGGINGS); boots = new ItemStack(Items.NETHERITE_BOOTS);
                sword = new ItemStack(Items.NETHERITE_SWORD);
            }
        }

        zombie.equipStack(EquipmentSlot.HEAD, helmet);
        zombie.equipStack(EquipmentSlot.CHEST, chest);
        zombie.equipStack(EquipmentSlot.LEGS, legs);
        zombie.equipStack(EquipmentSlot.FEET, boots);
        zombie.equipStack(EquipmentSlot.MAINHAND, sword);

        // Combat capabilities scale with the collector's debt-enforcement stage.
        // Long-duration effects are refreshed only when the collector is spawned.
        if (stage >= 2) {
            zombie.addStatusEffect(new StatusEffectInstance(StatusEffects.SPEED, 20 * 60 * 60,
                stage >= 5 ? 1 : 0));
        }
        if (stage >= 3) {
            zombie.addStatusEffect(new StatusEffectInstance(StatusEffects.STRENGTH, 20 * 60 * 60,
                stage >= 5 ? 1 : 0));
        }
        if (stage >= 4) {
            zombie.addStatusEffect(new StatusEffectInstance(StatusEffects.RESISTANCE, 20 * 60 * 60,
                stage >= 5 ? 1 : 0));
        }

        zombie.setEquipmentDropChance(EquipmentSlot.HEAD, 0.0F);
        zombie.setEquipmentDropChance(EquipmentSlot.CHEST, 0.0F);
        zombie.setEquipmentDropChance(EquipmentSlot.LEGS, 0.0F);
        zombie.setEquipmentDropChance(EquipmentSlot.FEET, 0.0F);
        zombie.setEquipmentDropChance(EquipmentSlot.MAINHAND, 0.0F);
    }
}

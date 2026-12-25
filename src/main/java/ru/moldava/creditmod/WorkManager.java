package ru.moldava.creditmod;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.block.BlockState;
import net.minecraft.block.CropBlock;
import net.minecraft.block.NetherWartBlock;
import net.minecraft.entity.Entity;
import net.minecraft.entity.mob.ZombieEntity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.item.AxeItem;
import net.minecraft.item.HoeItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.item.PickaxeItem;
import net.minecraft.item.ShovelItem;
import net.minecraft.registry.Registries;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.world.GameRules;
import net.minecraft.world.World;

import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;

public final class WorkManager {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Identifier WORK_DIMENSION_ID = Identifier.of("creditmod", "work");
    private static final RegistryKey<World> WORK_DIMENSION =
        RegistryKey.of(RegistryKeys.WORLD, WORK_DIMENSION_ID);
    private static final Map<String, WorkSession> ACTIVE = new HashMap<>();
    private static final Map<String, PendingPenalty> PENDING = new HashMap<>();
    private static final Map<UUID, CollectorHit> RECENT_COLLECTOR_HITS = new HashMap<>();
    private static final int PLOT_RADIUS = 15;
    private static final int FLOOR_Y = 63;
    private static int saveTicker;

    private WorkManager() {}

    public static synchronized void load(MinecraftServer server) {
        ACTIVE.clear();
        PENDING.clear();
        Path file = file(server);
        if (!Files.exists(file)) return;
        try (Reader reader = Files.newBufferedReader(file)) {
            SaveData data = GSON.fromJson(reader, SaveData.class);
            if (data != null && data.version == 2) {
                if (data.active != null) ACTIVE.putAll(data.active);
                if (data.pending != null) PENDING.putAll(data.pending);
            }
        } catch (Exception e) {
            System.err.println("[CreditMod] Не удалось загрузить наказания: " + e.getMessage());
        }
    }

    public static synchronized void save(MinecraftServer server) {
        if (server == null) return;
        try {
            Path file = file(server);
            Files.createDirectories(file.getParent());
            SaveData data = new SaveData();
            data.active = new HashMap<>(ACTIVE);
            data.pending = new HashMap<>(PENDING);
            try (Writer writer = Files.newBufferedWriter(file)) {
                GSON.toJson(data, writer);
            }
        } catch (Exception e) {
            System.err.println("[CreditMod] Не удалось сохранить наказания: " + e.getMessage());
        }
    }

    private static Path file(MinecraftServer server) {
        return server.getSavePath(WorldSavePath.ROOT).resolve("creditmod-work.json");
    }

    /** Called only when a tagged collector belonging to this player deals the fatal blow. */
    public static synchronized void prepareDeath(ServerPlayerEntity player,
                                                  net.minecraft.entity.damage.DamageSource source) {
        Entity attacker = source.getAttacker();
        String organization = null;
        if (attacker instanceof ZombieEntity zombie
            && zombie.getCommandTags().contains("creditmod_collector")
            && zombie.getCommandTags().contains("creditmod_collector_owner_" + player.getUuid())) {
            organization = zombie.getCommandTags().stream()
                .filter(tag -> tag.startsWith("creditmod_collector_org_"))
                .map(tag -> tag.substring("creditmod_collector_org_".length()))
                .findFirst().orElse(null);
        }
        // A collector may cause a fall or another delayed fatal event. Credit the
        // latest verified collector hit for up to ten seconds after it occurred.
        CollectorHit recent = RECENT_COLLECTOR_HITS.remove(player.getUuid());
        if (organization == null && recent != null && player.age - recent.playerAge <= 200) {
            organization = recent.organization;
        }
        if (organization == null) return;

        DebtRecord debt = CreditStorage.get(player.getUuid(), organization);
        if (debt == null || debt.amount <= 0 || isNonReproducible(debt.itemId)) return;

        PendingPenalty pending = new PendingPenalty();
        pending.organization = organization;
        pending.itemId = debt.itemId;
        pending.principal = debt.principal;
        pending.loanSharePercent = debt.loanSharePercent;
        pending.returnDimension = player.getServerWorld().getRegistryKey().getValue().toString();
        pending.returnX = player.getX();
        pending.returnY = player.getY();
        pending.returnZ = player.getZ();
        pending.returnYaw = player.getYaw();
        pending.returnPitch = player.getPitch();
        PENDING.put(player.getUuid().toString(), pending);

        // The inventory is confiscated before vanilla death-drop processing.
        player.getInventory().clear();
        save(player.getServer());
        player.sendMessage(Text.literal("§4Взыскатели привели приговор в исполнение. После возрождения начнётся принудительная отработка."), false);
    }

    private static boolean isNonReproducible(String itemId) {
        if (itemId == null) return true;
        return itemId.equals("minecraft:elytra")
            || itemId.equals("minecraft:dragon_egg")
            || itemId.equals("minecraft:bedrock")
            || itemId.equals("minecraft:spawner")
            || itemId.equals("minecraft:reinforced_deepslate")
            || itemId.equals("minecraft:barrier")
            || itemId.equals("minecraft:command_block")
            || itemId.equals("minecraft:structure_block")
            || itemId.equals("minecraft:jigsaw")
            || itemId.equals("minecraft:light");
    }

    public static synchronized void afterRespawn(ServerPlayerEntity player) {
        startPending(player);
    }

    public static synchronized void onJoin(ServerPlayerEntity player) {
        RECENT_COLLECTOR_HITS.remove(player.getUuid());
        String key = player.getUuid().toString();
        if (PENDING.containsKey(key)) {
            startPending(player);
            return;
        }
        WorkSession session = ACTIVE.get(key);
        if (session != null) {
            ServerWorld workWorld = player.getServer().getWorld(WORK_DIMENSION);
            if (workWorld != null) {
                ensureStructure(workWorld, player.getUuid(), session);
                DebtRecord currentDebt = CreditStorage.get(player.getUuid(), session.organization);
                if (currentDebt != null) expandToLevel(workWorld, session, currentDebt.amount);
                player.closeHandledScreen();
                player.getInventory().clear();
                player.getEnderChestInventory().clear();
                giveWorkTool(player, session);
                player.teleport(workWorld, session.plotX + 0.5, FLOOR_Y + 1.0,
                    session.plotZ + 10.5, 180.0F, 0.0F);
            }
        }
    }

    private static void startPending(ServerPlayerEntity player) {
        String key = player.getUuid().toString();
        PendingPenalty pending = PENDING.remove(key);
        if (pending == null) return;

        WorkSession session = new WorkSession();
        session.organization = pending.organization;
        session.itemId = pending.itemId;
        session.principal = pending.principal;
        session.loanSharePercent = pending.loanSharePercent;
        session.workType = workType(session.itemId);
        session.returnDimension = pending.returnDimension;
        session.returnX = pending.returnX;
        session.returnY = pending.returnY;
        session.returnZ = pending.returnZ;
        session.returnYaw = pending.returnYaw;
        session.returnPitch = pending.returnPitch;

        assignPrivatePlot(player.getUuid(), session);
        ACTIVE.put(key, session);

        ServerWorld workWorld = player.getServer().getWorld(WORK_DIMENSION);
        if (workWorld == null) {
            // Keep the session saved; it will be retried on the next join/tick.
            save(player.getServer());
            player.sendMessage(Text.literal("§cРабочее измерение ещё не загружено. Наказание сохранено и будет применено при следующем входе."), false);
            return;
        }

        ensureStructure(workWorld, player.getUuid(), session);
        DebtRecord currentDebt = CreditStorage.get(player.getUuid(), session.organization);
        if (currentDebt != null) expandToLevel(workWorld, session, currentDebt.amount);
        player.closeHandledScreen();
        player.getInventory().clear();
        player.getEnderChestInventory().clear();
        giveWorkTool(player, session);
        player.teleport(workWorld, session.plotX + 0.5, FLOOR_Y + 1.0,
            session.plotZ + 10.5, 180.0F, 0.0F);
        player.sendMessage(Text.literal("§cТы отправлен на принудительную отработку долга перед " +
            session.organization + ". Тип участка: " + session.workType +
            ". Добывай отмеченные ресурсы; подходящие предметы автоматически списываются в счёт долга."), false);
        save(player.getServer());
    }

    private static void assignPrivatePlot(UUID owner, WorkSession session) {
        long most = owner.getMostSignificantBits();
        long least = owner.getLeastSignificantBits();
        int baseX = (int) Math.floorMod(most, 180_000L) * 128;
        int baseZ = (int) Math.floorMod(least, 180_000L) * 128;
        // Every plot is on a 128-block grid; the maximum expanded radius is 39,
        // so adjacent grid cells remain physically separated. Resolve exact hash collisions.
        for (int attempt = 0; attempt < 180_000; attempt++) {
            int candidateX = (baseX + attempt * 128) % (180_000 * 128);
            boolean occupied = false;
            for (Map.Entry<String, WorkSession> entry : ACTIVE.entrySet()) {
                if (!entry.getKey().equals(owner.toString())
                    && entry.getValue().plotX == candidateX
                    && entry.getValue().plotZ == baseZ) {
                    occupied = true;
                    break;
                }
            }
            if (!occupied) {
                session.plotX = candidateX;
                session.plotZ = baseZ;
                return;
            }
        }
        // Practically unreachable; keep a deterministic fallback rather than losing the penalty.
        session.plotX = baseX;
        session.plotZ = baseZ;
    }

    private static void ensureStructure(ServerWorld world, UUID owner, WorkSession session) {
        world.getGameRules().get(GameRules.DO_TILE_DROPS).set(false, world.getServer());
        if (session.generated) return;

        int cx = session.plotX;
        int cz = session.plotZ;
        Block target = targetBlock(session.itemId);
        BlockState floor = switch (session.workType == null ? "mine" : session.workType) {
            case "forest" -> Blocks.GRASS_BLOCK.getDefaultState();
            case "field" -> Blocks.DIRT.getDefaultState();
            case "garden" -> Blocks.MOSS_BLOCK.getDefaultState();
            case "mobfarm" -> Blocks.POLISHED_ANDESITE.getDefaultState();
            default -> Blocks.STONE_BRICKS.getDefaultState();
        };
        BlockState wall = switch (session.workType == null ? "mine" : session.workType) {
            case "forest" -> Blocks.OAK_LOG.getDefaultState();
            case "field", "garden" -> Blocks.OAK_FENCE.getDefaultState();
            case "mobfarm" -> Blocks.IRON_BARS.getDefaultState();
            default -> Blocks.DEEPSLATE_BRICKS.getDefaultState();
        };
        for (int x = -PLOT_RADIUS; x <= PLOT_RADIUS; x++) {
            for (int z = -PLOT_RADIUS; z <= PLOT_RADIUS; z++) {
                world.setBlockState(new BlockPos(cx + x, FLOOR_Y, cz + z), floor, Block.NOTIFY_ALL);
                if (Math.abs(x) == PLOT_RADIUS || Math.abs(z) == PLOT_RADIUS) {
                    for (int y = FLOOR_Y + 1; y <= FLOOR_Y + 7; y++) {
                        world.setBlockState(new BlockPos(cx + x, y, cz + z), wall, Block.NOTIFY_ALL);
                    }
                }
            }
        }
        // A roof and a sealed perimeter make the work site isolated from the rest of the dimension.
        for (int x = -PLOT_RADIUS; x <= PLOT_RADIUS; x++) {
            for (int z = -PLOT_RADIUS; z <= PLOT_RADIUS; z++) {
                world.setBlockState(new BlockPos(cx + x, FLOOR_Y + 8, cz + z),
                    Blocks.GLASS.getDefaultState(), Block.NOTIFY_ALL);
            }
        }

        if ("garden".equals(session.workType)) {
            // A connected farm field: long crop rows with irrigation channels every five blocks.
            // refillTargetBlocks builds and plants the same layout for every expansion level.
            buildCropBeds(world, session);
        } else if ("forest".equals(session.workType)) {
            // Decorative saplings and canopy; the debt-bearing trunks are supplied by refillTargetBlocks.
            for (int x : new int[]{-9, -4, 4, 9}) {
                for (int dx = -2; dx <= 2; dx++) {
                    for (int dz = -2; dz <= 2; dz++) {
                        if (Math.abs(dx) + Math.abs(dz) <= 3) {
                            world.setBlockState(new BlockPos(cx + x + dx, FLOOR_Y + 5, cz + 5 + dz),
                                Blocks.OAK_LEAVES.getDefaultState(), Block.NOTIFY_ALL);
                        }
                    }
                }
            }
        } else if ("mobfarm".equals(session.workType)) {
            // Spawn floor, iron-bar service pens and a visible central farm marker.
            for (int x = -6; x <= 6; x++) {
                world.setBlockState(new BlockPos(cx + x, FLOOR_Y + 1, cz - 6),
                    Blocks.IRON_BARS.getDefaultState(), Block.NOTIFY_ALL);
                world.setBlockState(new BlockPos(cx + x, FLOOR_Y + 1, cz + 6),
                    Blocks.IRON_BARS.getDefaultState(), Block.NOTIFY_ALL);
            }
            world.setBlockState(new BlockPos(cx, FLOOR_Y + 1, cz),
                Blocks.SPAWNER.getDefaultState(), Block.NOTIFY_ALL);
            if (session.itemId.equals("minecraft:ink_sac")
                || session.itemId.equals("minecraft:glow_ink_sac")) {
                for (int x = -3; x <= 3; x++) {
                    for (int z = -3; z <= 3; z++) {
                        world.setBlockState(new BlockPos(cx + x, FLOOR_Y + 1, cz + z),
                            Blocks.WATER.getDefaultState(), Block.NOTIFY_ALL);
                    }
                }
            }
        }
        refillTargetBlocks(world, session);
        // Interior lighting and a clear spawn pad.
        for (int x : new int[]{-12, 12}) {
            for (int z : new int[]{-12, 12}) {
                world.setBlockState(new BlockPos(cx + x, FLOOR_Y + 1, cz + z),
                    Blocks.LANTERN.getDefaultState(), Block.NOTIFY_ALL);
            }
        }
        session.generated = true;
    }

    private static String workType(String itemId) {
        if (mobTypeForDrop(itemId) != null) return "mobfarm";
        if (cropBlockForItem(itemId) != null) return "garden";
        return workType(targetBlock(itemId));
    }

    /** Non-block work goods have a dedicated farm that produces the exact loan item. */
    public static boolean supportsNonBlockWorkItem(String itemId) {
        return mobTypeForDrop(itemId) != null || cropBlockForItem(itemId) != null;
    }

    private static Block cropBlockForItem(String itemId) {
        if (itemId == null) return null;
        return switch (itemId) {
            case "minecraft:wheat" -> Blocks.WHEAT;
            case "minecraft:carrot" -> Blocks.CARROTS;
            case "minecraft:potato" -> Blocks.POTATOES;
            case "minecraft:beetroot" -> Blocks.BEETROOTS;
            case "minecraft:nether_wart" -> Blocks.NETHER_WART;
            default -> null;
        };
    }

    private static String mobTypeForDrop(String itemId) {
        if (itemId == null) return null;
        return switch (itemId) {
            case "minecraft:rotten_flesh" -> "zombie";
            case "minecraft:bone", "minecraft:arrow" -> "skeleton";
            case "minecraft:string", "minecraft:spider_eye" -> "spider";
            case "minecraft:gunpowder" -> "creeper";
            case "minecraft:ender_pearl" -> "enderman";
            case "minecraft:slime_ball" -> "slime";
            case "minecraft:leather", "minecraft:beef" -> "cow";
            case "minecraft:porkchop" -> "pig";
            case "minecraft:feather", "minecraft:chicken" -> "chicken";
            case "minecraft:mutton" -> "sheep";
            case "minecraft:rabbit", "minecraft:rabbit_hide", "minecraft:rabbit_foot" -> "rabbit";
            case "minecraft:ink_sac" -> "squid";
            case "minecraft:glow_ink_sac" -> "glow_squid";
            default -> null;
        };
    }

    private static void tickMobFarm(ServerWorld world, WorkSession session) {
        if (!"mobfarm".equals(session.workType)) return;
        session.mobSpawnTicker++;
        if (session.mobSpawnTicker < 80) return;
        session.mobSpawnTicker = 0;

        Box area = new Box(
            session.plotX - 10, FLOOR_Y + 1, session.plotZ - 10,
            session.plotX + 11, FLOOR_Y + 6, session.plotZ + 11);
        String tag = "creditmod_work_mob_" + session.itemId.replace(':', '_');
        long living = world.getEntitiesByClass(MobEntity.class, area,
            mob -> mob.getCommandTags().contains(tag)).size();
        if (living >= 4) return;

        String mobId = mobTypeForDrop(session.itemId);
        if (mobId == null) return;
        Identifier entityId = Identifier.of("minecraft", mobId);
        Entity created = Registries.ENTITY_TYPE.get(entityId).create(world);
        if (!(created instanceof MobEntity mob)) return;

        boolean aquatic = "squid".equals(mobId) || "glow_squid".equals(mobId);
        int[][] offsets = aquatic
            ? new int[][]{{-2, -2}, {2, -2}, {-2, 2}, {2, 2}}
            : new int[][]{{-4, -3}, {4, -3}, {-4, 3}, {4, 3}};
        int slot = session.mobSpawnIndex++ % offsets.length;
        BlockPos spawn = new BlockPos(session.plotX + offsets[slot][0],
            FLOOR_Y + (aquatic ? 1 : 1), session.plotZ + offsets[slot][1]);
        mob.refreshPositionAndAngles(spawn.getX() + 0.5, spawn.getY(), spawn.getZ() + 0.5,
            0.0F, 0.0F);
        mob.setPersistent();
        mob.setCanPickUpLoot(false);
        mob.addCommandTag("creditmod_work_mob");
        mob.addCommandTag(tag);
        mob.setCustomName(Text.literal("Рабочий ресурс"));
        mob.setCustomNameVisible(false);
        world.spawnEntity(mob);
    }

    private static String workType(Block block) {
        if (block == null) return "mine";
        BlockState state = block.getDefaultState();
        if (state.isIn(net.minecraft.registry.tag.BlockTags.AXE_MINEABLE)) return "forest";
        if (state.isIn(net.minecraft.registry.tag.BlockTags.HOE_MINEABLE)) return "garden";
        if (state.isIn(net.minecraft.registry.tag.BlockTags.SHOVEL_MINEABLE)) return "field";
        return "mine";
    }

    private static int desiredExpansion(long remaining) {
        if (remaining > 384) return 3;
        if (remaining > 192) return 2;
        if (remaining > 64) return 1;
        return 0;
    }

    private static int plotRadius(WorkSession session) {
        return PLOT_RADIUS + session.expansionLevel * 8;
    }

    private static void expandToLevel(ServerWorld world, WorkSession session, long remaining) {
        int desired = desiredExpansion(remaining);
        BlockState wall = switch (session.workType == null ? "mine" : session.workType) {
            case "forest" -> Blocks.OAK_LOG.getDefaultState();
            case "field", "garden" -> Blocks.OAK_FENCE.getDefaultState();
            case "mobfarm" -> Blocks.IRON_BARS.getDefaultState();
            default -> Blocks.DEEPSLATE_BRICKS.getDefaultState();
        };
        BlockState floor = switch (session.workType == null ? "mine" : session.workType) {
            case "forest" -> Blocks.GRASS_BLOCK.getDefaultState();
            case "field" -> Blocks.DIRT.getDefaultState();
            case "garden" -> Blocks.MOSS_BLOCK.getDefaultState();
            case "mobfarm" -> Blocks.POLISHED_ANDESITE.getDefaultState();
            default -> Blocks.STONE_BRICKS.getDefaultState();
        };
        while (session.expansionLevel < desired) {
            int oldRadius = plotRadius(session);
            int newRadius = oldRadius + 8;
            for (int x = -newRadius; x <= newRadius; x++) {
                for (int z = -newRadius; z <= newRadius; z++) {
                    world.setBlockState(new BlockPos(session.plotX + x, FLOOR_Y, session.plotZ + z),
                        floor, Block.NOTIFY_ALL);
                    if (Math.abs(x) == newRadius || Math.abs(z) == newRadius) {
                        for (int y = FLOOR_Y + 1; y <= FLOOR_Y + 7; y++) {
                            world.setBlockState(new BlockPos(session.plotX + x, y, session.plotZ + z),
                                wall, Block.NOTIFY_ALL);
                        }
                    }
                    world.setBlockState(new BlockPos(session.plotX + x, FLOOR_Y + 8, session.plotZ + z),
                        Blocks.GLASS.getDefaultState(), Block.NOTIFY_ALL);
                }
            }
            // Open a short passage through the previous north wall, keeping the new area connected.
            for (int dx = -1; dx <= 1; dx++) {
                for (int y = FLOOR_Y + 1; y <= FLOOR_Y + 3; y++) {
                    world.setBlockState(new BlockPos(session.plotX + dx, y, session.plotZ - oldRadius),
                        Blocks.AIR.getDefaultState(), Block.NOTIFY_ALL);
                }
            }
            session.expansionLevel++;
            if ("garden".equals(session.workType)) {
                prepareCropBeds(world, session, session.expansionLevel);
            }
            refillTargetBlocks(world, session);
        }
    }

    private static void prepareCropBeds(ServerWorld world, WorkSession session, int level) {
        int rowZ = -8 - level * 8;
        for (int x : new int[]{-10, -5, 5, 10}) {
            for (int row = 0; row < 5; row++) {
                int z = rowZ + row * 2;
                BlockPos soil = new BlockPos(session.plotX + x, FLOOR_Y + 1,
                    session.plotZ + z);
                world.setBlockState(soil, Blocks.FARMLAND.getDefaultState(), Block.NOTIFY_ALL);
                world.setBlockState(soil.add(1, 0, 0), Blocks.WATER.getDefaultState(), Block.NOTIFY_ALL);
            }
        }
    }

    private static void refillTargetBlocks(ServerWorld world, WorkSession session) {
        Block crop = cropBlockForItem(session.itemId);
        if (crop != null) {
            buildCropBeds(world, session);
            return;
        }
        Block target = targetBlock(session.itemId);
        if (target == null) return;
        BlockState state = target.getDefaultState();

        for (int level = 0; level <= session.expansionLevel; level++) {
            if ("forest".equals(session.workType)) {
                int rowZ = -8 - level * 8;
                for (int x : new int[]{-9, -4, 4, 9}) {
                    // Tree-shaped debt-bearing trunks: every block cut is credited as one loan item.
                    for (int y = 0; y < 4; y++) {
                        BlockPos pos = new BlockPos(session.plotX + x, FLOOR_Y + 1 + y,
                            session.plotZ + rowZ);
                        if (world.getBlockState(pos).isAir()) world.setBlockState(pos, state, Block.NOTIFY_ALL);
                    }
                    for (int dx = -2; dx <= 2; dx++) {
                        for (int dz = -2; dz <= 2; dz++) {
                            if (Math.abs(dx) + Math.abs(dz) <= 3) {
                                BlockPos leaf = new BlockPos(session.plotX + x + dx, FLOOR_Y + 5,
                                    session.plotZ + rowZ + dz);
                                if (world.getBlockState(leaf).isAir()) {
                                    world.setBlockState(leaf, Blocks.OAK_LEAVES.getDefaultState(), Block.NOTIFY_ALL);
                                }
                            }
                        }
                    }
                }
            } else if ("field".equals(session.workType) || "garden".equals(session.workType)) {
                int startZ = -8 - level * 8;
                for (int x : new int[]{-10, -5, 5, 10}) {
                    for (int row = 0; row < 5; row++) {
                        int targetY = FLOOR_Y + 1;
                        BlockPos pos = new BlockPos(session.plotX + x, targetY,
                            session.plotZ + startZ + row * 2);
                        if (world.getBlockState(pos).isAir()) world.setBlockState(pos, state, Block.NOTIFY_ALL);
                    }
                }
            } else {
                int zOffset = level == 0 ? 12 : (PLOT_RADIUS + (level - 1) * 8) + 2;
                for (int x : new int[]{-8, -4, 0, 4, 8}) {
                    for (int y = 0; y < 3; y++) {
                        BlockPos pos = new BlockPos(session.plotX + x, FLOOR_Y + 1 + y,
                            session.plotZ - zOffset);
                        if (world.getBlockState(pos).isAir()) world.setBlockState(pos, state, Block.NOTIFY_ALL);
                    }
                }
            }
        }
    }

    private static void buildCropBeds(ServerWorld world, WorkSession session) {
        Block crop = cropBlockForItem(session.itemId);
        if (crop == null) return;
        for (int level = 0; level <= session.expansionLevel; level++) {
            int startZ = -12 - level * 8;
            for (int z = 0; z < 6; z++) {
                for (int x = -10; x <= 10; x++) {
                    BlockPos soil = new BlockPos(session.plotX + x, FLOOR_Y + 1,
                        session.plotZ + startZ + z);
                    BlockPos plant = soil.up();
                    // Irrigation channels run along the full length of the field.
                    if (Math.floorMod(x + 10, 5) == 0) {
                        world.setBlockState(soil, Blocks.WATER.getDefaultState(), Block.NOTIFY_ALL);
                        if (!world.getBlockState(plant).isAir()) {
                            world.setBlockState(plant, Blocks.AIR.getDefaultState(), Block.NOTIFY_ALL);
                        }
                    } else {
                        world.setBlockState(soil, Blocks.FARMLAND.getDefaultState(), Block.NOTIFY_ALL);
                        if (world.getBlockState(plant).isAir()) {
                            world.setBlockState(plant, crop.getDefaultState(), Block.NOTIFY_ALL);
                        }
                    }
                }
            }
        }
    }

    private static Block targetBlock(String itemId) {
        Identifier id = Identifier.tryParse(itemId);
        if (id == null) return null;
        Item item = Registries.ITEM.get(id);
        if (!(item instanceof net.minecraft.item.BlockItem blockItem)) return null;
        Block block = blockItem.getBlock();
        return block == Blocks.AIR ? null : block;
    }

    public static synchronized boolean canBreak(World world, Entity player, BlockPos pos, BlockState state) {
        if (!WORK_DIMENSION.equals(world.getRegistryKey())) return true;
        if (!(player instanceof ServerPlayerEntity serverPlayer)) return false;
        WorkSession session = ACTIVE.get(serverPlayer.getUuid().toString());
        if (session == null) return false;
        Block target = targetBlock(session.itemId);
        Block crop = cropBlockForItem(session.itemId);
        // Only the assigned, loan-share-tier tool may harvest the debt resource.
        ItemStack held = serverPlayer.getMainHandStack();
        if (held.isEmpty() || !held.isOf(workTool(session))) return false;
        boolean matchingResource = target != null ? state.isOf(target) : crop != null && state.isOf(crop);
        if (!matchingResource || !meetsRequiredToolTier(held, state)) return false;
        if (crop != null && !isMatureCrop(state)) return false;
        return Math.abs(pos.getX() - session.plotX) <= plotRadius(session)
            && Math.abs(pos.getZ() - session.plotZ) <= plotRadius(session)
            && pos.getY() > FLOOR_Y && pos.getY() < FLOOR_Y + 8;
    }

    private static boolean isMatureCrop(BlockState state) {
        if (state.getBlock() instanceof CropBlock && state.contains(CropBlock.AGE)) {
            return state.get(CropBlock.AGE) >= CropBlock.MAX_AGE;
        }
        if (state.getBlock() instanceof NetherWartBlock && state.contains(NetherWartBlock.AGE)) {
            return state.get(NetherWartBlock.AGE) >= NetherWartBlock.MAX_AGE;
        }
        return false;
    }

    private static void tickCropFarm(ServerWorld world, WorkSession session) {
        Block crop = cropBlockForItem(session.itemId);
        if (crop == null) return;
        session.cropGrowthTicker++;
        if (session.cropGrowthTicker < 600) return;
        session.cropGrowthTicker = 0;

        for (int level = 0; level <= session.expansionLevel; level++) {
            int startZ = -12 - level * 8;
            for (int z = 0; z < 6; z++) {
                for (int x = -10; x <= 10; x++) {
                    if (Math.floorMod(x + 10, 5) == 0) continue;
                    BlockPos plant = new BlockPos(session.plotX + x, FLOOR_Y + 2,
                        session.plotZ + startZ + z);
                    BlockState state = world.getBlockState(plant);
                    if (state.getBlock() != crop) continue;
                    if (state.getBlock() instanceof CropBlock && state.contains(CropBlock.AGE)) {
                        int age = state.get(CropBlock.AGE);
                        if (age < CropBlock.MAX_AGE) {
                            world.setBlockState(plant, state.with(CropBlock.AGE, age + 1), Block.NOTIFY_ALL);
                        }
                    } else if (state.getBlock() instanceof NetherWartBlock
                        && state.contains(NetherWartBlock.AGE)) {
                        int age = state.get(NetherWartBlock.AGE);
                        if (age < NetherWartBlock.MAX_AGE) {
                            world.setBlockState(plant, state.with(NetherWartBlock.AGE, age + 1), Block.NOTIFY_ALL);
                        }
                    }
                }
            }
        }
    }

    private static boolean meetsRequiredToolTier(ItemStack held, BlockState state) {
        int tier = toolTier(held.getItem());
        if (tier < 0) return false;
        if (state.isIn(net.minecraft.registry.tag.BlockTags.NEEDS_DIAMOND_TOOL)) return tier >= 4;
        if (state.isIn(net.minecraft.registry.tag.BlockTags.NEEDS_IRON_TOOL)) return tier >= 3;
        if (state.isIn(net.minecraft.registry.tag.BlockTags.NEEDS_STONE_TOOL)) return tier >= 1;
        return true;
    }

    private static int toolTier(Item item) {
        if (item == Items.WOODEN_PICKAXE || item == Items.WOODEN_AXE
            || item == Items.WOODEN_SHOVEL || item == Items.WOODEN_HOE
            || item == Items.WOODEN_SWORD) return 0;
        if (item == Items.STONE_PICKAXE || item == Items.STONE_AXE
            || item == Items.STONE_SHOVEL || item == Items.STONE_HOE
            || item == Items.STONE_SWORD) return 1;
        if (item == Items.GOLDEN_PICKAXE || item == Items.GOLDEN_AXE
            || item == Items.GOLDEN_SHOVEL || item == Items.GOLDEN_HOE
            || item == Items.GOLDEN_SWORD) return 2;
        if (item == Items.IRON_PICKAXE || item == Items.IRON_AXE
            || item == Items.IRON_SHOVEL || item == Items.IRON_HOE
            || item == Items.IRON_SWORD) return 3;
        if (item == Items.DIAMOND_PICKAXE || item == Items.DIAMOND_AXE
            || item == Items.DIAMOND_SHOVEL || item == Items.DIAMOND_HOE
            || item == Items.DIAMOND_SWORD) return 4;
        return -1;
    }

    public static synchronized void onBlockBroken(World world, Entity player, BlockPos pos, BlockState state) {
        if (!WORK_DIMENSION.equals(world.getRegistryKey())
            || !(world instanceof ServerWorld serverWorld)
            || !(player instanceof ServerPlayerEntity serverPlayer)) return;
        WorkSession session = ACTIVE.get(serverPlayer.getUuid().toString());
        if (session == null) return;
        Block target = targetBlock(session.itemId);
        Block crop = cropBlockForItem(session.itemId);
        boolean matchingResource = target != null ? state.isOf(target) : crop != null && state.isOf(crop);
        if (!matchingResource) return;

        Identifier itemId = Identifier.tryParse(session.itemId);
        if (itemId == null) return;
        Item item = Registries.ITEM.get(itemId);
        if (item == Items.AIR) return;
        ItemEntity produced = new ItemEntity(serverWorld,
            pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, new ItemStack(item, 1));
        produced.setPickupDelay(0);
        serverWorld.spawnEntity(produced);
    }

    public static synchronized boolean isWorking(UUID playerId) {
        return ACTIVE.containsKey(playerId.toString());
    }

    public static boolean isWorkWorld(World world) {
        return WORK_DIMENSION.equals(world.getRegistryKey());
    }

    public static synchronized boolean allowDamage(Entity entity,
                                                       net.minecraft.entity.damage.DamageSource source) {
        if (!(entity instanceof ServerPlayerEntity player)) return true;
        if (WORK_DIMENSION.equals(player.getWorld().getRegistryKey())) return false;

        Entity attacker = source.getAttacker();
        if (attacker instanceof ZombieEntity zombie
            && zombie.getCommandTags().contains("creditmod_collector")
            && zombie.getCommandTags().contains("creditmod_collector_owner_" + player.getUuid())) {
            String organization = zombie.getCommandTags().stream()
                .filter(tag -> tag.startsWith("creditmod_collector_org_"))
                .map(tag -> tag.substring("creditmod_collector_org_".length()))
                .findFirst().orElse(null);
            if (organization != null) RECENT_COLLECTOR_HITS.put(player.getUuid(),
                new CollectorHit(organization, player.age));
        }
        return true;
    }

    public static synchronized boolean allowDeath(Entity entity) {
        return !(entity instanceof ServerPlayerEntity player) || !isWorking(player.getUuid());
    }

    public static synchronized void tick(MinecraftServer server) {
        ServerWorld workWorld = server.getWorld(WORK_DIMENSION);
        if (workWorld == null) return;
        workWorld.getGameRules().get(GameRules.DO_TILE_DROPS).set(false, server);
        workWorld.getGameRules().get(GameRules.DO_MOB_LOOT).set(true, server);
        workWorld.getGameRules().get(GameRules.DO_MOB_GRIEFING).set(false, server);

        // Only players with an active penalty may enter the shared work dimension.
        ServerWorld overworld = server.getOverworld();
        BlockPos spawn = overworld.getSpawnPos();
        for (ServerPlayerEntity visitor : server.getPlayerManager().getPlayerList()) {
            if (WORK_DIMENSION.equals(visitor.getWorld().getRegistryKey())
                && !ACTIVE.containsKey(visitor.getUuid().toString())) {
                visitor.closeHandledScreen();
                visitor.teleport(overworld, spawn.getX() + 0.5, spawn.getY() + 1.0,
                    spawn.getZ() + 0.5, visitor.getYaw(), visitor.getPitch());
                visitor.sendMessage(Text.literal("§cВ рабочее измерение допускаются только игроки на принудительной отработке."), false);
            }
        }

        Iterator<Map.Entry<String, WorkSession>> iterator = ACTIVE.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<String, WorkSession> entry = iterator.next();
            UUID uuid;
            try { uuid = UUID.fromString(entry.getKey()); }
            catch (IllegalArgumentException ignored) { iterator.remove(); continue; }

            ServerPlayerEntity player = server.getPlayerManager().getPlayer(uuid);
            WorkSession session = entry.getValue();
            if (player == null) continue;

            DebtRecord debt = CreditStorage.get(uuid, session.organization);
            if (debt == null || debt.amount <= 0) {
                finish(player, session);
                continue;
            }

            if (!WORK_DIMENSION.equals(player.getWorld().getRegistryKey())
                || Math.abs(player.getX() - session.plotX) > plotRadius(session) - 2
                || Math.abs(player.getZ() - session.plotZ) > plotRadius(session) - 2
                || player.getY() < FLOOR_Y || player.getY() > FLOOR_Y + 7) {
                player.teleport(workWorld, session.plotX + 0.5, FLOOR_Y + 1.0,
                    session.plotZ + 10.5, 180.0F, 0.0F);
            }

            expandToLevel(workWorld, session, debt.amount);
            removeDroppedWorkTool(workWorld, session);
            keepOnlyWorkTool(player, session);
            refillTargetBlocks(workWorld, session);
            tickCropFarm(workWorld, session);
            tickMobFarm(workWorld, session);
        }

        if (++saveTicker >= 200) {
            saveTicker = 0;
            save(server);
        }
    }

    private static void removeDroppedWorkTool(ServerWorld world, WorkSession session) {
        Identifier id = Identifier.tryParse(session.toolItemId);
        if (id == null) return;
        Item tool = Registries.ITEM.get(id);
        if (tool == Items.AIR) return;
        Box area = new Box(session.plotX - plotRadius(session), FLOOR_Y,
            session.plotZ - plotRadius(session), session.plotX + plotRadius(session) + 1,
            FLOOR_Y + 12, session.plotZ + plotRadius(session) + 1);
        for (ItemEntity dropped : world.getEntitiesByClass(ItemEntity.class, area,
            entity -> entity.getStack().isOf(tool))) {
            dropped.discard();
        }
    }

    private static void keepOnlyWorkTool(ServerPlayerEntity player, WorkSession session) {
        String correctToolId = Registries.ITEM.getId(workTool(session)).toString();
        // Re-evaluate the professional tool from the actual debt item; discard stale tools
        // saved by earlier versions (e.g. a pickaxe left over for a crop debt).
        if (!correctToolId.equals(session.toolItemId)) session.toolItemId = correctToolId;
        Identifier toolId = Identifier.tryParse(session.toolItemId);
        Identifier debtItemId = Identifier.tryParse(session.itemId);
        Item tool = toolId == null ? Items.AIR : Registries.ITEM.get(toolId);
        Item debtItem = debtItemId == null ? Items.AIR : Registries.ITEM.get(debtItemId);
        DebtRecord debt = CreditStorage.get(player.getUuid(), session.organization);
        if (debt == null) return;
        boolean debtChanged = false;
        boolean hasTool = false;

        for (int i = 0; i < player.getInventory().size(); i++) {
            ItemStack stack = player.getInventory().getStack(i);
            if (stack.isEmpty()) continue;
            if (stack.getItem() == tool) {
                if (hasTool) {
                    stack.setCount(0);
                } else {
                    hasTool = true;
                    if (stack.isDamageable()) stack.setDamage(0);
                }
            } else if (stack.getItem() == debtItem) {
                int accepted = (int) Math.min((long) stack.getCount(), debt.amount);
                stack.decrement(accepted);
                debt.amount -= accepted;
                if (accepted > 0) debtChanged = true;
            } else {
                // Any resource that does not match this debt is confiscated.
                stack.setCount(0);
            }
        }
        player.getInventory().markDirty();
        if (debt.amount <= 0) {
            CreditStorage.remove(player.getUuid(), session.organization);
            CreditStorage.save(player.getServer());
            finish(player, session);
            return;
        }
        if (debtChanged) CreditStorage.save(player.getServer());
        // The assigned tool may be in any hotbar/inventory slot; do not mint a new one
        // merely because the player has selected an empty hand.
        if (!hasTool) giveWorkTool(player, session);
    }

    private static void giveWorkTool(ServerPlayerEntity player, WorkSession session) {
        ItemStack tool = new ItemStack(workTool(session));
        session.toolItemId = Registries.ITEM.getId(tool.getItem()).toString();
        tool.setDamage(0);
        player.getInventory().insertStack(tool);
        player.getInventory().markDirty();
    }

    private static Item workTool(WorkSession session) {
        Block block = targetBlock(session.itemId);
        int share = session.loanSharePercent;
        int tier = share > 0
            ? (share <= 5 ? 0 : share <= 10 ? 1 : share <= 15 ? 2 : share <= 20 ? 3 : 4)
            : (session.principal <= 5 ? 0 : session.principal <= 10 ? 1
                : session.principal <= 15 ? 2 : session.principal <= 20 ? 3 : 4);
        if ("mobfarm".equals(session.workType)) return switch (tier) {
            case 0 -> Items.WOODEN_SWORD; case 1 -> Items.STONE_SWORD; case 2 -> Items.GOLDEN_SWORD;
            case 3 -> Items.IRON_SWORD; default -> Items.DIAMOND_SWORD;
        };
        boolean cropWork = cropBlockForItem(session.itemId) != null;
        boolean axe = block != null && block.getDefaultState().isIn(net.minecraft.registry.tag.BlockTags.AXE_MINEABLE);
        boolean shovel = block != null && block.getDefaultState().isIn(net.minecraft.registry.tag.BlockTags.SHOVEL_MINEABLE);
        boolean hoe = cropWork || (block != null && block.getDefaultState().isIn(net.minecraft.registry.tag.BlockTags.HOE_MINEABLE));
        if (axe) return switch (tier) {
            case 0 -> Items.WOODEN_AXE; case 1 -> Items.STONE_AXE; case 2 -> Items.GOLDEN_AXE;
            case 3 -> Items.IRON_AXE; default -> Items.DIAMOND_AXE;
        };
        if (shovel) return switch (tier) {
            case 0 -> Items.WOODEN_SHOVEL; case 1 -> Items.STONE_SHOVEL; case 2 -> Items.GOLDEN_SHOVEL;
            case 3 -> Items.IRON_SHOVEL; default -> Items.DIAMOND_SHOVEL;
        };
        if (hoe) return switch (tier) {
            case 0 -> Items.WOODEN_HOE; case 1 -> Items.STONE_HOE; case 2 -> Items.GOLDEN_HOE;
            case 3 -> Items.IRON_HOE; default -> Items.DIAMOND_HOE;
        };
        return switch (tier) {
            case 0 -> Items.WOODEN_PICKAXE; case 1 -> Items.STONE_PICKAXE; case 2 -> Items.GOLDEN_PICKAXE;
            case 3 -> Items.IRON_PICKAXE; default -> Items.DIAMOND_PICKAXE;
        };
    }

    private static void finish(ServerPlayerEntity player, WorkSession session) {
        ACTIVE.remove(player.getUuid().toString());
        player.getInventory().clear();
        ServerWorld returnWorld = worldFromId(player.getServer(), session.returnDimension);
        if (returnWorld == null) returnWorld = player.getServer().getOverworld();
        player.teleport(returnWorld, session.returnX, session.returnY, session.returnZ,
            session.returnYaw, session.returnPitch);
        player.sendMessage(Text.literal("§aДолг погашен. Наказание завершено; ты возвращён в место смерти."), false);
        CreditStorage.save(player.getServer());
        save(player.getServer());
    }

    private static ServerWorld worldFromId(MinecraftServer server, String id) {
        Identifier identifier = Identifier.tryParse(id);
        if (identifier == null) return null;
        return server.getWorld(RegistryKey.of(RegistryKeys.WORLD, identifier));
    }

    private static final class CollectorHit {
        final String organization;
        final int playerAge;
        CollectorHit(String organization, int playerAge) {
            this.organization = organization;
            this.playerAge = playerAge;
        }
    }

    private static final class WorkSession {
        String organization;
        String itemId;
        String workType;
        long principal;
        int loanSharePercent;
        String toolItemId;
        String returnDimension;
        double returnX, returnY, returnZ;
        float returnYaw, returnPitch;
        int plotX, plotZ;
        int expansionLevel;
        int mobSpawnTicker;
        int mobSpawnIndex;
        int cropGrowthTicker;
        boolean generated;
    }

    private static final class PendingPenalty {
        String organization;
        String itemId;
        long principal;
        int loanSharePercent;
        String returnDimension;
        double returnX, returnY, returnZ;
        float returnYaw, returnPitch;
    }

    private static final class SaveData {
        int version = 2;
        Map<String, WorkSession> active = new HashMap<>();
        Map<String, PendingPenalty> pending = new HashMap<>();
    }
}

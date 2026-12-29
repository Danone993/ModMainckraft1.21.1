package ru.moldava.creditmod;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.block.Block;
import net.minecraft.command.CommandSource;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.SpawnGroup;
import net.minecraft.registry.Registry;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.minecraft.entity.passive.VillagerEntity;
import net.minecraft.entity.mob.ZombieEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.world.Heightmap;
import net.minecraft.util.math.Box;
import net.minecraft.item.Item;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.Identifier;

import java.util.List;
import java.util.Set;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public final class CreditMod implements ModInitializer {
    public static final String MOD_ID = "creditmod";
    public static final EntityType<MfoCollectorEntity> MFO_COLLECTOR_ENTITY = Registry.register(
        Registries.ENTITY_TYPE, Identifier.of(MOD_ID, "mfo_collector"),
        EntityType.Builder.create(MfoCollectorEntity::new, SpawnGroup.MONSTER)
            .dimensions(0.6F, 1.95F).build("creditmod:mfo_collector"));
    public static final EntityType<BankCollectorEntity> BANK_COLLECTOR_ENTITY = Registry.register(
        Registries.ENTITY_TYPE, Identifier.of(MOD_ID, "bank_collector"),
        EntityType.Builder.create(BankCollectorEntity::new, SpawnGroup.MONSTER)
            .dimensions(0.6F, 1.95F).build("creditmod:bank_collector"));
    private static final Set<String> ORGANIZATIONS = Set.of(
        "mfo_plains", "mfo_forest", "mfo_desert", "mfo_taiga", "mfo_savanna",
        "mfo_jungle", "mfo_swamp", "mfo_snowy_mountains",
        "bank_north", "bank_east", "bank_south", "bank_west"
    );
    private static boolean day = true;
    private static long lastDawnCycle = Long.MIN_VALUE;
    private static long totalClockTicks = 0;

    public static boolean isNight() { return !day; }
    private static final Map<UUID, HomeSelection> HOME_SELECTIONS = new HashMap<>();
    private static long organizationScanTicks = 0;

    @Override
    public void onInitialize() {
        CreditNetworking.registerServer();
        FabricDefaultAttributeRegistry.register(MFO_COLLECTOR_ENTITY, ZombieEntity.createZombieAttributes());
        FabricDefaultAttributeRegistry.register(BANK_COLLECTOR_ENTITY, ZombieEntity.createZombieAttributes());
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            CreditStorage.load(server);
            WorkManager.load(server);
            // Older Credit Mod builds disabled doTileDrops while preparing the work dimension.
            // Gamerules are saved per world, not per dimension, so old saves can retain that setting.
            // Restore vanilla block drops when this mod starts.
            if (!server.getGameRules().getBoolean(net.minecraft.world.GameRules.DO_TILE_DROPS)) {
                server.getGameRules().get(net.minecraft.world.GameRules.DO_TILE_DROPS).set(true, server);
            }
            long timeOfDay = server.getOverworld().getTimeOfDay();
            lastDawnCycle = Math.floorDiv(timeOfDay + 1000L, 24000L);
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> { CreditStorage.save(server); WorkManager.save(server); });
        ServerTickEvents.END_SERVER_TICK.register(CreditMod::tick);

        ServerLivingEntityEvents.ALLOW_DEATH.register((entity, source, amount) -> {
            if (entity instanceof ServerPlayerEntity player) {
                if (!WorkManager.allowDeath(player)) return false;
                WorkManager.prepareDeath(player, source);
            }
            return true;
        });
        ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) ->
            WorkManager.afterRespawn(newPlayer));
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) ->
            WorkManager.onJoin(handler.getPlayer()));
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) ->
            WorkManager.allowDamage(entity, source));
        PlayerBlockBreakEvents.BEFORE.register((world, player, pos, state, blockEntity) ->
            WorkManager.canBreak(world, player, pos, state));
        AttackBlockCallback.EVENT.register((player, world, hand, pos, direction) -> {
            if (!world.isClient && hand == Hand.MAIN_HAND && player instanceof ServerPlayerEntity serverPlayer
                && player.getMainHandStack().isOf(Items.WOODEN_AXE)) {
                HomeSelection selection = HOME_SELECTIONS.get(player.getUuid());
                if (selection != null) {
                    if (selection.firstCorner == null) {
                        selection.firstCorner = pos.toImmutable();
                        serverPlayer.sendMessage(Text.literal("§aПервая точка дома отмечена: " + formatPos(pos)
                            + ". Теперь нажми ПКМ деревянным топором по блоку — это будет второй угол."), false);
                    } else {
                        serverPlayer.sendMessage(Text.literal("§eПервая точка уже выбрана. Для второй точки используй ПКМ."), false);
                    }
                    return ActionResult.SUCCESS;
                }
            }
            return ActionResult.PASS;
        });

        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            if (!world.isClient && WorkManager.isWorkWorld(world)) return ActionResult.FAIL;
            if (!world.isClient && hand == Hand.MAIN_HAND && player instanceof ServerPlayerEntity serverPlayer
                && player.getMainHandStack().isOf(Items.WOODEN_AXE)) {
                HomeSelection selection = HOME_SELECTIONS.get(player.getUuid());
                if (selection != null) {
                    if (selection.firstCorner == null) {
                        serverPlayer.sendMessage(Text.literal("§cСначала отметь первый угол ЛКМ деревянным топором."), false);
                    } else {
                        finishHomeSelection(serverPlayer, world, hit.getBlockPos(), selection);
                    }
                    return ActionResult.SUCCESS;
                }
            }
            return ActionResult.PASS;
        });


        UseEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
            if (world.isClient || hand != Hand.MAIN_HAND || !(player instanceof ServerPlayerEntity serverPlayer)
                || !(entity instanceof VillagerEntity villager)) {
                return ActionResult.PASS;
            }
            if (villager.getCommandTags().contains("creditmod_mfo") || villager.getCommandTags().contains("creditmod_bank")) {
                String organization = villager.getCommandTags().stream()
                    .filter(tag -> tag.startsWith("creditmod_org_"))
                    .map(tag -> tag.substring("creditmod_org_".length()))
                    .findFirst().orElse(null);
                if (organization == null) return ActionResult.PASS;
                boolean bank = villager.getCommandTags().contains("creditmod_bank");
                ServerPlayNetworking.send(serverPlayer, new CreditNetworking.OpenCreditPayload(organization, bank));
                return ActionResult.SUCCESS;
            }
            return ActionResult.PASS;
        });

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            dispatcher.register(CommandManager.literal("credit")
                .then(CommandManager.literal("time").executes(ctx -> {
                    long timeOfDay = Math.floorMod(ctx.getSource().getWorld().getTimeOfDay(), 24000L);
                    long left = Math.floorMod(23000L - timeOfDay, 24000L);
                    ctx.getSource().sendFeedback(() -> Text.literal(
                        "§6Credit Mod §7| Игровой день: §e" + CreditStorage.getDayNumber() +
                        " §7| Фаза: " + (day ? "§eдень/рассвет" : "§9ночь") +
                        " §7| До рассвета: §f" + left + " игровых тиков."
                    ), false);
                    return 1;
                }))
                .then(CommandManager.literal("status").executes(ctx -> showDebt(ctx.getSource().getPlayerOrThrow())))
                .then(CommandManager.literal("locate")
                    .executes(ctx -> locateOrganizations(ctx.getSource().getPlayerOrThrow(), "all"))
                    .then(CommandManager.literal("mfo").executes(ctx ->
                        locateOrganizations(ctx.getSource().getPlayerOrThrow(), "mfo")))
                    .then(CommandManager.literal("bank").executes(ctx ->
                        locateOrganizations(ctx.getSource().getPlayerOrThrow(), "bank")))
                )
                .then(CommandManager.literal("borrow")
                    .then(CommandManager.argument("organization", StringArgumentType.word())
                        .suggests((ctx, builder) -> CommandSource.suggestMatching(organizationSuggestions("all"), builder))
                        .then(CommandManager.argument("amount", IntegerArgumentType.integer(1, 576))
                            .executes(ctx -> borrow(ctx.getSource().getPlayerOrThrow(),
                                resolveOrganization(StringArgumentType.getString(ctx, "organization")),
                                IntegerArgumentType.getInteger(ctx, "amount"))))))
                .then(CommandManager.literal("repay")
                    .then(CommandManager.argument("organization", StringArgumentType.word())
                        .suggests((ctx, builder) -> CommandSource.suggestMatching(organizationSuggestions("all"), builder))
                        .then(CommandManager.argument("amount", IntegerArgumentType.integer(1, 2147483647))
                            .executes(ctx -> repay(ctx.getSource().getPlayerOrThrow(),
                                resolveOrganization(StringArgumentType.getString(ctx, "organization")),
                                IntegerArgumentType.getInteger(ctx, "amount"))))))

                .then(CommandManager.literal("npc")
                    .then(CommandManager.literal("mfo")
                        .then(CommandManager.argument("organization", StringArgumentType.word())
                            .suggests((ctx, builder) -> CommandSource.suggestMatching(organizationSuggestions("mfo"), builder))
                            .executes(ctx -> spawnBanker(ctx.getSource().getPlayerOrThrow(),
                                resolveOrganization(StringArgumentType.getString(ctx, "organization")), false))))
                    .then(CommandManager.literal("bank")
                        .then(CommandManager.argument("organization", StringArgumentType.word())
                            .suggests((ctx, builder) -> CommandSource.suggestMatching(organizationSuggestions("bank"), builder))
                            .executes(ctx -> spawnBanker(ctx.getSource().getPlayerOrThrow(),
                                resolveOrganization(StringArgumentType.getString(ctx, "organization")), true))))
                )
                .then(CommandManager.literal("help").executes(ctx -> {
                    ctx.getSource().sendFeedback(() -> Text.literal(
                        "§6Credit Mod §7— ранняя версия\n" +
                        "/credit time — игровое время\n" +
                        "/credit borrow <организация> <количество> — взять займ\n" +
                        "/credit repay <организация> <количество> — погасить займ\n" +
                        "/credit status — посмотреть все долги\n" +
                        "/credit locate [mfo|bank] — найти ближайшую организацию\\n" +
                        "Организации: mfo_plains, mfo_forest, mfo_desert, mfo_taiga, mfo_savanna, mfo_jungle, mfo_swamp, mfo_snowy_mountains, bank_north, bank_east, bank_south, bank_west"
                    ), false);
                    return 1;
                }))
            );

            dispatcher.register(CommandManager.literal("homeset")
                .then(CommandManager.literal("cancel").executes(ctx -> {
                    ServerPlayerEntity player = ctx.getSource().getPlayerOrThrow();
                    HOME_SELECTIONS.remove(player.getUuid());
                    player.sendMessage(Text.literal("§eВыбор участка отменён."), false);
                    return 1;
                }))
                .then(CommandManager.argument("name", StringArgumentType.word()).executes(ctx -> {
                    ServerPlayerEntity player = ctx.getSource().getPlayerOrThrow();
                    String name = StringArgumentType.getString(ctx, "name");
                    if (name.length() > 24) {
                        player.sendMessage(Text.literal("§cНазвание должно быть не длиннее 24 символов."), false);
                        return 0;
                    }
                    HOME_SELECTIONS.put(player.getUuid(), new HomeSelection(name));
                    player.sendMessage(Text.literal("§6Регистрация дома «" + name + "». §fВозьми деревянный топор: "
                        + "ЛКМ по первому углу, затем ПКМ по противоположному углу. "
                        + "Размер участка — не более 257×129×257 блоков. /homeset cancel — отмена."), false);
                    return 1;
                }))
            );

            dispatcher.register(CommandManager.literal("home")
                .then(CommandManager.literal("list").executes(ctx -> {
                    ServerPlayerEntity player = ctx.getSource().getPlayerOrThrow();
                    List<HomeRecord> homes = CreditStorage.getHomes(player.getUuid());
                    if (homes.isEmpty()) {
                        player.sendMessage(Text.literal("§eУ тебя пока нет зарегистрированных домов."), false);
                    } else {
                        player.sendMessage(Text.literal("§6Зарегистрированные дома:"), false);
                        for (HomeRecord home : homes) {
                            player.sendMessage(Text.literal("§e" + home.name + " §7— " + home.dimension
                                + " §8[" + home.minX + "," + home.minY + "," + home.minZ + " → "
                                + home.maxX + "," + home.maxY + "," + home.maxZ + "]"), false);
                        }
                    }
                    return homes.size();
                }))
                .then(CommandManager.literal("remove")
                    .then(CommandManager.argument("name", StringArgumentType.word()).executes(ctx -> {
                        ServerPlayerEntity player = ctx.getSource().getPlayerOrThrow();
                        String name = StringArgumentType.getString(ctx, "name");
                        boolean removed = CreditStorage.removeHome(player.getUuid(), name);
                        if (removed) {
                            CreditStorage.save(player.getServer());
                            player.sendMessage(Text.literal("§aДом «" + name + "» удалён из реестра."), false);
                            return 1;
                        }
                        player.sendMessage(Text.literal("§cДом с таким названием не найден."), false);
                        return 0;
                    }))
                )
            );
        });
    }


    private static List<String> organizationSuggestions(String filter) {
        // Brigadier word arguments are command identifiers: keep them ASCII/English.
        // Localized organization names belong in screens and player-facing messages only.
        return ORGANIZATIONS.stream()
            .filter(id -> "all".equals(filter)
                || ("mfo".equals(filter) && id.startsWith("mfo_"))
                || ("bank".equals(filter) && id.startsWith("bank_")))
            .sorted()
            .toList();
    }

    private static String resolveOrganization(String value) {
        return switch (value) {
            case "Северный_банк" -> "bank_north";
            case "Восточный_банк" -> "bank_east";
            case "Южный_банк" -> "bank_south";
            case "Западный_банк" -> "bank_west";
            case "МФО_равнин" -> "mfo_plains";
            case "МФО_лесов" -> "mfo_forest";
            case "МФО_пустынь" -> "mfo_desert";
            case "МФО_тайги" -> "mfo_taiga";
            case "МФО_саванны" -> "mfo_savanna";
            case "МФО_джунглей" -> "mfo_jungle";
            case "МФО_болот" -> "mfo_swamp";
            case "МФО_снежных_гор" -> "mfo_snowy_mountains";
            default -> value;
        };
    }

    private static String organizationDisplayName(String id) {
        return switch (id) {
            case "bank_north" -> "Северный банк";
            case "bank_east" -> "Восточный банк";
            case "bank_south" -> "Южный банк";
            case "bank_west" -> "Западный банк";
            case "mfo_plains" -> "МФО равнин";
            case "mfo_forest" -> "МФО лесов";
            case "mfo_desert" -> "МФО пустынь";
            case "mfo_taiga" -> "МФО тайги";
            case "mfo_savanna" -> "МФО саванны";
            case "mfo_jungle" -> "МФО джунглей";
            case "mfo_swamp" -> "МФО болот";
            case "mfo_snowy_mountains" -> "МФО снежных гор";
            default -> id;
        };
    }

    private static int locateOrganizations(ServerPlayerEntity player, String filter) {
        ServerWorld world = player.getServerWorld();
        if (world != player.getServer().getOverworld()) {
            player.sendMessage(Text.literal("§cПоиск банков и МФО доступен только в обычном мире."), false);
            return 0;
        }
        int found = 0;
        BlockPos spawn = world.getSpawnPos();
        if ("all".equals(filter) || "bank".equals(filter)) {
            int[][] offsets = {{0, -1000}, {1000, 0}, {0, 1000}, {-1000, 0}};
            String[] ids = {"bank_north", "bank_east", "bank_south", "bank_west"};
            String[] names = {"Северный банк", "Восточный банк", "Южный банк", "Западный банк"};
            double best = Double.MAX_VALUE;
            int bestIndex = -1;
            for (int i = 0; i < offsets.length; i++) {
                BlockPos pos = CreditStorage.getOrganizationPosition(ids[i]);
                if (pos == null) pos = spawn.add(offsets[i][0], 0, offsets[i][1]);
                double distance = player.squaredDistanceTo(pos.getX() + 0.5, player.getY(), pos.getZ() + 0.5);
                if (distance < best) { best = distance; bestIndex = i; }
            }
            if (bestIndex >= 0) {
                BlockPos pos = CreditStorage.getOrganizationPosition(ids[bestIndex]);
                if (pos == null) pos = spawn.add(offsets[bestIndex][0], 0, offsets[bestIndex][1]);
                player.sendMessage(Text.literal("§6Ближайший банк: §e" + names[bestIndex]
                    + " §7— X: " + pos.getX() + ", Z: " + pos.getZ()
                    + " §8(примерно " + Math.round(Math.sqrt(best)) + " блоков)."), false);
                found++;
            }
        }
        if ("all".equals(filter) || "mfo".equals(filter)) {
            BlockPos nearest = null;
            String nearestId = null;
            double best = Double.MAX_VALUE;
            for (String id : ORGANIZATIONS) {
                if (!id.startsWith("mfo_")) continue;
                BlockPos pos = CreditStorage.getOrganizationPosition(id);
                if (pos == null) continue;
                double distance = player.squaredDistanceTo(pos.getX() + 0.5, player.getY(), pos.getZ() + 0.5);
                if (distance < best) { best = distance; nearest = pos; nearestId = id; }
            }
            if (nearest != null) {
                player.sendMessage(Text.literal("§aБлижайшее МФО: §e" + organizationDisplayName(nearestId)
                    + " §7— X: " + nearest.getX() + ", Z: " + nearest.getZ()
                    + " §8(примерно " + Math.round(Math.sqrt(best)) + " блоков)."), false);
                found++;
            } else {
                player.sendMessage(Text.literal("§eКоординаты МФО ещё не сохранены. Исследуй подходящий биом: после генерации его координаты появятся в поиске."), false);
            }
        }
        return found;
    }

    private static int spawnBanker(ServerPlayerEntity player, String organization, boolean bank) {
        if (!ORGANIZATIONS.contains(organization) || bank != organization.startsWith("bank_")) {
            player.sendMessage(Text.literal("§cОрганизация не соответствует типу NPC. МФО: mfo_..., банки: bank_..."), false);
            return 0;
        }
        VillagerEntity villager = EntityType.VILLAGER.create(player.getServerWorld());
        if (villager == null) {
            player.sendMessage(Text.literal("§cНе удалось создать NPC."), false);
            return 0;
        }
        villager.refreshPositionAndAngles(player.getX() + 1.5, player.getY(), player.getZ() + 1.5, player.getYaw(), 0);
        villager.setCustomName(Text.literal(bank ? "Банкир" : "Микрофинансовый агент"));
        villager.setCustomNameVisible(true);
        villager.setPersistent();
        villager.addCommandTag(bank ? "creditmod_bank" : "creditmod_mfo");
        villager.addCommandTag("creditmod_org_" + organization);
        player.getServerWorld().spawnEntity(villager);
        player.sendMessage(Text.literal("§aСоздан NPC организации " + organization
            + ". Нажми ПКМ по нему, чтобы открыть условия и команды."), false);
        return 1;
    }

    private static String formatPos(BlockPos pos) {
        return pos.getX() + ", " + pos.getY() + ", " + pos.getZ();
    }

    private static void finishHomeSelection(ServerPlayerEntity player, net.minecraft.world.World world,
                                            BlockPos secondCorner, HomeSelection selection) {
        BlockPos first = selection.firstCorner;
        HomeRecord home = new HomeRecord(selection.name, world.getRegistryKey().getValue().toString(),
            first.getX(), first.getY(), first.getZ(),
            secondCorner.getX(), secondCorner.getY(), secondCorner.getZ());
        if (Math.abs(home.maxX - home.minX) > 256 || Math.abs(home.maxY - home.minY) > 128
            || Math.abs(home.maxZ - home.minZ) > 256 || home.getVolume() > 4_000_000L) {
            player.sendMessage(Text.literal("§cУчасток слишком большой. Максимальные размеры: 257×129×257 блоков."), false);
            return;
        }
        if (!CreditStorage.addHome(player.getUuid(), home)) {
            player.sendMessage(Text.literal("§cДом с таким названием уже зарегистрирован. Выбери другое имя."), false);
            HOME_SELECTIONS.remove(player.getUuid());
            return;
        }
        HOME_SELECTIONS.remove(player.getUuid());
        CreditStorage.save(player.getServer());
        player.sendMessage(Text.literal("§aДом «" + home.name + "» зарегистрирован. "
            + "Теперь доступно оформление займов. Область: " + formatPos(first) + " → "
            + formatPos(secondCorner) + "."), false);
    }

    private static final class HomeSelection {
        private final String name;
        private BlockPos firstCorner;
        private HomeSelection(String name) { this.name = name; }
    }


    public static void handleGuiAction(ServerPlayerEntity player, String organization, String itemId, int amount, int action) {
        if (organization == null || !ORGANIZATIONS.contains(organization) || amount < 1 || amount > 576
            || itemId == null || itemId.length() > 128 || (action != 0 && action != 1)) {
            player.sendMessage(Text.literal("§cНекорректный запрос кредитного кабинета."), false);
            return;
        }
        boolean bank = organization.startsWith("bank_");
        if (!bank && !organization.startsWith("mfo_")) return;
        if (!isNearOrganizationNpc(player, organization)) {
            player.sendMessage(Text.literal("§cПодойди к NPC именно этой организации, чтобы выполнить операцию."), false);
            return;
        }
        if (action == 0) borrowSelected(player, organization, itemId, amount);
        else repay(player, organization, amount);
    }

    private static boolean isNearOrganizationNpc(ServerPlayerEntity player, String organization) {
        if (!ORGANIZATIONS.contains(organization)) return false;
        boolean bank = organization.startsWith("bank_");
        return !player.getServerWorld().getEntitiesByClass(VillagerEntity.class,
            player.getBoundingBox().expand(6.0),
            villager -> villager.getCommandTags().contains("creditmod_org_" + organization)
                && villager.getCommandTags().contains(bank ? "creditmod_bank" : "creditmod_mfo")).isEmpty();
    }

    private static int showDebt(ServerPlayerEntity player) {
        List<DebtRecord> debts = CreditStorage.getAll(player.getUuid());
        if (debts.isEmpty()) {
            player.sendMessage(Text.literal("§aУ тебя нет активных займов."), false);
            return 1;
        }
        player.sendMessage(Text.literal("§6Активные займы:"), false);
        for (DebtRecord debt : debts) {
            player.sendMessage(Text.literal("§e" + debt.organization + " §7— §f" + debt.amount +
                " " + debt.itemId + " §8(изначально: " + debt.principal + ")"), false);
        }
        return debts.size();
    }

    private static boolean isKnownOrganization(String organization) {
        return ORGANIZATIONS.contains(organization);
    }

    private static final Set<String> CREATIVE_ONLY_ITEM_IDS = Set.of(
        "minecraft:air", "minecraft:bedrock", "minecraft:barrier",
        "minecraft:command_block", "minecraft:chain_command_block", "minecraft:repeating_command_block",
        "minecraft:command_block_minecart", "minecraft:structure_block", "minecraft:structure_void",
        "minecraft:jigsaw", "minecraft:light", "minecraft:debug_stick", "minecraft:knowledge_book",
        "minecraft:spawner", "minecraft:end_portal_frame", "minecraft:end_portal",
        "minecraft:player_head", "minecraft:player_wall_head", "minecraft:petrified_oak_slab"
    );

    private static boolean isBorrowableItem(Item item) {
        if (item == Items.AIR) return false;
        String id = Registries.ITEM.getId(item).toString();
        if (CREATIVE_ONLY_ITEM_IDS.contains(id)) return false;
        return !id.endsWith("_spawn_egg");
    }

    private static int borrowSelected(ServerPlayerEntity player, String organization, String itemId, int amount) {
        if (WorkManager.isWorking(player.getUuid())) {
            player.sendMessage(Text.literal("§cНовые займы недоступны во время принудительной отработки."), false);
            return 0;
        }
        if (!isKnownOrganization(organization) || !isNearOrganizationNpc(player, organization)) {
            player.sendMessage(Text.literal("§cОформить займ можно только рядом с NPC нужной организации."), false);
            return 0;
        }
        if (!CreditStorage.hasHome(player.getUuid())) {
            player.sendMessage(Text.literal("§cСначала зарегистрируй хотя бы один дом: /homeset <название>."), false);
            return 0;
        }
        if (CreditStorage.get(player.getUuid(), organization) != null) {
            player.sendMessage(Text.literal("§cУ тебя уже есть непогашенный займ в " + organization + "."), false);
            return 0;
        }
        Identifier id = Identifier.tryParse(itemId);
        if (id == null || !Registries.ITEM.containsId(id)) {
            player.sendMessage(Text.literal("§cТакого предмета не существует."), false);
            return 0;
        }
        Item item = Registries.ITEM.get(id);
        if (item == Items.AIR) {
            player.sendMessage(Text.literal("§cВоздух нельзя взять в долг."), false);
            return 0;
        }
        if (!isBorrowableItem(item)) {
            player.sendMessage(Text.literal("§cЭтот предмет относится к творческим/служебным объектам и не выдаётся в займы."), false);
            return 0;
        }
        boolean bank = organization.startsWith("bank_");
        int limit = bank ? item.getMaxCount() * 3 : Math.max(1, item.getMaxCount() / 4);
        if (amount > limit) {
            player.sendMessage(Text.literal("§cЛимит этой организации для предмета: " + limit + " шт."), false);
            return 0;
        }
        ItemStack loanItems = new ItemStack(item, amount);
        player.getInventory().insertStack(loanItems);
        if (!loanItems.isEmpty()) {
            int inserted = amount - loanItems.getCount();
            if (inserted > 0) removeItems(player, itemId, inserted);
            player.sendMessage(Text.literal("§cВ инвентаре недостаточно места для займа."), false);
            return 0;
        }
        String kind = bank ? "bank" : "mfo";
        DebtRecord newDebt = new DebtRecord(organization, itemId, kind, amount, amount, CreditStorage.getDayNumber());
        newDebt.loanSharePercent = Math.max(1, Math.min(100,
            (int) ((amount * 100L + limit - 1L) / limit)));
        CreditStorage.put(player.getUuid(), organization, newDebt);
        CreditStorage.save(player.getServer());
        player.sendMessage(Text.literal("§aЗайм оформлен: " + amount + " × " + item.getName().getString()
            + " (§e" + itemId + "§a). " + (bank ? "Проценты: +50% каждые 3 игровых дня."
            : "Проценты: +100% за игровые сутки.")), false);
        return 1;
    }

    private static int borrow(ServerPlayerEntity player, String organization, int amount) {
        if (WorkManager.isWorking(player.getUuid())) {
            player.sendMessage(Text.literal("§cНовые займы недоступны во время принудительной отработки."), false);
            return 0;
        }
        if (!isKnownOrganization(organization)) {
            player.sendMessage(Text.literal("§cНеизвестная организация. Используй /credit help."), false);
            return 0;
        }
        if (!isNearOrganizationNpc(player, organization)) {
            player.sendMessage(Text.literal("§cОформить займ можно только рядом с NPC именно этой организации."), false);
            return 0;
        }
        if (!CreditStorage.hasHome(player.getUuid())) {
            player.sendMessage(Text.literal("§cСначала зарегистрируй хотя бы один дом: /homeset <название>, затем отметь два угла деревянным топором."), false);
            return 0;
        }
        if (CreditStorage.get(player.getUuid(), organization) != null) {
            player.sendMessage(Text.literal("§cУ тебя уже есть непогашенный займ в " + organization + "."), false);
            return 0;
        }
        ItemStack held = player.getMainHandStack();
        if (held.isEmpty()) {
            player.sendMessage(Text.literal("§cВозьми в основную руку предмет, который хочешь занять."), false);
            return 0;
        }
        String requestedItemId = Registries.ITEM.getId(held.getItem()).toString();
        if (!isBorrowableItem(held.getItem())) {
            player.sendMessage(Text.literal("§cЭтот предмет относится к творческим/служебным объектам и не выдаётся в займы."), false);
            return 0;
        }
        boolean bank = organization.startsWith("bank_");
        int limit = bank ? held.getMaxCount() * 3 : Math.max(1, held.getMaxCount() / 4);
        if (amount > limit) {
            player.sendMessage(Text.literal("§cЛимит этой организации: " + limit + " шт."), false);
            return 0;
        }
        ItemStack loanItems = new ItemStack(held.getItem(), amount);
        player.getInventory().insertStack(loanItems);
        if (!loanItems.isEmpty()) {
            int inserted = amount - loanItems.getCount();
            if (inserted > 0) removeItems(player, Registries.ITEM.getId(held.getItem()).toString(), inserted);
            player.sendMessage(Text.literal("§cВ инвентаре недостаточно места для займа."), false);
            return 0;
        }
        String itemId = Registries.ITEM.getId(held.getItem()).toString();
        String kind = bank ? "bank" : "mfo";
        long currentDay = CreditStorage.getDayNumber();
        DebtRecord newDebt = new DebtRecord(organization, itemId, kind, amount, amount, currentDay);
        newDebt.loanSharePercent = Math.max(1, Math.min(100,
            (int) ((amount * 100L + limit - 1L) / limit)));
        CreditStorage.put(player.getUuid(), organization, newDebt);
        CreditStorage.save(player.getServer());
        player.sendMessage(Text.literal("§aЗайм в §e" + organization + " §aоформлен: " + amount +
            " " + itemId + ". " + (bank ? "Проценты: +50% каждые 3 игровых дня." :
            "Проценты: +100% за игровые сутки.")), false);
        return 1;
    }

    private static int repay(ServerPlayerEntity player, String organization, int amount) {
        if (WorkManager.isWorking(player.getUuid())) {
            player.sendMessage(Text.literal("§cОбычное погашение недоступно во время принудительной отработки."), false);
            return 0;
        }
        if (!isNearOrganizationNpc(player, organization)) {
            player.sendMessage(Text.literal("§cПогасить займ можно только у NPC именно той организации, которой ты должен."), false);
            return 0;
        }
        DebtRecord debt = CreditStorage.get(player.getUuid(), organization);
        if (debt == null) {
            player.sendMessage(Text.literal("§cВ этой организации у тебя нет активного займа."), false);
            return 0;
        }
        if (amount > debt.amount) {
            player.sendMessage(Text.literal("§cНельзя внести больше текущего долга (" + debt.amount + ")."), false);
            return 0;
        }
        int available = countItems(player, debt.itemId);
        if (available < amount) {
            player.sendMessage(Text.literal("§cНе хватает предметов для погашения. Нужно: " + amount +
                ", найдено: " + available + " (" + debt.itemId + ")."), false);
            return 0;
        }
        removeItems(player, debt.itemId, amount);
        debt.amount -= amount;
        if (debt.amount == 0) {
            CreditStorage.remove(player.getUuid(), organization);
            player.sendMessage(Text.literal("§aЗайм в " + organization + " полностью погашен."), false);
        } else {
            player.sendMessage(Text.literal("§aВнесено: " + amount + ". Остаток в " + organization +
                ": §e" + debt.amount), false);
        }
        CreditStorage.save(player.getServer());
        return 1;
    }

    private static int countItems(ServerPlayerEntity player, String itemId) {
        Identifier id = Identifier.tryParse(itemId);
        if (id == null) return 0;
        Item target = Registries.ITEM.get(id);
        if (target == Items.AIR) return 0;
        int count = 0;
        for (int slot = 0; slot < player.getInventory().size(); slot++) {
            ItemStack stack = player.getInventory().getStack(slot);
            if (!stack.isEmpty() && stack.getItem() == target) count += stack.getCount();
        }
        return count;
    }

    private static int removeItems(ServerPlayerEntity player, String itemId, int requested) {
        Identifier id = Identifier.tryParse(itemId);
        if (id == null) return 0;
        Item target = Registries.ITEM.get(id);
        if (target == Items.AIR) return 0;
        int remaining = requested;
        for (int slot = 0; slot < player.getInventory().size() && remaining > 0; slot++) {
            ItemStack stack = player.getInventory().getStack(slot);
            if (!stack.isEmpty() && stack.getItem() == target) {
                int take = Math.min(remaining, stack.getCount());
                stack.decrement(take);
                remaining -= take;
            }
        }
        player.getInventory().markDirty();
        return requested - remaining;
    }


    private static void generateNearbyOrganizations(MinecraftServer server) {
        ServerWorld world = server.getOverworld();
        BlockPos spawn = world.getSpawnPos();
        int[][] bankOffsets = {{0, -1000}, {1000, 0}, {0, 1000}, {-1000, 0}};
        String[] bankIds = {"bank_north", "bank_east", "bank_south", "bank_west"};

        for (int i = 0; i < bankOffsets.length; i++) {
            BlockPos target = spawn.add(bankOffsets[i][0], 0, bankOffsets[i][1]);
            for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
                if (player.getServerWorld() != world || player.squaredDistanceTo(
                    target.getX() + 0.5, player.getY(), target.getZ() + 0.5) > 96 * 96) continue;
                if (!CreditStorage.isOrganizationGenerated(bankIds[i])
                    && spawnOrganizationNpc(world, target, bankIds[i], true)) {
                    CreditStorage.markOrganizationGenerated(bankIds[i]);
                    CreditStorage.save(server);
                }
                break;
            }
        }

        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            if (player.getServerWorld() != world) continue;
            BlockPos playerPos = player.getBlockPos();
            Identifier biomeId = world.getRegistryManager().get(RegistryKeys.BIOME).getId(world.getBiome(playerPos).value());
            String path = biomeId.getPath();
            String mfoId = mfoForBiome(path);
            if (mfoId == null) continue;
            int cellX = Math.floorDiv(playerPos.getX(), 250) * 250 + 125;
            int cellZ = Math.floorDiv(playerPos.getZ(), 250) * 250 + 125;
            BlockPos cell = new BlockPos(cellX, playerPos.getY(), cellZ);
            if (player.squaredDistanceTo(cellX + 0.5, player.getY(), cellZ + 0.5) > 64 * 64) continue;
            if (!CreditStorage.isOrganizationGenerated(mfoId)
                && spawnOrganizationNpc(world, cell, mfoId, false)) {
                CreditStorage.markOrganizationGenerated(mfoId);
                CreditStorage.save(server);
            }
        }
    }

    private static String mfoForBiome(String path) {
        if (path.contains("desert") || path.contains("badlands")) return "mfo_desert";
        if (path.contains("taiga")) return "mfo_taiga";
        if (path.contains("savanna")) return "mfo_savanna";
        if (path.contains("jungle") || path.contains("bamboo")) return "mfo_jungle";
        if (path.contains("swamp") || path.contains("mangrove")) return "mfo_swamp";
        if (path.contains("snow") || path.contains("ice") || path.contains("frozen") || path.contains("grove")) return "mfo_snowy_mountains";
        if (path.contains("forest") || path.contains("birch") || path.contains("dark_forest")) return "mfo_forest";
        if (path.contains("plains") || path.contains("meadow") || path.contains("river") || path.contains("beach")) return "mfo_plains";
        return null;
    }

    private static boolean hasOrganizationNpc(ServerWorld world, String organization, BlockPos center, int radius) {
        Box search = new Box(center).expand(radius);
        return !world.getEntitiesByClass(VillagerEntity.class, search,
            villager -> villager.getCommandTags().contains("creditmod_org_" + organization)).isEmpty();
    }

    private static boolean spawnOrganizationNpc(ServerWorld world, BlockPos approximate, String organization, boolean bank) {
        BlockPos surface = world.getTopPosition(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, approximate);
        buildOrganizationBuilding(world, surface, bank);
        VillagerEntity villager = EntityType.VILLAGER.create(world);
        if (villager == null) return false;
        villager.refreshPositionAndAngles(surface.getX() + 0.5, surface.getY(), surface.getZ() - 3.5, 0, 0);
        villager.setCustomName(Text.literal(bank ? "Банкир" : "Микрофинансовый агент"));
        villager.setCustomNameVisible(true);
        villager.setPersistent();
        villager.addCommandTag(bank ? "creditmod_bank" : "creditmod_mfo");
        villager.addCommandTag("creditmod_org_" + organization);
        boolean spawned = world.spawnEntity(villager);
        if (spawned) CreditStorage.setOrganizationPosition(organization, surface);
        return spawned;
    }

    /**
     * Builds a compact, fully enclosed organization building at the generated site.
     * Banks receive a larger stone-and-dark-oak hall; MFOs receive a smaller timber office.
     */
    private static void buildOrganizationBuilding(ServerWorld world, BlockPos surface, boolean bank) {
        int radiusX = bank ? 9 : 6;
        int radiusZ = bank ? 7 : 5;
        int floorY = surface.getY() - 1;
        BlockState floor = (bank ? Blocks.POLISHED_ANDESITE : Blocks.SPRUCE_PLANKS).getDefaultState();
        BlockState wall = (bank ? Blocks.STONE_BRICKS : Blocks.SPRUCE_LOG).getDefaultState();
        BlockState trim = (bank ? Blocks.POLISHED_DIORITE : Blocks.STRIPPED_SPRUCE_LOG).getDefaultState();
        BlockState roof = (bank ? Blocks.DARK_OAK_PLANKS : Blocks.SPRUCE_PLANKS).getDefaultState();
        BlockState glass = Blocks.GLASS.getDefaultState();

        for (int x = -radiusX; x <= radiusX; x++) {
            for (int z = -radiusZ; z <= radiusZ; z++) {
                world.setBlockState(surface.add(x, -1, z), floor, Block.NOTIFY_ALL);
                boolean edge = Math.abs(x) == radiusX || Math.abs(z) == radiusZ;
                if (edge) {
                    for (int y = 0; y <= 4; y++) {
                        boolean corner = Math.abs(x) == radiusX && Math.abs(z) == radiusZ;
                        BlockState part = corner ? trim : wall;
                        // Leave a two-block-wide entrance in the front wall.
                        if (z == radiusZ && x >= -1 && x <= 1 && y <= 1) continue;
                        boolean window = y >= 2 && y <= 3
                            && ((Math.abs(x) == radiusX && (z == -2 || z == -1 || z == 1 || z == 2))
                                || (Math.abs(z) == radiusZ && (x == -4 || x == -3 || x == 3 || x == 4)));
                        world.setBlockState(surface.add(x, y, z), window ? glass : part, Block.NOTIFY_ALL);
                    }
                }
            }
        }

        for (int x = -radiusX - 1; x <= radiusX + 1; x++) {
            for (int z = -radiusZ - 1; z <= radiusZ + 1; z++) {
                world.setBlockState(surface.add(x, 5, z), roof, Block.NOTIFY_ALL);
            }
        }
        // Raised central roof strip and a clear, lit entrance.
        for (int x = -2; x <= 2; x++) {
            world.setBlockState(surface.add(x, 6, 0), trim, Block.NOTIFY_ALL);
        }
        world.setBlockState(surface.add(-2, 2, radiusZ - 1), Blocks.LANTERN.getDefaultState(), Block.NOTIFY_ALL);
        world.setBlockState(surface.add(2, 2, radiusZ - 1), Blocks.LANTERN.getDefaultState(), Block.NOTIFY_ALL);
        // Service counter and a back-office feature make the interior visibly functional.
        for (int x = -2; x <= 2; x++) {
            world.setBlockState(surface.add(x, 0, -1),
                (bank ? Blocks.SMOOTH_STONE_SLAB : Blocks.SPRUCE_SLAB).getDefaultState(), Block.NOTIFY_ALL);
        }
        world.setBlockState(surface.add(0, 0, -radiusZ + 2),
            (bank ? Blocks.LECTERN : Blocks.BARREL).getDefaultState(), Block.NOTIFY_ALL);
        world.setBlockState(surface.add(-radiusX + 2, 1, -radiusZ + 2),
            Blocks.LANTERN.getDefaultState(), Block.NOTIFY_ALL);
        world.setBlockState(surface.add(radiusX - 2, 1, -radiusZ + 2),
            Blocks.LANTERN.getDefaultState(), Block.NOTIFY_ALL);
    }

    private static void tick(MinecraftServer server) {
        WorkManager.tick(server);
        organizationScanTicks++;
        if (organizationScanTicks >= 200) {
            organizationScanTicks = 0;
            generateNearbyOrganizations(server);
        }

        ServerWorld overworld = server.getOverworld();
        long timeOfDay = Math.floorMod(overworld.getTimeOfDay(), 24000L);
        day = timeOfDay < 13000L || timeOfDay >= 23000L;

        // Keep the mod's accelerated clock, but use Minecraft's actual sunrise as
        // the single boundary for interest, collector cleanup, and the next wave.
        if (totalClockTicks++ % 3 == 0) {
            overworld.setTimeOfDay(overworld.getTimeOfDay() + 4);
        } else {
            overworld.setTimeOfDay(overworld.getTimeOfDay() + 1);
        }

        long updatedTime = overworld.getTimeOfDay();
        long dawnCycle = Math.floorDiv(updatedTime + 1000L, 24000L);
        if (lastDawnCycle == Long.MIN_VALUE) {
            lastDawnCycle = dawnCycle;
        } else if (dawnCycle > lastDawnCycle) {
            lastDawnCycle = dawnCycle;
            CreditStorage.nextDay();
            CreditStorage.save(server);
            long newDay = CreditStorage.getDayNumber();
            server.getPlayerManager().broadcast(Text.literal("§eРассвет! Начался игровой день: "
                + newDay + ". Начислены проценты по займам."), false);
            for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
                for (DebtRecord debt : CreditStorage.getAll(player.getUuid())) {
                    player.sendMessage(Text.literal("§cДолг в " + debt.organization +
                        " теперь составляет " + debt.amount + " " + debt.itemId + "."), false);
                }
            }
            CollectorManager.onDawn(server, newDay);
        }

        // Refresh phase after advancing the world clock.
        long currentTime = Math.floorMod(overworld.getTimeOfDay(), 24000L);
        day = currentTime < 13000L || currentTime >= 23000L;
        CollectorManager.tick(server);
    }
}

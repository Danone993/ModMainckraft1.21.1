package ru.moldava.creditmod;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.WorldSavePath;

import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public final class WorkManager {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Map<String, WorkProgress> ACTIVE = new HashMap<>();
    private static final int BLOCKS_PER_UNIT = 20;

    private WorkManager() {}

    public static synchronized void load(MinecraftServer server) {
        ACTIVE.clear();
        Path file = file(server);
        if (!Files.exists(file)) return;
        try (Reader reader = Files.newBufferedReader(file)) {
            SaveData data = GSON.fromJson(reader, SaveData.class);
            if (data != null && data.active != null) ACTIVE.putAll(data.active);
        } catch (Exception e) {
            System.err.println("[CreditMod] Не удалось загрузить прогресс работ: " + e.getMessage());
        }
    }

    public static synchronized void save(MinecraftServer server) {
        try {
            Path file = file(server);
            Files.createDirectories(file.getParent());
            SaveData data = new SaveData();
            data.active = new HashMap<>(ACTIVE);
            try (Writer writer = Files.newBufferedWriter(file)) { GSON.toJson(data, writer); }
        } catch (Exception e) {
            System.err.println("[CreditMod] Не удалось сохранить прогресс работ: " + e.getMessage());
        }
    }

    private static Path file(MinecraftServer server) {
        return server.getSavePath(WorldSavePath.ROOT).resolve("creditmod-work.json");
    }

    public static synchronized int start(ServerPlayerEntity player, String organization) {
        DebtRecord debt = CreditStorage.get(player.getUuid(), organization);
        if (debt == null) {
            player.sendMessage(Text.literal("§cВ этой организации нет активного долга."), false);
            return 0;
        }
        String key = player.getUuid().toString();
        ACTIVE.put(key, new WorkProgress(organization, 0));
        save(player.getServer());
        player.sendMessage(Text.literal("§eРабота начата для " + organization
            + ". Каждые " + BLOCKS_PER_UNIT + " добытых блоков автоматически погашают 1 предмет долга. "
            + "Команды: /credit work status, /credit work stop."), false);
        return 1;
    }

    public static synchronized int status(ServerPlayerEntity player) {
        WorkProgress work = ACTIVE.get(player.getUuid().toString());
        if (work == null) {
            player.sendMessage(Text.literal("§7Сейчас ты не выполняешь работы."), false);
            return 0;
        }
        DebtRecord debt = CreditStorage.get(player.getUuid(), work.organization);
        if (debt == null) {
            ACTIVE.remove(player.getUuid().toString());
            save(player.getServer());
            player.sendMessage(Text.literal("§aДолг уже погашен; работа завершена."), false);
            return 1;
        }
        player.sendMessage(Text.literal("§6Отработка: §e" + work.organization + "§7 | Прогресс: "
            + work.blocksTowardUnit + "/" + BLOCKS_PER_UNIT + " блоков до следующего погашения"
            + " | Остаток долга: " + debt.amount + " " + debt.itemId), false);
        return 1;
    }

    public static synchronized int stop(ServerPlayerEntity player) {
        WorkProgress removed = ACTIVE.remove(player.getUuid().toString());
        save(player.getServer());
        player.sendMessage(Text.literal(removed == null ? "§7Работа не была активна."
            : "§eОтработка приостановлена. Уже погашенный долг сохраняется."), false);
        return 1;
    }

    public static synchronized void onBlockBroken(ServerPlayerEntity player) {
        WorkProgress work = ACTIVE.get(player.getUuid().toString());
        if (work == null || player.isSpectator() || player.isCreative()) return;
        DebtRecord debt = CreditStorage.get(player.getUuid(), work.organization);
        if (debt == null) {
            ACTIVE.remove(player.getUuid().toString());
            save(player.getServer());
            player.sendMessage(Text.literal("§aДолг полностью погашен. Отработка завершена."), false);
            return;
        }
        work.blocksTowardUnit++;
        if (work.blocksTowardUnit >= BLOCKS_PER_UNIT) {
            work.blocksTowardUnit = 0;
            debt.amount = Math.max(0, debt.amount - 1);
            if (debt.amount == 0) {
                CreditStorage.remove(player.getUuid(), work.organization);
                ACTIVE.remove(player.getUuid().toString());
                player.sendMessage(Text.literal("§aРабота завершена: долг в " + work.organization + " погашен полностью."), false);
            } else {
                player.sendMessage(Text.literal("§aОтработка засчитана: погашен 1 предмет. Остаток: "
                    + debt.amount + " " + debt.itemId + "."), false);
            }
            CreditStorage.save(player.getServer());
        }
        save(player.getServer());
    }

    private static final class WorkProgress {
        String organization;
        int blocksTowardUnit;
        WorkProgress(String organization, int blocksTowardUnit) {
            this.organization = organization;
            this.blocksTowardUnit = blocksTowardUnit;
        }
    }

    private static final class SaveData {
        Map<String, WorkProgress> active = new HashMap<>();
    }
}

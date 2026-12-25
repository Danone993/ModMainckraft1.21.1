package ru.moldava.creditmod;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.WorldSavePath;

import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

public final class WorkManager {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Map<String, WorkProgress> ACTIVE = new HashMap<>();
    // Work is abstract time-based activity: it never places, breaks, or changes blocks.
    private static final int TICKS_PER_REPAYMENT = 20 * 60 * 5; // five minutes online
    private static int saveTicker = 0;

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
        ACTIVE.put(player.getUuid().toString(), new WorkProgress(organization, 0));
        save(player.getServer());
        player.sendMessage(Text.literal("§eОтработка начата для " + organization
            + ". Каждые 5 минут активной игры погашается 1 предмет долга. "
            + "Мир не изменяется: блоки не ломаются и не ставятся. "
            + "Команды: /credit work status, /credit work stop."), false);
        return 1;
    }

    public static synchronized int status(ServerPlayerEntity player) {
        WorkProgress work = ACTIVE.get(player.getUuid().toString());
        if (work == null) {
            player.sendMessage(Text.literal("§7Сейчас отработка не активна."), false);
            return 0;
        }
        DebtRecord debt = CreditStorage.get(player.getUuid(), work.organization);
        if (debt == null) {
            ACTIVE.remove(player.getUuid().toString());
            save(player.getServer());
            player.sendMessage(Text.literal("§aДолг уже погашен; отработка завершена."), false);
            return 1;
        }
        long seconds = (TICKS_PER_REPAYMENT - work.progressTicks + 19) / 20;
        player.sendMessage(Text.literal("§6Отработка: §e" + work.organization + "§7 | До следующего погашения: "
            + seconds + " сек. активной игры | Остаток долга: " + debt.amount + " " + debt.itemId), false);
        return 1;
    }

    public static synchronized int stop(ServerPlayerEntity player) {
        WorkProgress removed = ACTIVE.remove(player.getUuid().toString());
        save(player.getServer());
        player.sendMessage(Text.literal(removed == null ? "§7Отработка не была активна."
            : "§eОтработка приостановлена. Уже погашенный долг сохранён."), false);
        return 1;
    }

    public static synchronized void tick(MinecraftServer server) {
        boolean changed = false;
        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            WorkProgress work = ACTIVE.get(player.getUuid().toString());
            if (work == null || player.isSpectator() || player.isCreative()) continue;
            DebtRecord debt = CreditStorage.get(player.getUuid(), work.organization);
            if (debt == null) {
                ACTIVE.remove(player.getUuid().toString());
                player.sendMessage(Text.literal("§aДолг полностью погашен. Отработка завершена."), false);
                changed = true;
                continue;
            }
            work.progressTicks++;
            changed = true;
            if (work.progressTicks >= TICKS_PER_REPAYMENT) {
                work.progressTicks = 0;
                debt.amount = Math.max(0, debt.amount - 1);
                if (debt.amount == 0) {
                    CreditStorage.remove(player.getUuid(), work.organization);
                    ACTIVE.remove(player.getUuid().toString());
                    player.sendMessage(Text.literal("§aОтработка завершена: долг в " + work.organization + " погашен полностью."), false);
                } else {
                    player.sendMessage(Text.literal("§aОтработка засчитана: погашен 1 предмет. Остаток: "
                        + debt.amount + " " + debt.itemId + "."), false);
                }
                CreditStorage.save(server);
            }
        }
        if (changed && ++saveTicker >= 200) {
            saveTicker = 0;
            save(server);
        }
    }

    private static final class WorkProgress {
        String organization;
        int progressTicks;
        WorkProgress(String organization, int progressTicks) {
            this.organization = organization;
            this.progressTicks = progressTicks;
        }
    }

    private static final class SaveData {
        Map<String, WorkProgress> active = new HashMap<>();
    }
}

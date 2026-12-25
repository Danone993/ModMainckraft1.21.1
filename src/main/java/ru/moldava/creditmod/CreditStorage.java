package ru.moldava.creditmod;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.WorldSavePath;

import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public final class CreditStorage {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Type MAP_TYPE = new TypeToken<Map<String, DebtRecord>>() {}.getType();
    private static final Map<String, DebtRecord> DEBTS = new HashMap<>();
    private static long dayNumber = 1;

    private CreditStorage() {}

    public static synchronized void load(MinecraftServer server) {
        DEBTS.clear();
        dayNumber = 1;
        Path file = server.getSavePath(WorldSavePath.ROOT).resolve("creditmod-data.json");
        if (!Files.exists(file)) return;
        try (Reader reader = Files.newBufferedReader(file)) {
            SaveData data = GSON.fromJson(reader, SaveData.class);
            if (data != null) {
                if (data.debts != null) DEBTS.putAll(data.debts);
                dayNumber = Math.max(1, data.dayNumber);
            }
        } catch (Exception exception) {
            System.err.println("[CreditMod] Не удалось загрузить долги: " + exception.getMessage());
        }
    }

    public static synchronized void save(MinecraftServer server) {
        Path file = server.getSavePath(WorldSavePath.ROOT).resolve("creditmod-data.json");
        try {
            Files.createDirectories(file.getParent());
            SaveData data = new SaveData();
            data.dayNumber = dayNumber;
            data.debts = new HashMap<>(DEBTS);
            try (Writer writer = Files.newBufferedWriter(file)) {
                GSON.toJson(data, writer);
            }
        } catch (Exception exception) {
            System.err.println("[CreditMod] Не удалось сохранить долги: " + exception.getMessage());
        }
    }

    public static synchronized DebtRecord get(UUID playerId) {
        return DEBTS.get(playerId.toString());
    }

    public static synchronized void put(UUID playerId, DebtRecord debt) {
        DEBTS.put(playerId.toString(), debt);
    }

    public static synchronized void remove(UUID playerId) {
        DEBTS.remove(playerId.toString());
    }

    public static synchronized long getDayNumber() {
        return dayNumber;
    }

    public static synchronized void nextDay() {
        dayNumber++;
        for (DebtRecord debt : DEBTS.values()) {
            debt.amount = Math.min(Integer.MAX_VALUE, debt.amount * 2L);
            debt.lastInterestDay = dayNumber;
        }
    }

    private static final class SaveData {
        long dayNumber = 1;
        Map<String, DebtRecord> debts = new HashMap<>();
    }
}

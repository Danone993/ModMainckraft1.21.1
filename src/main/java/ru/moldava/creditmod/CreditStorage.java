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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

public final class CreditStorage {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Type MAP_TYPE = new TypeToken<Map<String, DebtRecord>>() {}.getType();
    private static final Map<String, DebtRecord> DEBTS = new HashMap<>();
    private static final Map<String, HomeRecord> HOMES = new HashMap<>();
    private static final Set<String> GENERATED_ORGANIZATIONS = new HashSet<>();\n    private static final Map<String, int[]> ORGANIZATION_POSITIONS = new HashMap<>();
    private static long dayNumber = 1;

    private CreditStorage() {}

    public static synchronized void load(MinecraftServer server) {
        DEBTS.clear();
        HOMES.clear();
        GENERATED_ORGANIZATIONS.clear();\n        ORGANIZATION_POSITIONS.clear();
        dayNumber = 1;
        Path file = server.getSavePath(WorldSavePath.ROOT).resolve("creditmod-data.json");
        if (!Files.exists(file)) return;
        try (Reader reader = Files.newBufferedReader(file)) {
            SaveData data = GSON.fromJson(reader, SaveData.class);
            if (data != null) {
                if (data.debts != null) {
                    DEBTS.putAll(data.debts);
                }
                if (data.homes != null) HOMES.putAll(data.homes);
                if (data.generatedOrganizations != null) GENERATED_ORGANIZATIONS.addAll(data.generatedOrganizations);\n                if (data.organizationPositions != null) ORGANIZATION_POSITIONS.putAll(data.organizationPositions);
                dayNumber = Math.max(1, data.dayNumber);
                for (DebtRecord debt : DEBTS.values()) {
                    if (debt.createdDay <= 0) debt.createdDay = dayNumber;
                }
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
            data.homes = new HashMap<>(HOMES);
            data.generatedOrganizations = new HashSet<>(GENERATED_ORGANIZATIONS);\n            data.organizationPositions = new HashMap<>(ORGANIZATION_POSITIONS);
            try (Writer writer = Files.newBufferedWriter(file)) {
                GSON.toJson(data, writer);
            }
        } catch (Exception exception) {
            System.err.println("[CreditMod] Не удалось сохранить долги: " + exception.getMessage());
        }
    }

    private static String key(UUID playerId, String organization) {
        return playerId + "|" + organization;
    }

    public static synchronized DebtRecord get(UUID playerId, String organization) {
        return DEBTS.get(key(playerId, organization));
    }

    public static synchronized List<DebtRecord> getAll(UUID playerId) {
        List<DebtRecord> result = new ArrayList<>();
        String prefix = playerId + "|";
        for (Map.Entry<String, DebtRecord> entry : DEBTS.entrySet()) {
            if (entry.getKey().startsWith(prefix)) result.add(entry.getValue());
        }
        return result;
    }

    public static synchronized void put(UUID playerId, String organization, DebtRecord debt) {
        DEBTS.put(key(playerId, organization), debt);
    }

    public static synchronized void remove(UUID playerId, String organization) {
        DEBTS.remove(key(playerId, organization));
    }


    private static String homeKey(UUID playerId, String name) {
        return playerId + "|" + name.toLowerCase(java.util.Locale.ROOT);
    }

    public static synchronized boolean hasHome(UUID playerId) {
        String prefix = playerId + "|";
        return HOMES.keySet().stream().anyMatch(key -> key.startsWith(prefix));
    }

    public static synchronized List<HomeRecord> getHomes(UUID playerId) {
        List<HomeRecord> result = new ArrayList<>();
        String prefix = playerId + "|";
        for (Map.Entry<String, HomeRecord> entry : HOMES.entrySet()) {
            if (entry.getKey().startsWith(prefix)) result.add(entry.getValue());
        }
        return result;
    }

    public static synchronized boolean addHome(UUID playerId, HomeRecord home) {
        String key = homeKey(playerId, home.name);
        if (HOMES.containsKey(key)) return false;
        HOMES.put(key, home);
        return true;
    }

    public static synchronized boolean removeHome(UUID playerId, String name) {
        return HOMES.remove(homeKey(playerId, name)) != null;
    }

    public static synchronized void setOrganizationPosition(String organization, net.minecraft.util.math.BlockPos pos) {
        ORGANIZATION_POSITIONS.put(organization, new int[] {pos.getX(), pos.getY(), pos.getZ()});
    }

    public static synchronized net.minecraft.util.math.BlockPos getOrganizationPosition(String organization) {
        int[] pos = ORGANIZATION_POSITIONS.get(organization);
        if (pos == null || pos.length < 3) return null;
        return new net.minecraft.util.math.BlockPos(pos[0], pos[1], pos[2]);
    }

    public static synchronized boolean isOrganizationGenerated(String organization) {
        return GENERATED_ORGANIZATIONS.contains(organization);
    }

    public static synchronized void markOrganizationGenerated(String organization) {
        GENERATED_ORGANIZATIONS.add(organization);
    }

    public static synchronized long getDayNumber() {
        return dayNumber;
    }

    public static synchronized void nextDay() {
        dayNumber++;
        for (DebtRecord debt : DEBTS.values()) {
            if ("mfo".equals(debt.kind) && dayNumber - debt.lastInterestDay >= 1) {
                debt.amount = Math.min(Integer.MAX_VALUE, debt.amount * 2L);
                debt.lastInterestDay = dayNumber;
            } else if ("bank".equals(debt.kind) && dayNumber - debt.lastInterestDay >= 3) {
                debt.amount = Math.min(Integer.MAX_VALUE, (debt.amount * 3L + 1L) / 2L);
                debt.lastInterestDay = dayNumber;
            }
        }
    }

    private static final class SaveData {
        long dayNumber = 1;
        Map<String, DebtRecord> debts = new HashMap<>();
        Map<String, HomeRecord> homes = new HashMap<>();
        Set<String> generatedOrganizations = new HashSet<>();\n        Map<String, int[]> organizationPositions = new HashMap<>();
    }
}

package ru.moldava.creditmod;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.server.MinecraftServer;
import net.minecraft.text.Text;
import net.minecraft.server.command.CommandManager;

public final class CreditMod implements ModInitializer {
    public static final String MOD_ID = "creditmod";
    private static long phaseTicks = 0;
    private static long totalTicks = 0;
    private static boolean day = true;
    private static long dayNumber = 1;

    @Override
    public void onInitialize() {
        ServerTickEvents.END_SERVER_TICK.register(CreditMod::tick);
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
            dispatcher.register(CommandManager.literal("credit")
                .then(CommandManager.literal("time").executes(ctx -> {
                    long left = (day ? 12000L : 6000L) - phaseTicks;
                    ctx.getSource().sendFeedback(() -> Text.literal(
                        "§6Credit Mod §7| Игровой день: §e" + dayNumber +
                        " §7| Фаза: " + (day ? "§eдень" : "§9ночь") +
                        " §7| До смены: §f" + (left / 20) + " сек."
                    ), false);
                    return 1;
                }))
                .then(CommandManager.literal("help").executes(ctx -> {
                    ctx.getSource().sendFeedback(() -> Text.literal(
                        "§6Credit Mod §7— ранняя версия\n" +
                        "/credit time — игровое время\n" +
                        "Клавиша J — окно долгов (пока заглушка)."
                    ), false);
                    return 1;
                }))
            )
        );
    }

    private static void tick(MinecraftServer server) {
        phaseTicks++;
        totalTicks++;
        // 10 minutes of day + 5 minutes of night, based on real server ticks.
        // Scale vanilla world time so the visible sun follows the custom cycle.
        if (totalTicks % 3 == 0) {
            server.getOverworld().setTimeOfDay(server.getOverworld().getTimeOfDay() + 4);
        } else {
            server.getOverworld().setTimeOfDay(server.getOverworld().getTimeOfDay() + 1);
        }

        long limit = day ? 12000L : 6000L;
        if (phaseTicks >= limit) {
            phaseTicks = 0;
            if (day) {
                day = false;
                server.getPlayerManager().broadcast(Text.literal("§9Наступила ночь."), false);
            } else {
                day = true;
                dayNumber++;
                server.getPlayerManager().broadcast(Text.literal("§eНаступил новый игровой день: " + dayNumber), false);
            }
        }
    }
}

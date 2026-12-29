package ru.moldava.creditmod.client;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import ru.moldava.creditmod.CreditMod;
import net.minecraft.client.util.InputUtil;
import org.lwjgl.glfw.GLFW;
import ru.moldava.creditmod.CreditNetworking;

public final class CreditModClient implements ClientModInitializer {
    private static KeyBinding openDebtsKey;

    @Override
    public void onInitializeClient() {
        EntityRendererRegistry.register(CreditMod.MFO_COLLECTOR_ENTITY, CollectorEntityRenderer::new);
        EntityRendererRegistry.register(CreditMod.BANK_COLLECTOR_ENTITY, CollectorEntityRenderer::new);
        ClientPlayNetworking.registerGlobalReceiver(CreditNetworking.CreditStatusPayload.ID, (payload, context) -> {
            MinecraftClient client = MinecraftClient.getInstance();
            client.execute(() -> {
                if (client.currentScreen instanceof CreditScreen screen) screen.updateSummary(payload.summary());
            });
        });

        ClientPlayNetworking.registerGlobalReceiver(CreditNetworking.OpenCreditPayload.ID, (payload, context) -> {
            MinecraftClient client = MinecraftClient.getInstance();
            client.execute(() -> {
                // A delayed NPC packet must never replace a vanilla GUI
                // (command block, sign editor, inventory, chat, etc.).
                if (client.player != null && client.currentScreen == null) {
                    client.setScreen(new NpcCreditScreen(payload.organization(), payload.bank()));
                }
            });
        });

        openDebtsKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.creditmod.open_debts",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_J,
                "key.categories.misc"
        ));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (openDebtsKey.wasPressed()) {
                // Never replace an active vanilla screen (command block, chat,
                // inventory, signs, etc.) when the shortcut is pressed.
                if (client.player != null && client.getNetworkHandler() != null
                    && client.currentScreen == null) {
                    client.setScreen(new CreditScreen());
                }
            }
        });
    }
}

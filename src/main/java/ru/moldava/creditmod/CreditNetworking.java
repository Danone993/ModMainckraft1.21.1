package ru.moldava.creditmod;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.codec.PacketCodecs;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Identifier;

public final class CreditNetworking {
    private CreditNetworking() {}

    public static void registerServer() {
        PayloadTypeRegistry.playS2C().register(OpenCreditPayload.ID, OpenCreditPayload.CODEC);
        PayloadTypeRegistry.playS2C().register(CreditStatusPayload.ID, CreditStatusPayload.CODEC);
        PayloadTypeRegistry.playC2S().register(CreditActionPayload.ID, CreditActionPayload.CODEC);
        PayloadTypeRegistry.playC2S().register(CreditStatusRequestPayload.ID, CreditStatusRequestPayload.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(CreditActionPayload.ID, (payload, context) ->
            CreditMod.handleGuiAction(context.player(), payload.organization(), payload.itemId(), payload.amount(), payload.action()));
        ServerPlayNetworking.registerGlobalReceiver(CreditStatusRequestPayload.ID, (payload, context) -> {
            ServerPlayerEntity player = context.player();
            StringBuilder summary = new StringBuilder();
            for (DebtRecord debt : CreditStorage.getAll(player.getUuid())) {
                summary.append(debt.organization).append(": ").append(debt.amount)
                    .append(" × ").append(debt.itemId).append('\n');
            }
            if (summary.length() == 0) summary.append("Активных займов нет.");
            ServerPlayNetworking.send(player, new CreditStatusPayload(summary.toString()));
        });
    }

    public record OpenCreditPayload(String organization, boolean bank) implements CustomPayload {
        public static final Id<OpenCreditPayload> ID = new Id<>(Identifier.of("creditmod", "open_credit"));
        public static final PacketCodec<RegistryByteBuf, OpenCreditPayload> CODEC = PacketCodec.tuple(
            PacketCodecs.STRING, OpenCreditPayload::organization,
            PacketCodecs.BOOL, OpenCreditPayload::bank,
            OpenCreditPayload::new
        );
        @Override public Id<? extends CustomPayload> getId() { return ID; }
    }

    public record CreditActionPayload(String organization, String itemId, int amount, int action) implements CustomPayload {
        public static final Id<CreditActionPayload> ID = new Id<>(Identifier.of("creditmod", "credit_action"));
        public static final PacketCodec<RegistryByteBuf, CreditActionPayload> CODEC = PacketCodec.tuple(
            PacketCodecs.STRING, CreditActionPayload::organization,
            PacketCodecs.STRING, CreditActionPayload::itemId,
            PacketCodecs.VAR_INT, CreditActionPayload::amount,
            PacketCodecs.VAR_INT, CreditActionPayload::action,
            CreditActionPayload::new
        );
        @Override public Id<? extends CustomPayload> getId() { return ID; }
    }
    public record CreditStatusRequestPayload() implements CustomPayload {
        public static final Id<CreditStatusRequestPayload> ID = new Id<>(Identifier.of("creditmod", "credit_status_request"));
        public static final CreditStatusRequestPayload INSTANCE = new CreditStatusRequestPayload();
        public static final PacketCodec<RegistryByteBuf, CreditStatusRequestPayload> CODEC = PacketCodec.unit(INSTANCE);
        @Override public Id<? extends CustomPayload> getId() { return ID; }
    }

    public record CreditStatusPayload(String summary) implements CustomPayload {
        public static final Id<CreditStatusPayload> ID = new Id<>(Identifier.of("creditmod", "credit_status"));
        public static final PacketCodec<RegistryByteBuf, CreditStatusPayload> CODEC = PacketCodec.tuple(
            PacketCodecs.STRING, CreditStatusPayload::summary, CreditStatusPayload::new
        );
        @Override public Id<? extends CustomPayload> getId() { return ID; }
    }

}

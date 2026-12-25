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
        PayloadTypeRegistry.playC2S().register(CreditActionPayload.ID, CreditActionPayload.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(CreditActionPayload.ID, (payload, context) ->
            CreditMod.handleGuiAction(context.player(), payload.organization(), payload.amount(), payload.action()));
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

    public record CreditActionPayload(String organization, int amount, int action) implements CustomPayload {
        public static final Id<CreditActionPayload> ID = new Id<>(Identifier.of("creditmod", "credit_action"));
        public static final PacketCodec<RegistryByteBuf, CreditActionPayload> CODEC = PacketCodec.tuple(
            PacketCodecs.STRING, CreditActionPayload::organization,
            PacketCodecs.VAR_INT, CreditActionPayload::amount,
            PacketCodecs.VAR_INT, CreditActionPayload::action,
            CreditActionPayload::new
        );
        @Override public Id<? extends CustomPayload> getId() { return ID; }
    }
}

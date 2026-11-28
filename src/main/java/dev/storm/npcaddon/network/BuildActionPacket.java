package dev.storm.npcaddon.network;

import dev.storm.npcaddon.build.BuildOrders;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/**
 * Client -> server: Build tab actions. The server checks everything.
 *
 * @param design the design to preview
 * @param squad the squad to build with
 * @param value the camp radius for a preview, otherwise the job id
 */
public record BuildActionPacket(Action action, String design, String squad, int value) {
    public enum Action { LIST, PREVIEW, STOP, REMOVE, SEND }

    public static BuildActionPacket list() {
        return new BuildActionPacket(Action.LIST, "", "", 0);
    }

    public static void encode(BuildActionPacket p, FriendlyByteBuf buf) {
        buf.writeEnum(p.action);
        buf.writeUtf(p.design, 96);
        buf.writeUtf(p.squad, 32);
        buf.writeInt(p.value);
    }

    public static BuildActionPacket decode(FriendlyByteBuf buf) {
        return new BuildActionPacket(buf.readEnum(Action.class), buf.readUtf(96), buf.readUtf(32), buf.readInt());
    }

    public static void handle(BuildActionPacket p, Supplier<NetworkEvent.Context> ctxSup) {
        NetworkEvent.Context ctx = ctxSup.get();
        ctx.enqueueWork(() -> {
            ServerPlayer player = ctx.getSender();
            if (player == null) return;
            switch (p.action) {
                case PREVIEW -> BuildOrders.begin(player, p.design, p.squad, p.value);
                case STOP -> BuildOrders.stop(player, p.value);
                case REMOVE -> BuildOrders.remove(player, p.value, p.squad);
                case SEND -> BuildOrders.resume(player, p.value, p.squad);
                default -> {
                }
            }
            if (p.action != Action.PREVIEW) BuildOrders.sendMenu(player);
        });
        ctx.setPacketHandled(true);
    }
}

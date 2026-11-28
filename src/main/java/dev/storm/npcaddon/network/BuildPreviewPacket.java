package dev.storm.npcaddon.network;

import dev.storm.npcaddon.build.Designs;
import dev.storm.npcaddon.client.ClientBuild;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.block.Block;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Server -> client: the building preview to draw.
 *
 * @param anchor the first point placed, or null to clear the preview
 */
public record BuildPreviewPacket(BlockPos anchor, List<Designs.Part> parts) {
    /** More than this is not worth drawing. */
    private static final int MAX = 6000;

    public static BuildPreviewPacket clear() {
        return new BuildPreviewPacket(null, List.of());
    }

    public static void encode(BuildPreviewPacket p, FriendlyByteBuf buf) {
        buf.writeBoolean(p.anchor != null);
        if (p.anchor == null) return;
        buf.writeBlockPos(p.anchor);
        int n = Math.min(p.parts.size(), MAX);
        buf.writeVarInt(n);
        for (int i = 0; i < n; i++) {
            buf.writeBlockPos(p.parts.get(i).pos());
            buf.writeVarInt(Block.getId(p.parts.get(i).state()));
        }
    }

    public static BuildPreviewPacket decode(FriendlyByteBuf buf) {
        if (!buf.readBoolean()) return clear();
        BlockPos anchor = buf.readBlockPos();
        int n = Math.min(buf.readVarInt(), MAX);
        List<Designs.Part> parts = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            parts.add(new Designs.Part(buf.readBlockPos(), Block.stateById(buf.readVarInt())));
        }
        return new BuildPreviewPacket(anchor, parts);
    }

    public static void handle(BuildPreviewPacket p, Supplier<NetworkEvent.Context> ctxSup) {
        NetworkEvent.Context ctx = ctxSup.get();
        ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> ClientBuild.setPreview(p)));
        ctx.setPacketHandled(true);
    }
}

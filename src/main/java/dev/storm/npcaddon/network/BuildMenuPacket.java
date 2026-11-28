package dev.storm.npcaddon.network;

import dev.storm.npcaddon.client.ClientBuild;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/** Server -> client: the designs, the player's construction jobs and the squads that have builders. */
public record BuildMenuPacket(List<Option> designs, List<Job> jobs, List<String> squads, int gold, int blocksPerGold) {
    private static final int MAX = 512;

    public record Option(String id, String label) {}

    /** @param phase ordinal of the job's phase: 0 building, 1 done, 2 removing */
    public record Job(int id, String design, String squad, int phase, int placed, int total, int x, int z,
                      int builders) {}

    private static String clip(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    public static void encode(BuildMenuPacket p, FriendlyByteBuf buf) {
        buf.writeVarInt(Math.min(p.designs.size(), MAX));
        for (int i = 0; i < Math.min(p.designs.size(), MAX); i++) {
            Option o = p.designs.get(i);
            buf.writeUtf(clip(o.id, 96), 96);
            buf.writeUtf(clip(o.label, 96), 96);
        }
        buf.writeVarInt(Math.min(p.jobs.size(), MAX));
        for (int i = 0; i < Math.min(p.jobs.size(), MAX); i++) {
            Job j = p.jobs.get(i);
            buf.writeInt(j.id);
            buf.writeUtf(clip(j.design, 96), 96);
            buf.writeUtf(clip(j.squad, 32), 32);
            buf.writeVarInt(j.phase);
            buf.writeVarInt(j.placed);
            buf.writeVarInt(j.total);
            buf.writeInt(j.x);
            buf.writeInt(j.z);
            buf.writeVarInt(j.builders);
        }
        buf.writeVarInt(Math.min(p.squads.size(), MAX));
        for (int i = 0; i < Math.min(p.squads.size(), MAX); i++) buf.writeUtf(clip(p.squads.get(i), 32), 32);
        buf.writeVarInt(p.gold);
        buf.writeVarInt(p.blocksPerGold);
    }

    public static BuildMenuPacket decode(FriendlyByteBuf buf) {
        int n = Math.min(buf.readVarInt(), MAX);
        List<Option> designs = new ArrayList<>(n);
        for (int i = 0; i < n; i++) designs.add(new Option(buf.readUtf(96), buf.readUtf(96)));
        n = Math.min(buf.readVarInt(), MAX);
        List<Job> jobs = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            jobs.add(new Job(buf.readInt(), buf.readUtf(96), buf.readUtf(32), buf.readVarInt(), buf.readVarInt(),
                buf.readVarInt(), buf.readInt(), buf.readInt(), buf.readVarInt()));
        }
        n = Math.min(buf.readVarInt(), MAX);
        List<String> squads = new ArrayList<>(n);
        for (int i = 0; i < n; i++) squads.add(buf.readUtf(32));
        return new BuildMenuPacket(designs, jobs, squads, buf.readVarInt(), buf.readVarInt());
    }

    public static void handle(BuildMenuPacket p, Supplier<NetworkEvent.Context> ctxSup) {
        NetworkEvent.Context ctx = ctxSup.get();
        ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> ClientBuild.setMenu(p)));
        ctx.setPacketHandled(true);
    }
}

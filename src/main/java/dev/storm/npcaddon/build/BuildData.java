package dev.storm.npcaddon.build;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * World-saved construction jobs. A job keeps every block it means to place and what was there before, so a finished
 * structure can be taken down again. Also holds gold still owed to players who were away.
 */
public class BuildData extends SavedData {
    private static final String NAME = "npcaddon_builds";
    private final Map<Integer, Job> jobs = new LinkedHashMap<>();
    public final Map<UUID, Integer> refunds = new HashMap<>();
    private int nextId = 1;

    public enum Phase { BUILDING, DONE, REMOVING }

    /** One block of a job. */
    public static final class Item {
        public final BlockPos pos;
        public final BlockState state;
        /** What the block replaced; only meaningful while {@link #placed}. */
        public BlockState before = Blocks.AIR.defaultBlockState();
        public boolean placed;
        /** Could not be placed: not charged for. */
        public boolean skipped;

        public Item(BlockPos pos, BlockState state) {
            this.pos = pos;
            this.state = state;
        }
    }

    public static final class Job {
        public final int id;
        public final UUID owner;
        /** Ordered by an operator, who may build anywhere. */
        public final boolean operator;
        public final String dim;
        public final String design;
        public String squad;
        public Phase phase = Phase.BUILDING;
        /** Gold taken for this job and not yet given back. */
        public int paid;
        /** Bottom layer first. */
        public final List<Item> items;

        public Job(int id, UUID owner, boolean operator, String dim, String design, String squad, List<Item> items) {
            this.id = id;
            this.owner = owner;
            this.operator = operator;
            this.dim = dim;
            this.design = design;
            this.squad = squad;
            this.items = items;
        }

        public int placed() {
            return (int) items.stream().filter(i -> i.placed).count();
        }
    }

    public static BuildData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(BuildData::load, BuildData::new, NAME);
    }

    public List<Job> jobs() {
        return new ArrayList<>(jobs.values());
    }

    public Job job(int id) {
        return jobs.get(id);
    }

    int nextId() {
        return nextId++;
    }

    void add(Job job) {
        jobs.put(job.id, job);
        setDirty();
    }

    public void remove(int id) {
        if (jobs.remove(id) != null) setDirty();
    }

    public static BuildData load(CompoundTag tag) {
        BuildData data = new BuildData();
        for (Tag t : tag.getList("jobs", Tag.TAG_COMPOUND)) {
            CompoundTag c = (CompoundTag) t;
            if (!c.hasUUID("owner")) continue;
            List<BlockState> palette = new ArrayList<>();
            for (Tag p : c.getList("palette", Tag.TAG_COMPOUND)) {
                palette.add(NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(), (CompoundTag) p));
            }
            long[] pos = c.getLongArray("pos");
            int[] state = c.getIntArray("state");
            int[] before = c.getIntArray("before");
            byte[] flags = c.getByteArray("flags");
            if (state.length != pos.length || before.length != pos.length || flags.length != pos.length) continue;
            List<Item> items = new ArrayList<>(pos.length);
            for (int i = 0; i < pos.length; i++) {
                Item item = new Item(BlockPos.of(pos[i]), at(palette, state[i]));
                item.before = at(palette, before[i]);
                item.placed = (flags[i] & 1) != 0;
                item.skipped = (flags[i] & 2) != 0;
                items.add(item);
            }
            Job job = new Job(c.getInt("id"), c.getUUID("owner"), c.getBoolean("operator"), c.getString("dim"),
                c.getString("design"), c.getString("squad"), items);
            int phase = c.getInt("phase");
            if (phase >= 0 && phase < Phase.values().length) job.phase = Phase.values()[phase];
            job.paid = c.getInt("paid");
            data.jobs.put(job.id, job);
            data.nextId = Math.max(data.nextId, job.id + 1);
        }
        CompoundTag owed = tag.getCompound("refunds");
        for (String key : owed.getAllKeys()) data.refunds.put(UUID.fromString(key), owed.getInt(key));
        data.nextId = Math.max(data.nextId, tag.getInt("nextId"));
        return data;
    }

    private static BlockState at(List<BlockState> palette, int i) {
        return i >= 0 && i < palette.size() ? palette.get(i) : Blocks.AIR.defaultBlockState();
    }

    @Override
    public CompoundTag save(CompoundTag tag) {
        ListTag list = new ListTag();
        for (Job job : jobs.values()) {
            Map<Integer, Integer> index = new HashMap<>();
            ListTag palette = new ListTag();
            int n = job.items.size();
            long[] pos = new long[n];
            int[] state = new int[n];
            int[] before = new int[n];
            byte[] flags = new byte[n];
            for (int i = 0; i < n; i++) {
                Item item = job.items.get(i);
                pos[i] = item.pos.asLong();
                state[i] = paletteIndex(index, palette, item.state);
                before[i] = paletteIndex(index, palette, item.before);
                flags[i] = (byte) ((item.placed ? 1 : 0) | (item.skipped ? 2 : 0));
            }
            CompoundTag c = new CompoundTag();
            c.putInt("id", job.id);
            c.putUUID("owner", job.owner);
            c.putBoolean("operator", job.operator);
            c.putString("dim", job.dim);
            c.putString("design", job.design);
            c.putString("squad", job.squad);
            c.putInt("phase", job.phase.ordinal());
            c.putInt("paid", job.paid);
            c.put("palette", palette);
            c.putLongArray("pos", pos);
            c.putIntArray("state", state);
            c.putIntArray("before", before);
            c.putByteArray("flags", flags);
            list.add(c);
        }
        tag.put("jobs", list);
        CompoundTag owed = new CompoundTag();
        refunds.forEach((id, gold) -> owed.putInt(id.toString(), gold));
        tag.put("refunds", owed);
        tag.putInt("nextId", nextId);
        return tag;
    }

    private static int paletteIndex(Map<Integer, Integer> index, ListTag palette, BlockState state) {
        return index.computeIfAbsent(Block.getId(state), k -> {
            palette.add(NbtUtils.writeBlockState(state));
            return palette.size() - 1;
        });
    }
}

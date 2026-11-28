package dev.storm.npcaddon.group;

import dev.storm.npcaddon.build.BuildData;
import dev.storm.npcaddon.build.BuildOrders;
import dev.storm.npcaddon.build.Designs;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import noppes.npcs.entity.EntityNPCInterface;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Builder NPCs. A builder assigned to a job walks to the next block, swings and places it (or takes it down), bottom
 * layer first. Builders cannot climb: from the ground they reach any height, and a block they cannot get near is
 * placed from where they stand. The assignment is kept on the NPC until the job ends or another order.
 */
@Mod.EventBusSubscriber(modid = "npcaddon")
public final class Builders {
    private static final String TAG = "npcaddon_build";
    private static final double REACH = 4.5;
    /** Without getting closer for this long, the builder works from where it is. */
    private static final int STUCK_TICKS = 20 * 5;
    private static final int BLOCK_TICKS = 10;
    /** How often builders act. */
    private static final int STEP = 5;
    /** A block somebody stands in is retried this long before it is given up. */
    private static final int OCCUPIED_TICKS = 20 * 60;
    /** How far ahead in the order a builder looks for the nearest block. */
    private static final int CHOICE = 24;
    private static final double SPEED = 1.1;

    /** What one builder is doing right now (not saved). */
    private static final class Work {
        final ServerLevel level;
        BuildData.Item item;
        double best = Double.MAX_VALUE;
        int idle;
        int wait;

        Work(ServerLevel level) {
            this.level = level;
        }
    }

    private static final Map<UUID, Work> WORKERS = new HashMap<>();
    /** Blocks somebody stood in, and since when. */
    private static final Map<BuildData.Item, Long> OCCUPIED = new HashMap<>();
    private static MinecraftServer world;
    private static int clock;

    private Builders() {}

    static boolean isBuilding(EntityNPCInterface npc) {
        return npc.getPersistentData().contains(TAG);
    }

    /** The job the NPC is assigned to, or 0. */
    static int jobOf(EntityNPCInterface npc) {
        return npc.getPersistentData().getCompound(TAG).getInt("job");
    }

    private static boolean able(EntityNPCInterface npc, GroupData data) {
        return Recruits.canBuild(npc) && !data.isMedic(npc.getUUID()) && !SiegeCrew.isCrew(npc)
            && !Mounts.isBusy(npc) && !Retreat.isRetreating(npc) && !isBuilding(npc);
    }

    private static List<EntityNPCInterface> members(MinecraftServer server, String squad) {
        GroupData data = GroupData.get(server.overworld());
        List<EntityNPCInterface> out = new ArrayList<>();
        for (UUID id : data.members(squad)) {
            for (ServerLevel level : server.getAllLevels()) {
                if (level.getEntity(id) instanceof EntityNPCInterface npc && npc.isAlive()) {
                    out.add(npc);
                    break;
                }
            }
        }
        return out;
    }

    /** Free builders among the squad's loaded members. */
    public static int count(MinecraftServer server, String squad) {
        GroupData data = GroupData.get(server.overworld());
        return (int) members(server, squad).stream().filter(n -> able(n, data)).count();
    }

    /** Builders at work on a job. */
    public static int working(MinecraftServer server, int job) {
        int n = 0;
        for (Map.Entry<UUID, Work> e : WORKERS.entrySet()) {
            if (e.getValue().level.getServer() == server
                    && e.getValue().level.getEntity(e.getKey()) instanceof EntityNPCInterface npc
                    && npc.getPersistentData().getCompound(TAG).getInt("job") == job) n++;
        }
        return n;
    }

    /** Sends the free builders of the job's squad to it; they drop other orders. */
    public static int assign(MinecraftServer server, BuildData.Job job) {
        GroupData data = GroupData.get(server.overworld());
        int n = 0;
        for (EntityNPCInterface npc : members(server, job.squad)) {
            if (!able(npc, data) || !npc.level().dimension().location().toString().equals(job.dim)) continue;
            GroupMover.cancel(npc);
            npc.setTarget(null);
            begin(npc, job.id);
            n++;
        }
        return n;
    }

    static void begin(EntityNPCInterface npc, int job) {
        if (!(npc.level() instanceof ServerLevel level)) return;
        CompoundTag state = new CompoundTag();
        state.putInt("job", job);
        state.putBoolean("return", npc.ais.returnToStart);
        state.putInt("moving", npc.ais.getMovingType());
        npc.getPersistentData().put(TAG, state);
        npc.ais.returnToStart = false;
        npc.ais.setMovingType(0);
        GroupMover.haltPatrol(npc);
        WORKERS.put(npc.getUUID(), new Work(level));
    }

    /** Takes the NPC off its job where it stands: used before every new order. */
    public static void end(EntityNPCInterface npc) {
        CompoundTag pd = npc.getPersistentData();
        if (!pd.contains(TAG)) return;
        CompoundTag state = pd.getCompound(TAG);
        pd.remove(TAG);
        WORKERS.remove(npc.getUUID());
        npc.getNavigation().stop();
        npc.ais.setStartPos(npc.blockPosition());
        npc.ais.returnToStart = state.getBoolean("return");
        npc.ais.setMovingType(state.getInt("moving"));
    }

    /** Takes every loaded builder off the job. */
    public static void release(MinecraftServer server, int job) {
        for (UUID id : new ArrayList<>(WORKERS.keySet())) {
            Work w = WORKERS.get(id);
            if (w.level.getServer() == server && w.level.getEntity(id) instanceof EntityNPCInterface npc
                    && npc.getPersistentData().getCompound(TAG).getInt("job") == job) {
                end(npc);
            }
        }
    }

    @SubscribeEvent
    public static void onJoin(EntityJoinLevelEvent e) {
        if (e.getEntity() instanceof EntityNPCInterface npc && e.getLevel() instanceof ServerLevel level
                && isBuilding(npc)) {
            WORKERS.put(npc.getUUID(), new Work(level));
        }
    }

    @SubscribeEvent
    public static void tick(TickEvent.ServerTickEvent e) {
        if (e.phase != TickEvent.Phase.END || ++clock % STEP != 0) return;
        MinecraftServer server = e.getServer();
        if (world != server) {
            world = server;
            OCCUPIED.clear();
            WORKERS.values().removeIf(w -> w.level.getServer() != server);
        }
        if (WORKERS.isEmpty()) return;
        BuildData data = BuildData.get(server);
        for (UUID id : new ArrayList<>(WORKERS.keySet())) {
            Work w = WORKERS.get(id);
            if (w == null || !(w.level.getEntity(id) instanceof EntityNPCInterface npc)) continue;
            if (!npc.isAlive() || !isBuilding(npc)) {
                end(npc);
                WORKERS.remove(id);
                continue;
            }
            BuildData.Job job = data.job(npc.getPersistentData().getCompound(TAG).getInt("job"));
            if (job == null || job.phase == BuildData.Phase.DONE
                    || !w.level.dimension().location().toString().equals(job.dim)) {
                end(npc);
                continue;
            }
            // Fighting comes first.
            if (npc.getTarget() == null && !npc.isInteracting()) work(npc, w, data, job);
        }
    }

    private static boolean pending(BuildData.Job job, BuildData.Item item) {
        return job.phase == BuildData.Phase.REMOVING ? item.placed : !item.placed && !item.skipped;
    }

    /** The nearest of the next few blocks that nobody else is on: bottom up to build, top down to remove. */
    private static BuildData.Item choose(EntityNPCInterface npc, BuildData.Job job) {
        boolean removing = job.phase == BuildData.Phase.REMOVING;
        BuildData.Item best = null;
        double bestD = Double.MAX_VALUE;
        int seen = 0;
        int layer = 0;
        int n = job.items.size();
        for (int k = 0; k < n && seen < CHOICE; k++) {
            BuildData.Item item = job.items.get(removing ? n - 1 - k : k);
            if (!pending(job, item) || claimed(item) || !npc.level().isLoaded(item.pos)) continue;
            Long since = OCCUPIED.get(item);
            if (since != null && (npc.level().getGameTime() - since) % 60 > 10) continue;
            if (seen++ == 0) layer = item.pos.getY();
            else if (item.pos.getY() != layer) break;
            double d = npc.distanceToSqr(Vec3.atCenterOf(item.pos));
            if (d < bestD) {
                bestD = d;
                best = item;
            }
        }
        return best;
    }

    private static boolean claimed(BuildData.Item item) {
        for (Work w : WORKERS.values()) if (w.item == item) return true;
        return false;
    }

    private static void work(EntityNPCInterface npc, Work w, BuildData data, BuildData.Job job) {
        if (w.item == null || !pending(job, w.item)) {
            w.item = null;
            w.item = choose(npc, job);
            w.best = Double.MAX_VALUE;
            w.idle = 0;
            if (w.item == null) {
                if (job.items.stream().noneMatch(i -> pending(job, i))) finish(w.level, data, job);
                return;
            }
        }
        BlockPos pos = w.item.pos;
        double flat = Math.hypot(pos.getX() + 0.5 - npc.getX(), pos.getZ() + 0.5 - npc.getZ());
        if (flat < w.best - 0.5) {
            w.best = flat;
            w.idle = 0;
        } else {
            w.idle += STEP;
        }
        if (flat > REACH && w.idle < STUCK_TICKS) {
            if (npc.getNavigation().isDone() || clock % 40 == 0) {
                GroupMover.head(npc, w.level, GroupMover.grounded(w.level, Vec3.atBottomCenterOf(pos)), w.idle / 40,
                    SPEED);
            }
            return;
        }
        if (w.wait > 0) {
            w.wait -= STEP;
            return;
        }
        npc.getNavigation().stop();
        if (job.phase == BuildData.Phase.REMOVING) takeDown(npc, w.level, w.item);
        else if (!place(npc, w.level, job, w.item)) {
            w.item = null; // someone is in the way: try another block meanwhile
            return;
        }
        data.setDirty();
        w.item = null;
        w.wait = BLOCK_TICKS;
    }

    /** @return false if the block has to wait because somebody stands there */
    private static boolean place(EntityNPCInterface npc, ServerLevel level, BuildData.Job job, BuildData.Item item) {
        BlockState now = level.getBlockState(item.pos);
        if (!Designs.free(now) || level.getBlockEntity(item.pos) != null
                || !BuildOrders.mayBuild(level, job.owner, job.operator, item.pos)) {
            item.skipped = true;
            return true;
        }
        VoxelShape shape = item.state.getCollisionShape(level, item.pos);
        if (!shape.isEmpty()) {
            AABB box = shape.bounds().move(item.pos);
            List<LivingEntity> inside = level.getEntitiesOfClass(LivingEntity.class, box, LivingEntity::isAlive);
            if (!inside.isEmpty()) {
                long since = OCCUPIED.computeIfAbsent(item, k -> level.getGameTime());
                if (level.getGameTime() - since > OCCUPIED_TICKS) item.skipped = true;
                // A builder in its own way steps aside.
                if (inside.contains(npc)) {
                    Vec3 away = npc.position().subtract(Vec3.atBottomCenterOf(item.pos)).multiply(1, 0, 1);
                    away = away.lengthSqr() < 0.01 ? new Vec3(1, 0, 0) : away.normalize();
                    Vec3 to = npc.position().add(away.scale(2));
                    npc.getNavigation().moveTo(to.x, to.y, to.z, SPEED);
                }
                return false;
            }
        }
        OCCUPIED.remove(item);
        item.before = now;
        item.placed = true;
        // No neighbour updates: blocks keep the shape the design gave them until the job is finished.
        level.setBlock(item.pos, item.state, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
        effects(npc, level, item.pos, item.state, true);
        return true;
    }

    /** Puts back what was there, unless somebody has since built something else in the spot. */
    private static void takeDown(EntityNPCInterface npc, ServerLevel level, BuildData.Item item) {
        BlockState now = level.getBlockState(item.pos);
        item.placed = false;
        item.skipped = true;
        if (now.getBlock() != item.state.getBlock() && !Designs.free(now)) return;
        // A container somebody filled is left alone.
        if (level.getBlockEntity(item.pos) instanceof net.minecraft.world.Container c && !c.isEmpty()) return;
        level.setBlock(item.pos, item.before, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
        effects(npc, level, item.pos, item.state, false);
    }

    private static void effects(EntityNPCInterface npc, ServerLevel level, BlockPos pos, BlockState state,
            boolean placing) {
        npc.getLookControl().setLookAt(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
        npc.swing(InteractionHand.MAIN_HAND);
        SoundType sound = state.getSoundType();
        level.playSound(null, pos, placing ? sound.getPlaceSound() : sound.getBreakSound(), SoundSource.BLOCKS,
            (sound.getVolume() + 1) / 2, sound.getPitch() * 0.8f);
    }

    private static void finish(ServerLevel level, BuildData data, BuildData.Job job) {
        boolean removing = job.phase == BuildData.Phase.REMOVING;
        // Let fences, walls and the like join up (and neighbours notice what changed).
        for (BuildData.Item item : job.items) {
            if (!level.isLoaded(item.pos)) continue;
            BlockState now = level.getBlockState(item.pos);
            BlockState joined = Block.updateFromNeighbourShapes(now, level, item.pos);
            if (joined != now && !joined.isAir()) {
                level.setBlock(item.pos, joined, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
            }
        }
        ServerPlayer owner = level.getServer().getPlayerList().getPlayer(job.owner);
        String text;
        if (removing) {
            data.remove(job.id);
            text = job.design + " has been taken down";
        } else {
            int skipped = (int) job.items.stream().filter(i -> i.skipped).count();
            BuildOrders.refund(level.getServer(), job, skipped);
            job.items.removeIf(i -> !i.placed);
            job.phase = BuildData.Phase.DONE;
            if (job.items.isEmpty()) data.remove(job.id);
            text = job.design + " is finished" + (skipped > 0 ? " (" + skipped + " blocks left out)" : "");
        }
        data.setDirty();
        release(level.getServer(), job.id);
        if (owner != null) owner.sendSystemMessage(Component.literal(text));
    }
}

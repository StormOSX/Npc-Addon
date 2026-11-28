package dev.storm.npcaddon.build;

import dev.storm.npcaddon.Config;
import dev.storm.npcaddon.group.Builders;
import dev.storm.npcaddon.group.Recruits;
import dev.storm.npcaddon.group.WandAim;
import dev.storm.npcaddon.item.ModItems;
import dev.storm.npcaddon.network.BuildMenuPacket;
import dev.storm.npcaddon.network.BuildPreviewPacket;
import dev.storm.npcaddon.network.Net;
import dev.storm.npcaddon.territory.Territory;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Construction orders. A player picks a design in the Build tab, places its preview with the command wand and confirms;
 * the price in gold is taken and the squad's builders start. Players build anywhere but inside other factions'
 * territory, only with their own squads.
 */
@Mod.EventBusSubscriber(modid = "npcaddon")
public final class BuildOrders {
    /** Never built by anyone. */
    private static final TagKey<Block> NEVER = tag("build_never");
    /** Too valuable (or too powerful) to be bought with gold; operators may still build them. */
    private static final TagKey<Block> FORBIDDEN = tag("build_forbidden");
    private static final double REACH = 96;
    private static int clock;

    /** A preview a player is placing. */
    private static final class Session {
        final Designs.Design design;
        final String squad;
        final int radius;
        BlockPos first;
        BlockPos second;
        Vec3 viewer = Vec3.ZERO;
        Rotation rotation = Rotation.NONE;
        long seed;
        List<Designs.Part> parts = List.of();
        String dim = "";
        /** For a described design: the words, the model's blocks and the request being waited for (0 = none). */
        String instruction = "";
        List<Designs.Part> described;
        int waiting;

        Session(Designs.Design design, String squad, int radius) {
            this.design = design;
            this.squad = squad;
            this.radius = radius;
        }
    }

    private static final Map<UUID, Session> SESSIONS = new HashMap<>();
    private static int requests;

    private BuildOrders() {}

    private static TagKey<Block> tag(String name) {
        return TagKey.create(net.minecraft.core.registries.Registries.BLOCK, new ResourceLocation("npcaddon", name));
    }

    private static void tell(ServerPlayer p, String text) {
        p.sendSystemMessage(Component.literal(text));
    }

    public static boolean active(ServerPlayer p) {
        return SESSIONS.containsKey(p.getUUID());
    }

    public static int price(int blocks) {
        int per = Config.BLOCKS_PER_GOLD.get();
        return (blocks + per - 1) / per;
    }

    /** Whether a job ordered by this player may change this spot. */
    public static boolean mayBuild(ServerLevel level, UUID player, boolean operator, BlockPos pos) {
        if (level.isOutsideBuildHeight(pos) || !level.getWorldBorder().isWithinBounds(pos)) return false;
        return operator || !Territory.forbids(level, player, pos);
    }

    private static boolean allowed(BlockState state, boolean operator) {
        return !state.is(NEVER) && (operator || !state.is(FORBIDDEN));
    }

    // ---------------- preview

    public static void begin(ServerPlayer p, String designId, String squad, int radius, String instruction) {
        Designs.Design design = Designs.find(designId);
        if (design == null) {
            tell(p, "That design is no longer available");
            return;
        }
        if (design.kind() == Designs.Kind.AREA) {
            // Requests cost the server owner money.
            if (!p.hasPermissions(2)) {
                tell(p, "Only operators can describe designs");
                return;
            }
            if (instruction.isBlank()) {
                tell(p, "Type what to build first");
                return;
            }
        }
        if (!Recruits.manages(p, squad)) {
            tell(p, "Name one of your own squads to build with");
            return;
        }
        if (Builders.count(p.server, squad) == 0) {
            tell(p, "'" + squad + "' has no free builders: hire a builder recruit");
            return;
        }
        if (!p.getAbilities().mayBuild) {
            tell(p, "You cannot build in this game mode");
            return;
        }
        Session s = new Session(design, squad, radius);
        s.seed = p.getRandom().nextLong();
        s.instruction = instruction.strip();
        SESSIONS.put(p.getUUID(), s);
        if (!p.getInventory().contains(new ItemStack(ModItems.WAND.get()))) {
            ItemStack wand = new ItemStack(ModItems.WAND.get());
            if (!p.getInventory().add(wand)) p.drop(wand, false);
        }
        String where = switch (design.kind()) {
            case LINE -> "both ends";
            case AREA -> "two opposite corners of the area, from the side you want to be behind";
            default -> "the spot";
        };
        String again = switch (design.kind()) {
            case FILE, PIECE -> "to turn it";
            case AREA -> "to ask again (another request)";
            default -> "for another version";
        };
        tell(p, "Placing " + design.label() + " with the command wand: right-click " + where + ", Ctrl + right-click "
            + again + ", sneak + right-click to build, left-click to cancel");
    }

    public static void cancelPreview(ServerPlayer p) {
        if (SESSIONS.remove(p.getUUID()) != null) {
            send(p, BuildPreviewPacket.clear());
            tell(p, "Building preview cancelled");
        }
    }

    /** A command wand click while a preview is being placed. */
    public static void click(ServerPlayer p, boolean right, boolean ctrl) {
        Session s = SESSIONS.get(p.getUUID());
        if (s == null) return;
        if (!right) {
            cancelPreview(p);
            return;
        }
        if (p.isShiftKeyDown()) {
            confirm(p, s);
            return;
        }
        if (ctrl) {
            if (s.first == null) return;
            if (s.design.kind() == Designs.Kind.AREA) {
                if (s.second != null && s.waiting == 0) ask(p, s);
                return;
            }
            if (s.design.kind() == Designs.Kind.FILE || s.design.kind() == Designs.Kind.PIECE) {
                s.rotation = s.rotation.getRotated(Rotation.CLOCKWISE_90);
            } else {
                s.seed = p.getRandom().nextLong();
            }
            update(p, s);
            return;
        }
        HitResult hit = p.pick(REACH, 1.0F, false);
        if (!(hit instanceof BlockHitResult bh) || hit.getType() != HitResult.Type.BLOCK) {
            tell(p, "Aim at a block within " + (int) REACH + " blocks");
            return;
        }
        BlockPos at = p.level().getBlockState(bh.getBlockPos()).canBeReplaced() ? bh.getBlockPos()
            : bh.getBlockPos().relative(bh.getDirection());
        String dim = p.level().dimension().location().toString();
        boolean area = s.design.kind() == Designs.Kind.AREA;
        boolean second = (area || s.design.kind() == Designs.Kind.LINE) && s.first != null && s.second == null
            && dim.equals(s.dim);
        if (second && area) {
            int dx = Math.abs(at.getX() - s.first.getX()) + 1;
            int dz = Math.abs(at.getZ() - s.first.getZ()) + 1;
            if (Math.min(dx, dz) < AreaPlan.MIN_SIDE || Math.max(dx, dz) > AreaPlan.MAX_SIDE) {
                tell(p, "The area must be " + AreaPlan.MIN_SIDE + " to " + AreaPlan.MAX_SIDE + " blocks on each side");
                return;
            }
            s.second = at;
            s.viewer = p.position();
            ask(p, s);
            return;
        }
        if (second) {
            if (Math.max(Math.abs(at.getX() - s.first.getX()), Math.abs(at.getZ() - s.first.getZ())) >= Designs.MAX_LINE) {
                tell(p, "Too long: at most " + Designs.MAX_LINE + " blocks");
                return;
            }
            s.second = at;
        } else {
            s.first = at;
            s.second = null;
            s.dim = dim;
            // A new area: whatever the model said about the old one no longer fits.
            s.described = null;
            s.waiting = 0;
            s.parts = List.of();
        }
        s.viewer = p.position();
        update(p, s);
    }

    /** Works the plan out again and shows it. */
    private static void update(ServerPlayer p, Session s) {
        ServerLevel level = p.serverLevel();
        if (s.first == null || !level.dimension().location().toString().equals(s.dim)) return;
        boolean area = s.design.kind() == Designs.Kind.AREA;
        if ((area || s.design.kind() == Designs.Kind.LINE) && s.second == null) {
            send(p, new BuildPreviewPacket(s.first, List.of()));
            p.displayClientMessage(Component.literal(area ? "First corner set: right-click the opposite corner"
                : "First end set: right-click the other end"), true);
            return;
        }
        if (area && s.described == null) return;
        List<Designs.Part> raw = switch (s.design.kind()) {
            case LINE -> Designs.alongLine(level, s.design, s.first, s.second, s.viewer, s.seed);
            case RING -> Designs.ring(level, s.first, s.radius, s.viewer, s.seed);
            case AREA -> s.described;
            default -> Designs.placed(level, s.design, s.first, s.rotation);
        };
        boolean operator = p.hasPermissions(2);
        List<Designs.Part> parts = new ArrayList<>();
        int blocked = 0;
        for (Designs.Part part : raw) {
            if (!allowed(part.state(), operator)) continue;
            if (!mayBuild(level, p.getUUID(), operator, part.pos())) blocked++;
            else if (Designs.free(level.getBlockState(part.pos()))) parts.add(part);
        }
        parts.sort(Comparator.comparingInt((Designs.Part part) -> part.pos().getY()));
        s.parts = parts;
        send(p, new BuildPreviewPacket(s.first, parts));
        String text = parts.isEmpty() ? "Nothing can be built there"
            : parts.size() + " blocks, " + price(parts.size()) + " gold: sneak + right-click to build";
        if (blocked > 0) text += " (" + blocked + " blocks in another faction's territory left out)";
        if (raw.isEmpty()) text = "That design could not be loaded, or is too large";
        p.displayClientMessage(Component.literal(text), true);
    }

    /** Asks whichever service the config names. */
    private static java.util.concurrent.CompletableFuture<Architect.Reply> design(String request) {
        if (Config.LLM_PROVIDER.get().equals("openrouter")) {
            return Architect.ask(Architect.Service.OPENROUTER, Config.LLM_OPENROUTER_KEY.get(),
                Config.LLM_OPENROUTER_MODEL.get(), request);
        }
        return Architect.ask(Architect.Service.ANTHROPIC, Config.LLM_API_KEY.get(), Config.LLM_MODEL.get(), request);
    }

    /** Sends the area and the instruction to the language model; the preview appears when it answers. */
    private static void ask(ServerPlayer p, Session s) {
        if (!p.hasPermissions(2)) return;
        AreaPlan area = new AreaPlan(p.serverLevel(), s.first, s.second, s.viewer);
        int request = ++requests;
        s.waiting = request;
        s.described = null;
        s.parts = List.of();
        // Show the two corners while waiting.
        send(p, new BuildPreviewPacket(s.first, List.of(
            new Designs.Part(s.second, net.minecraft.world.level.block.Blocks.GLASS.defaultBlockState()))));
        tell(p, "Asking the model for a design of this " + area.width + " x " + area.depth
            + " area; this can take a minute");
        var server = p.server;
        UUID id = p.getUUID();
        design(area.describe(s.instruction)).thenAccept(reply -> server.execute(() -> {
            ServerPlayer player = server.getPlayerList().getPlayer(id);
            // Cancelled, moved or replaced meanwhile.
            if (player == null || SESSIONS.get(id) != s || s.waiting != request) return;
            s.waiting = 0;
            if (reply.error() != null) {
                tell(player, reply.error());
                return;
            }
            s.described = area.blocks(reply.design());
            tell(player, "Design: " + reply.design().summary() + " (" + reply.inputTokens() + " tokens in, "
                + reply.outputTokens() + " out)");
            update(player, s);
        }));
    }

    private static void confirm(ServerPlayer p, Session s) {
        if (!Recruits.manages(p, s.squad) || !p.getAbilities().mayBuild) {
            cancelPreview(p);
            return;
        }
        if (s.waiting != 0) {
            tell(p, "Still waiting for the model");
            return;
        }
        // The ground may have changed since the preview.
        update(p, s);
        if (s.parts.isEmpty() || !p.level().dimension().location().toString().equals(s.dim)) {
            tell(p, "There is nothing to build yet");
            return;
        }
        if (Builders.count(p.server, s.squad) == 0) {
            tell(p, "'" + s.squad + "' has no free builders");
            return;
        }
        boolean free = p.getAbilities().instabuild;
        int price = free ? 0 : price(s.parts.size());
        if (!free && Recruits.gold(p) < price) {
            tell(p, "This build costs " + price + " gold ingots");
            return;
        }
        if (price > 0) {
            p.getInventory().clearOrCountMatchingItems(i -> i.is(Items.GOLD_INGOT), price,
                p.inventoryMenu.getCraftSlots());
            p.inventoryMenu.broadcastChanges();
        }
        BuildData data = BuildData.get(p.server);
        List<BuildData.Item> items = new ArrayList<>(s.parts.size());
        for (Designs.Part part : s.parts) items.add(new BuildData.Item(part.pos(), part.state()));
        BuildData.Job job = new BuildData.Job(data.nextId(), p.getUUID(), p.hasPermissions(2), s.dim,
            s.design.label(), s.squad, items);
        job.paid = price;
        data.add(job);
        SESSIONS.remove(p.getUUID());
        send(p, BuildPreviewPacket.clear());
        int sent = Builders.assign(p.server, job);
        tell(p, "Building " + s.design.label() + ": " + items.size() + " blocks, " + sent + " builder(s)"
            + (price > 0 ? ", " + price + " gold" : ""));
    }

    // ---------------- jobs

    private static boolean manages(ServerPlayer p, BuildData.Job job) {
        return p.hasPermissions(2) || p.getUUID().equals(job.owner);
    }

    /** Gives gold back for blocks that will not be placed. */
    public static void refund(net.minecraft.server.MinecraftServer server, BuildData.Job job, int blocks) {
        int gold = Math.min(job.paid, blocks / Config.BLOCKS_PER_GOLD.get());
        if (gold <= 0) return;
        job.paid -= gold;
        BuildData data = BuildData.get(server);
        data.refunds.merge(job.owner, gold, Integer::sum);
        data.setDirty();
    }

    /** Stops a job being built; what stands stays, and can be removed later. */
    public static void stop(ServerPlayer p, int id) {
        BuildData data = BuildData.get(p.server);
        BuildData.Job job = data.job(id);
        if (job == null || !manages(p, job) || job.phase != BuildData.Phase.BUILDING) return;
        refund(p.server, job, (int) job.items.stream().filter(i -> !i.placed).count());
        job.items.removeIf(i -> !i.placed);
        job.phase = BuildData.Phase.DONE;
        Builders.release(p.server, job.id);
        if (job.items.isEmpty()) data.remove(id);
        data.setDirty();
        tell(p, "Construction stopped");
    }

    /** Has the squad's builders take a structure down, putting back what was there. */
    public static void remove(ServerPlayer p, int id, String squad) {
        BuildData data = BuildData.get(p.server);
        BuildData.Job job = data.job(id);
        if (job == null || !manages(p, job)) return;
        String with = squad.isEmpty() ? job.squad : squad;
        if (!Recruits.manages(p, with)) {
            tell(p, "Name one of your own squads to take it down");
            return;
        }
        if (job.phase == BuildData.Phase.BUILDING) stop(p, id);
        if (data.job(id) == null) return;
        job.squad = with;
        job.phase = BuildData.Phase.REMOVING;
        data.setDirty();
        Builders.release(p.server, job.id);
        int sent = Builders.assign(p.server, job);
        tell(p, sent > 0 ? "Taking down " + job.design + " with " + sent + " builder(s)"
            : "'" + with + "' has no free builders here: use Send when it does");
    }

    /** Sends a squad's builders (back) to a job that is waiting for hands. */
    public static void resume(ServerPlayer p, int id, String squad) {
        BuildData data = BuildData.get(p.server);
        BuildData.Job job = data.job(id);
        if (job == null || !manages(p, job) || job.phase == BuildData.Phase.DONE) return;
        String with = squad.isEmpty() ? job.squad : squad;
        if (!Recruits.manages(p, with) || Builders.count(p.server, with) == 0) {
            tell(p, "Name one of your squads with free builders");
            return;
        }
        job.squad = with;
        data.setDirty();
        tell(p, Builders.assign(p.server, job) + " builder(s) sent to " + job.design);
    }

    /** What the Build tab shows. */
    public static void sendMenu(ServerPlayer p) {
        List<BuildMenuPacket.Option> designs = new ArrayList<>();
        if (p.hasPermissions(2)) {
            designs.add(new BuildMenuPacket.Option(Designs.DESCRIBE.id(), Designs.DESCRIBE.label()));
        }
        for (Designs.Design d : Designs.all()) designs.add(new BuildMenuPacket.Option(d.id(), d.label()));
        List<BuildMenuPacket.Job> jobs = new ArrayList<>();
        for (BuildData.Job j : BuildData.get(p.server).jobs()) {
            if (!manages(p, j) || j.items.isEmpty()) continue;
            BlockPos at = j.items.get(0).pos;
            jobs.add(new BuildMenuPacket.Job(j.id, j.design, j.squad, j.phase.ordinal(), j.placed(), j.items.size(),
                at.getX(), at.getZ(), Builders.working(p.server, j.id)));
        }
        List<String> squads = new ArrayList<>();
        var groups = dev.storm.npcaddon.group.GroupData.get(p.server.overworld());
        for (String name : groups.names()) {
            if (Recruits.manages(p, name) && Builders.count(p.server, name) > 0) squads.add(name);
        }
        Net.CHANNEL.send(PacketDistributor.PLAYER.with(() -> p),
            new BuildMenuPacket(designs, jobs, squads, Recruits.gold(p), Config.BLOCKS_PER_GOLD.get()));
    }

    private static void send(ServerPlayer p, BuildPreviewPacket packet) {
        Net.CHANNEL.send(PacketDistributor.PLAYER.with(() -> p), packet);
    }

    /** Pays out gold owed once its owner is online. */
    @SubscribeEvent
    public static void tick(TickEvent.ServerTickEvent e) {
        if (e.phase != TickEvent.Phase.END || ++clock % 20 != 0) return;
        BuildData data = BuildData.get(e.getServer());
        if (data.refunds.isEmpty()) return;
        for (ServerPlayer p : e.getServer().getPlayerList().getPlayers()) {
            Integer gold = data.refunds.remove(p.getUUID());
            if (gold == null) continue;
            data.setDirty();
            int left = gold;
            while (left > 0) {
                ItemStack stack = new ItemStack(Items.GOLD_INGOT, Math.min(64, left));
                left -= stack.getCount();
                if (!p.getInventory().add(stack)) p.drop(stack, false);
            }
            tell(p, gold + " gold returned for blocks not built");
        }
    }

    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent e) {
        SESSIONS.remove(e.getEntity().getUUID());
    }
}

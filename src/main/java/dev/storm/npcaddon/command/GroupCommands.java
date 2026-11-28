package dev.storm.npcaddon.command;

import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.storm.npcaddon.aw.AwRelations;
import dev.storm.npcaddon.aw.AwSiege;
import dev.storm.npcaddon.group.Builders;
import dev.storm.npcaddon.group.Formation;
import dev.storm.npcaddon.group.GroupData;
import dev.storm.npcaddon.group.ShieldWall;
import dev.storm.npcaddon.group.Morale;
import dev.storm.npcaddon.group.Guard;
import dev.storm.npcaddon.group.GroupMover;
import dev.storm.npcaddon.group.Medic;
import dev.storm.npcaddon.group.Mounts;
import dev.storm.npcaddon.group.RangedSupport;
import dev.storm.npcaddon.group.Recruits;
import dev.storm.npcaddon.group.Retreat;
import dev.storm.npcaddon.group.SiegeCrew;
import dev.storm.npcaddon.group.Stance;
import dev.storm.npcaddon.group.StanceManager;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.coordinates.Vec3Argument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import noppes.npcs.entity.EntityNPCInterface;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** /npcaddon group add|remove|delete|list|form|defend|attack|patrol|follow|stop. */
final class GroupCommands {
    private static final double MAX_RADIUS = 64;

    private GroupCommands() {}

    static LiteralArgumentBuilder<CommandSourceStack> build() {
        return Commands.literal("group")
            .then(Commands.literal("add").requires(s -> s.hasPermission(2))
                .then(Commands.argument("name", StringArgumentType.word())
                    .then(Commands.argument("radius", DoubleArgumentType.doubleArg(1, MAX_RADIUS))
                        .executes(c -> add(c.getSource(), StringArgumentType.getString(c, "name"),
                            DoubleArgumentType.getDouble(c, "radius"))))))
            .then(Commands.literal("remove").requires(s -> s.hasPermission(2))
                .then(Commands.argument("name", StringArgumentType.word())
                    .then(Commands.argument("radius", DoubleArgumentType.doubleArg(1, MAX_RADIUS))
                        .executes(c -> remove(c.getSource(), StringArgumentType.getString(c, "name"),
                            DoubleArgumentType.getDouble(c, "radius"))))))
            .then(Commands.literal("delete")
                .then(Commands.argument("name", StringArgumentType.word())
                    .executes(c -> delete(c.getSource(), StringArgumentType.getString(c, "name")))))
            .then(Commands.literal("list").executes(c -> list(c.getSource())))
            .then(Commands.literal("form")
                .then(Commands.argument("name", StringArgumentType.word())
                    .then(Commands.argument("formation", StringArgumentType.word())
                        .suggests((c, sb) -> {
                            for (Formation f : Formation.values()) sb.suggest(f.name().toLowerCase(Locale.ROOT));
                            return sb.buildFuture();
                        })
                        .executes(c -> form(c.getSource(), StringArgumentType.getString(c, "name"),
                            StringArgumentType.getString(c, "formation"), 2.0, null))
                        .then(Commands.argument("spacing", DoubleArgumentType.doubleArg(1, 8))
                            .executes(c -> form(c.getSource(), StringArgumentType.getString(c, "name"),
                                StringArgumentType.getString(c, "formation"),
                                DoubleArgumentType.getDouble(c, "spacing"), null))
                            .then(facingArg()
                                .executes(c -> form(c.getSource(), StringArgumentType.getString(c, "name"),
                                    StringArgumentType.getString(c, "formation"),
                                    DoubleArgumentType.getDouble(c, "spacing"),
                                    StringArgumentType.getString(c, "facing"))))))))
            .then(Commands.literal("defend")
                .then(Commands.argument("name", StringArgumentType.word())
                    .executes(c -> defend(c.getSource(), StringArgumentType.getString(c, "name"), null))
                    .then(facingArg()
                        .executes(c -> defend(c.getSource(), StringArgumentType.getString(c, "name"),
                            StringArgumentType.getString(c, "facing"))))))
            .then(Commands.literal("attack")
                .then(Commands.argument("name", StringArgumentType.word())
                    .then(Commands.argument("target", EntityArgument.entity())
                        .executes(c -> attack(c.getSource(), StringArgumentType.getString(c, "name"),
                            EntityArgument.getEntity(c, "target"))))))
            .then(Commands.literal("patrol")
                .then(Commands.argument("name", StringArgumentType.word())
                    .then(Commands.argument("radius", DoubleArgumentType.doubleArg(2, MAX_RADIUS))
                        .executes(c -> patrol(c.getSource(), StringArgumentType.getString(c, "name"),
                            DoubleArgumentType.getDouble(c, "radius"))))))
            .then(Commands.literal("follow")
                .then(Commands.argument("name", StringArgumentType.word())
                    .executes(c -> follow(c.getSource(), StringArgumentType.getString(c, "name"), null))
                    .then(facingArg()
                        .executes(c -> follow(c.getSource(), StringArgumentType.getString(c, "name"),
                            StringArgumentType.getString(c, "facing"))))))
            .then(Commands.literal("stop")
                .then(Commands.argument("name", StringArgumentType.word())
                    .executes(c -> stop(c.getSource(), StringArgumentType.getString(c, "name")))))
            .then(Commands.literal("attackarea")
                .then(Commands.argument("name", StringArgumentType.word())
                    .executes(c -> attackArea(c.getSource(), StringArgumentType.getString(c, "name"), 10, null))
                    .then(Commands.argument("radius", DoubleArgumentType.doubleArg(2, 48))
                        .executes(c -> attackArea(c.getSource(), StringArgumentType.getString(c, "name"),
                            DoubleArgumentType.getDouble(c, "radius"), null))
                        .then(Commands.argument("pos", Vec3Argument.vec3(false))
                            .executes(c -> attackArea(c.getSource(), StringArgumentType.getString(c, "name"),
                                DoubleArgumentType.getDouble(c, "radius"), Vec3Argument.getVec3(c, "pos")))))))
            .then(Commands.literal("manweapons")
                .then(Commands.argument("name", StringArgumentType.word())
                    .executes(c -> manWeapons(c.getSource(), StringArgumentType.getString(c, "name"), 24))
                    .then(Commands.argument("radius", DoubleArgumentType.doubleArg(4, MAX_RADIUS))
                        .executes(c -> manWeapons(c.getSource(), StringArgumentType.getString(c, "name"),
                            DoubleArgumentType.getDouble(c, "radius"))))))
            .then(Commands.literal("manweapon")
                .then(Commands.argument("name", StringArgumentType.word())
                    .then(Commands.argument("weapon", EntityArgument.entity())
                        .executes(c -> manWeapon(c.getSource(), StringArgumentType.getString(c, "name"),
                            EntityArgument.getEntity(c, "weapon"))))))
            .then(Commands.literal("bombard")
                .then(Commands.argument("name", StringArgumentType.word())
                    .then(Commands.argument("pos", Vec3Argument.vec3(false))
                        .executes(c -> bombard(c.getSource(), StringArgumentType.getString(c, "name"),
                            Vec3Argument.getVec3(c, "pos"), 0))
                        .then(Commands.argument("radius", DoubleArgumentType.doubleArg(0, 32))
                            .executes(c -> bombard(c.getSource(), StringArgumentType.getString(c, "name"),
                                Vec3Argument.getVec3(c, "pos"), DoubleArgumentType.getDouble(c, "radius")))))))
            .then(Commands.literal("moveto")
                .then(Commands.argument("name", StringArgumentType.word())
                    .then(Commands.argument("pos", Vec3Argument.vec3(false))
                        .executes(c -> moveTo(c.getSource(), StringArgumentType.getString(c, "name"),
                            Vec3Argument.getVec3(c, "pos"), null))
                        .then(facingArg()
                            .executes(c -> moveTo(c.getSource(), StringArgumentType.getString(c, "name"),
                                Vec3Argument.getVec3(c, "pos"), StringArgumentType.getString(c, "facing")))))))
            .then(Commands.literal("mount")
                .then(Commands.argument("name", StringArgumentType.word())
                    .executes(c -> mountAll(c.getSource(), StringArgumentType.getString(c, "name"), 24))
                    .then(Commands.argument("radius", DoubleArgumentType.doubleArg(4, MAX_RADIUS))
                        .executes(c -> mountAll(c.getSource(), StringArgumentType.getString(c, "name"),
                            DoubleArgumentType.getDouble(c, "radius"))))))
            .then(Commands.literal("mountone")
                .then(Commands.argument("name", StringArgumentType.word())
                    .then(Commands.argument("mount", EntityArgument.entity())
                        .executes(c -> mountOne(c.getSource(), StringArgumentType.getString(c, "name"),
                            EntityArgument.getEntity(c, "mount"))))))
            .then(Commands.literal("dismount")
                .then(Commands.argument("name", StringArgumentType.word())
                    .executes(c -> dismount(c.getSource(), StringArgumentType.getString(c, "name")))))
            .then(Commands.literal("medic")
                .then(Commands.argument("name", StringArgumentType.word())
                    .then(Commands.argument("npc", EntityArgument.entity())
                        .executes(c -> medic(c.getSource(), StringArgumentType.getString(c, "name"),
                            EntityArgument.getEntity(c, "npc"))))))
            .then(Commands.literal("rally")
                .then(Commands.argument("name", StringArgumentType.word())
                    .executes(c -> rally(c.getSource(), StringArgumentType.getString(c, "name")))))
            .then(Commands.literal("retreat")
                .then(Commands.argument("name", StringArgumentType.word())
                    .executes(c -> retreat(c.getSource(), StringArgumentType.getString(c, "name"), -1))
                    .then(Commands.argument("percent",
                            com.mojang.brigadier.arguments.IntegerArgumentType.integer(0, GroupData.MAX_RETREAT))
                        .executes(c -> retreat(c.getSource(), StringArgumentType.getString(c, "name"),
                            com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "percent"))))))
            .then(Commands.literal("morale")
                .then(Commands.argument("name", StringArgumentType.word())
                    .executes(c -> morale(c.getSource(), StringArgumentType.getString(c, "name"), null))
                    .then(Commands.argument("on", com.mojang.brigadier.arguments.BoolArgumentType.bool())
                        .executes(c -> morale(c.getSource(), StringArgumentType.getString(c, "name"),
                            com.mojang.brigadier.arguments.BoolArgumentType.getBool(c, "on"))))))
            .then(Commands.literal("stance")
                .then(Commands.argument("name", StringArgumentType.word())
                    .executes(c -> stance(c.getSource(), StringArgumentType.getString(c, "name"), null))
                    .then(Commands.argument("stance", StringArgumentType.word())
                        .suggests((c, sb) -> {
                            for (Stance st : Stance.values()) sb.suggest(st.key);
                            return sb.buildFuture();
                        })
                        .executes(c -> stance(c.getSource(), StringArgumentType.getString(c, "name"),
                            StringArgumentType.getString(c, "stance"))))));
    }

    private static final String[] COMPASS = {"n", "ne", "e", "se", "s", "sw", "w", "nw"};

    /** Optional compass facing: degrees (0 = north, 90 = east) or a compass word. */
    private static com.mojang.brigadier.builder.RequiredArgumentBuilder<CommandSourceStack, String> facingArg() {
        return Commands.argument("facing", StringArgumentType.word()).suggests((c, sb) -> {
            for (String k : COMPASS) sb.suggest(k);
            return sb.buildFuture();
        });
    }

    /** Compass text to Minecraft yaw (0 = north becomes 180), or null after telling the executor it is invalid. */
    private static Float parseFacing(CommandSourceStack s, String text) {
        double deg;
        switch (text.toLowerCase(Locale.ROOT)) {
            case "n", "north" -> deg = 0;
            case "ne" -> deg = 45;
            case "e", "east" -> deg = 90;
            case "se" -> deg = 135;
            case "s", "south" -> deg = 180;
            case "sw" -> deg = 225;
            case "w", "west" -> deg = 270;
            case "nw" -> deg = 315;
            default -> {
                try {
                    deg = Double.parseDouble(text);
                } catch (NumberFormatException e) {
                    deg = Double.NaN;
                }
            }
        }
        if (!Double.isFinite(deg)) {
            s.sendFailure(Component.literal("Facing must be degrees (0 = north, 90 = east) or n, ne, e, se, s, sw, w, nw"));
            return null;
        }
        return net.minecraft.util.Mth.wrapDegrees((float) deg + 180f);
    }

    /** The squad member nearest the player answers in chat. */
    private static void reply(CommandSourceStack s, List<EntityNPCInterface> npcs, String text) {
        if (!(s.getEntity() instanceof ServerPlayer p)) return;
        EntityNPCInterface best = null;
        for (EntityNPCInterface n : npcs) {
            if (n.level() != p.level()) continue;
            if (best == null || n.distanceToSqr(p) < best.distanceToSqr(p)) best = n;
        }
        if (best == null) return;
        p.sendSystemMessage(Component.literal("<" + best.getName().getString() + "> " + text));
    }

    private static GroupData data(CommandSourceStack s) {
        return GroupData.get(s.getServer().overworld());
    }

    private static List<EntityNPCInterface> nearby(CommandSourceStack s, double radius) {
        Vec3 p = s.getPosition();
        return s.getLevel().getEntitiesOfClass(EntityNPCInterface.class,
            new net.minecraft.world.phys.AABB(p, p).inflate(radius), e -> e.isAlive() && e.distanceToSqr(p) <= radius * radius);
    }

    private static int add(CommandSourceStack s, String name, double radius) {
        List<UUID> ids = new ArrayList<>();
        for (EntityNPCInterface n : nearby(s, radius)) ids.add(n.getUUID());
        if (ids.isEmpty()) {
            s.sendFailure(Component.literal("No NPCs within " + radius + " blocks"));
            return 0;
        }
        int added = data(s).addAll(name, ids);
        Stance st = data(s).stance(name);
        for (EntityNPCInterface n : nearby(s, radius)) StanceManager.apply(n, st);
        s.sendSuccess(() -> Component.literal("Group '" + name + "': " + added + " NPC(s) added ("
            + ids.size() + " in range)"), true);
        return added;
    }

    private static int remove(CommandSourceStack s, String name, double radius) {
        GroupData d = data(s);
        if (noSquad(s, name)) return 0;
        int removed = 0;
        for (EntityNPCInterface n : nearby(s, radius)) {
            if (d.removeMember(name, n.getUUID())) {
                Builders.end(n);
                Guard.end(n);
                ShieldWall.end(n);
                Retreat.end(n);
                Medic.end(n);
                SiegeCrew.release(n);
                Mounts.dismount(n);
                removed++;
                StanceManager.apply(n, d.stanceOfMember(n.getUUID()));
            }
        }
        int r = removed;
        s.sendSuccess(() -> Component.literal("Group '" + name + "': " + r + " NPC(s) removed"), true);
        return removed;
    }

    /** True, after telling the executor, when there is no such squad or it is not theirs to command. */
    private static boolean noSquad(CommandSourceStack s, String name) {
        if (Recruits.canUse(s, name)) return false;
        s.sendFailure(Component.literal("No group '" + name + "'"));
        return true;
    }

    private static int delete(CommandSourceStack s, String name) {
        if (noSquad(s, name)) return 0;
        if (!s.hasPermission(2) && !(s.getEntity() instanceof ServerPlayer p && Recruits.manages(p, name))) {
            s.sendFailure(Component.literal("Only the squad's owner or an operator can delete it"));
            return 0;
        }
        if (data(s).exists(name)) {
            for (UUID id : new ArrayList<>(data(s).members(name))) {
                EntityNPCInterface n = find(s, id);
                if (n != null) {
                    Builders.end(n);
                    Guard.end(n);
                    ShieldWall.end(n);
                    Retreat.end(n);
                    Medic.end(n);
                    SiegeCrew.release(n);
                    Mounts.dismount(n);
                    StanceManager.apply(n, Stance.DEFENSIVE);
                }
            }
        }
        if (!data(s).removeGroup(name)) {
            s.sendFailure(Component.literal("No group '" + name + "'"));
            return 0;
        }
        s.sendSuccess(() -> Component.literal("Group '" + name + "' deleted"), true);
        return 1;
    }

    private static int list(CommandSourceStack s) {
        GroupData d = data(s);
        List<String> mine = d.names().stream().filter(n -> Recruits.canUse(s, n)).toList();
        if (mine.isEmpty()) {
            s.sendSuccess(() -> Component.literal("No groups"), false);
            return 0;
        }
        for (String name : mine) {
            int total = d.members(name).size();
            long loaded = d.members(name).stream().filter(id -> find(s, id) != null).count();
            s.sendSuccess(() -> Component.literal(name + ": " + total + " NPC(s), " + loaded + " loaded"), false);
        }
        return mine.size();
    }

    private static EntityNPCInterface find(CommandSourceStack s, UUID id) {
        for (ServerLevel level : s.getServer().getAllLevels()) {
            if (level.getEntity(id) instanceof EntityNPCInterface n && n.isAlive()) return n;
        }
        return null;
    }

    /** Forms the group in front of the executor, facing the given compass direction (default: the way they face). */
    private static int form(CommandSourceStack s, String name, String formationName, double spacing, String facing)
            throws CommandSyntaxException {
        GroupData d = data(s);
        if (noSquad(s, name)) return 0;
        Formation f;
        try {
            f = Formation.valueOf(formationName.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            s.sendFailure(Component.literal("Formation must be line, column, wedge, circle, square or shieldwall"));
            return 0;
        }
        Entity self = s.getEntityOrException();
        List<EntityNPCInterface> npcs = new ArrayList<>();
        int skipped = 0;
        for (UUID id : d.members(name)) {
            EntityNPCInterface n = find(s, id);
            if (n == null || n.level() != self.level()) skipped++;
            else npcs.add(n);
        }
        if (npcs.isEmpty()) {
            s.sendFailure(Component.literal("No loaded NPCs of '" + name + "' in your dimension"));
            return 0;
        }
        float yaw = self.getYRot();
        // The formation is placed where the executor looks, but may face another way.
        double lookRad = Math.toRadians(yaw);
        Vec3 centre = self.position().add(-Math.sin(lookRad) * (spacing + 2), 0, Math.cos(lookRad) * (spacing + 2));
        if (facing != null) {
            Float y = parseFacing(s, facing);
            if (y == null) return 0;
            yaw = y;
        }
        d.setShape(name, f, spacing);
        march(npcs, f, centre, yaw, spacing, false);
        reply(s, npcs, "Forming " + f.name().toLowerCase(Locale.ROOT));
        int m = npcs.size(), k = skipped;
        s.sendSuccess(() -> Component.literal("Group '" + name + "': " + m + " NPC(s) forming " + f.name().toLowerCase(Locale.ROOT)
            + (k > 0 ? ", " + k + " skipped (unloaded or other dimension)" : "")), true);
        return m;
    }

    /** Makes a squad member a medic, or turns a medic back into an ordinary member. */
    private static int medic(CommandSourceStack s, String name, Entity target) {
        if (noSquad(s, name)) return 0;
        GroupData d = data(s);
        if (!(target instanceof EntityNPCInterface npc) || !d.members(name).contains(target.getUUID())) {
            s.sendFailure(Component.literal("That is not a member of '" + name + "'"));
            return 0;
        }
        boolean make = !d.isMedic(npc.getUUID());
        d.setMedic(name, npc.getUUID(), make);
        if (make) {
            if (SiegeCrew.isCrew(npc)) GroupMover.cancel(npc);
            npc.setTarget(null);
        } else {
            Medic.end(npc);
        }
        reply(s, List.of(npc), make ? "I will tend the wounded" : "Back to fighting");
        String who = npc.getName().getString();
        s.sendSuccess(() -> Component.literal("Group '" + name + "': " + who
            + (make ? " is now a medic" : " is no longer a medic")), true);
        return 1;
    }

    /** Retreating members stop fleeing and come back to the executor. */
    private static int rally(CommandSourceStack s, String name) throws CommandSyntaxException {
        List<EntityNPCInterface> npcs = require(s, name);
        if (npcs == null) return 0;
        Entity self = s.getEntityOrException();
        List<EntityNPCInterface> back = new ArrayList<>();
        for (EntityNPCInterface npc : npcs) {
            if (npc.level() != self.level() || !Retreat.isRetreating(npc)) continue;
            GroupMover.follow(npc, self, back.size());
            GroupMover.faceLeader(npc, self);
            back.add(npc);
        }
        if (back.isEmpty()) {
            s.sendFailure(Component.literal("Nobody in '" + name + "' is retreating near you"));
            return 0;
        }
        Morale.rallied(s.getServer(), name);
        reply(s, back, "Rallying to you");
        int m = back.size();
        s.sendSuccess(() -> Component.literal("Group '" + name + "': " + m + " NPC(s) rallying"), true);
        return m;
    }

    /** Shows (percent -1) or sets the health percentage at which squad members flee. */
    private static int retreat(CommandSourceStack s, String name, int percent) {
        GroupData d = data(s);
        if (noSquad(s, name)) return 0;
        if (percent >= 0) d.setRetreat(name, percent);
        int now = d.retreat(name);
        String text = now == 0 ? "never retreats" : "retreats at " + now + "% health";
        s.sendSuccess(() -> Component.literal("Group '" + name + "' " + text), percent >= 0);
        return 1;
    }

    /** Shows (null) or switches whether the squad can lose heart and rout. */
    private static int morale(CommandSourceStack s, String name, Boolean on) {
        GroupData d = data(s);
        if (noSquad(s, name)) return 0;
        if (on != null) d.setMorale(name, on);
        int now = Morale.value(s.getServer(), name);
        String text = now < 0 ? "never routs (morale off)" : "has morale " + now + " of 100";
        s.sendSuccess(() -> Component.literal("Group '" + name + "' " + text), on != null);
        return 1;
    }

    private static boolean belongsToPlayer(CommandSourceStack s, Entity target) {
        if (target instanceof ServerPlayer) return true;
        GroupData d = data(s);
        return d.squadsOf(target.getUUID()).stream()
            .anyMatch(squad -> d.owner(squad) != null && !Recruits.canUse(s, squad));
    }

    /** Only battering rams can break gates; the rest of the squad carries on. */
    private static int ram(CommandSourceStack s, String name, Entity gate) {
        List<EntityNPCInterface> npcs = require(s, name);
        if (npcs == null) return 0;
        List<EntityNPCInterface> rams = npcs.stream()
            .filter(npc -> npc.level() == gate.level() && SiegeCrew.hasRam(npc)).toList();
        if (rams.isEmpty()) {
            s.sendFailure(Component.literal("'" + name + "' has no battering ram crew: man a ram first"));
            return 0;
        }
        rams.forEach(npc -> SiegeCrew.attack(npc, gate));
        reply(s, rams, "Breaking down the gate");
        int m = rams.size();
        s.sendSuccess(() -> Component.literal("Group '" + name + "': " + m + " ram(s) attacking the gate"), true);
        return m;
    }

    /**
     * Moves members into formation. Crews of mobile siege weapons drive to a row behind it; crews of fixed weapons
     * get off and walk with the rest.
     */
    private static void march(List<EntityNPCInterface> npcs, Formation f, Vec3 centre, float yaw, double spacing,
            boolean hold) {
        List<EntityNPCInterface> vehicles = npcs.stream().filter(SiegeCrew::canDrive).toList();
        List<EntityNPCInterface> walkers = npcs.stream().filter(npc -> !SiegeCrew.canDrive(npc)).toList();
        boolean[] backRank = backRank(walkers);
        int[] ranks = f == Formation.SHIELDWALL ? wallRanks(walkers, backRank) : null;
        Formation.Spot[] spots = ranks != null ? Formation.wall(centre, yaw, ranks)
            : f.arrange(centre, yaw, backRank, spacingFor(walkers, spacing));
        double rad = Math.toRadians(yaw);
        Vec3 forward = new Vec3(-Math.sin(rad), 0, Math.cos(rad));
        Vec3 right = new Vec3(-Math.cos(rad), 0, -Math.sin(rad));
        double rear = 0;
        for (int i = 0; i < walkers.size(); i++) {
            EntityNPCInterface npc = walkers.get(i);
            npc.setTarget(null);
            GroupMover.moveTo(npc, spots[i].pos(), hold);
            GroupMover.face(npc, spots[i].yaw());
            if (ranks != null && ranks[i] < 2) ShieldWall.assign(npc, spots[i].pos(), spots[i].yaw(), ranks[i] == 1);
            rear = Math.max(rear, -spots[i].pos().subtract(centre).dot(forward));
        }
        double back = walkers.isEmpty() ? 0 : rear + 5;
        for (int k = 0; k < vehicles.size(); k++) {
            Vec3 spot = centre.add(right.scale((k - (vehicles.size() - 1) / 2.0) * 4)).subtract(forward.scale(back));
            SiegeCrew.driveTo(vehicles.get(k), spot, yaw);
        }
    }

    /** The fewest shield holders that form a second rank. */
    private static final int TWO_RANKS = 4;

    /**
     * Shield wall ranks: melee members with shields form the wall (half in the second rank when there are enough),
     * everybody else stands behind. Null when nobody can form a wall.
     */
    private static int[] wallRanks(List<EntityNPCInterface> npcs, boolean[] backRank) {
        int[] ranks = new int[npcs.size()];
        int holders = 0;
        for (int i = 0; i < ranks.length; i++) {
            boolean holds = !backRank[i] && ShieldWall.hasShield(npcs.get(i)) && !Mounts.isBusy(npcs.get(i));
            ranks[i] = holds ? 0 : 2;
            if (holds) holders++;
        }
        if (holders == 0) return null;
        int front = holders >= TWO_RANKS ? (holders + 1) / 2 : holders;
        for (int i = 0, seen = 0; i < ranks.length; i++) {
            if (ranks[i] == 0 && seen++ >= front) ranks[i] = 1;
        }
        return ranks;
    }

    /** Riders need more room than people on foot. */
    private static double spacingFor(List<EntityNPCInterface> npcs, double spacing) {
        return npcs.stream().anyMatch(Mounts::isBusy) ? Math.max(3, spacing) : spacing;
    }

    /** Free members go and mount the free horses (and CustomNPCs with mount control) near the executor. */
    private static int mountAll(CommandSourceStack s, String name, double radius) throws CommandSyntaxException {
        List<EntityNPCInterface> npcs = require(s, name);
        if (npcs == null) return 0;
        Entity self = s.getEntityOrException();
        List<EntityNPCInterface> free = new ArrayList<>();
        for (EntityNPCInterface n : npcs) {
            if (n.level() == self.level() && !SiegeCrew.isCrew(n) && !Mounts.isBusy(n) && Recruits.canRide(n)) {
                free.add(n);
            }
        }
        Vec3 p = s.getPosition();
        List<Entity> mounts = new ArrayList<>(s.getLevel().getEntities((Entity) null,
            new net.minecraft.world.phys.AABB(p, p).inflate(radius),
            m -> Mounts.isFreeMount(m, false) && m.distanceToSqr(p) <= radius * radius));
        mounts.sort(java.util.Comparator.comparingDouble(m -> m.distanceToSqr(p)));
        List<EntityNPCInterface> going = new ArrayList<>();
        for (Entity mount : mounts) {
            if (free.isEmpty()) break;
            EntityNPCInterface rider = free.stream()
                .min(java.util.Comparator.comparingDouble(f -> f.distanceToSqr(mount))).get();
            free.remove(rider);
            Mounts.sendTo(rider, mount);
            going.add(rider);
        }
        if (going.isEmpty()) {
            s.sendFailure(Component.literal(free.isEmpty() ? "Nobody in '" + name + "' is free to mount"
                : "No free mount within " + (int) radius + " blocks"));
            return 0;
        }
        reply(s, going, "Mounting up");
        int m = going.size();
        s.sendSuccess(() -> Component.literal("Group '" + name + "': " + m + " NPC(s) mounting up"), true);
        return m;
    }

    /** The nearest free member mounts this particular creature. */
    private static int mountOne(CommandSourceStack s, String name, Entity mount) {
        if (!Mounts.isFreeMount(mount, s.hasPermission(2))) {
            s.sendFailure(Component.literal("That cannot be ridden: use a free horse or a CustomNPC outside the squads"));
            return 0;
        }
        List<EntityNPCInterface> npcs = require(s, name);
        if (npcs == null) return 0;
        EntityNPCInterface best = null;
        for (EntityNPCInterface n : npcs) {
            if (n.level() != mount.level() || SiegeCrew.isCrew(n) || Mounts.isBusy(n) || !Recruits.canRide(n)) continue;
            if (best == null || n.distanceToSqr(mount) < best.distanceToSqr(mount)) best = n;
        }
        if (best == null) {
            s.sendFailure(Component.literal("Nobody in '" + name + "' is free to mount"));
            return 0;
        }
        Mounts.sendTo(best, mount);
        reply(s, List.of(best), "Mounting up");
        String who = best.getName().getString();
        s.sendSuccess(() -> Component.literal("Group '" + name + "': " + who + " mounting the "
            + mount.getName().getString()), true);
        return 1;
    }

    /** Riders get off their mounts and crews leave their weapons. */
    private static int dismount(CommandSourceStack s, String name) {
        List<EntityNPCInterface> npcs = require(s, name);
        if (npcs == null) return 0;
        List<EntityNPCInterface> off = new ArrayList<>();
        for (EntityNPCInterface n : npcs) {
            if (!SiegeCrew.isCrew(n) && !Mounts.isBusy(n)) continue;
            SiegeCrew.release(n);
            Mounts.dismount(n);
            off.add(n);
        }
        if (off.isEmpty()) {
            s.sendFailure(Component.literal("Nobody in '" + name + "' is mounted or crewing"));
            return 0;
        }
        reply(s, off, "Dismounting");
        int m = off.size();
        s.sendSuccess(() -> Component.literal("Group '" + name + "': " + m + " NPC(s) dismounted"), true);
        return m;
    }

    private static boolean[] backRank(List<EntityNPCInterface> npcs) {
        boolean[] out = new boolean[npcs.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = RangedSupport.isRanged(npcs.get(i)) || Medic.isMedic(npcs.get(i));
        }
        return out;
    }

    /** Group members that are loaded, or null after telling the executor why not. */
    private static List<EntityNPCInterface> require(CommandSourceStack s, String name) {
        if (noSquad(s, name)) return null;
        List<EntityNPCInterface> npcs = new ArrayList<>();
        for (UUID id : data(s).members(name)) {
            EntityNPCInterface n = find(s, id);
            if (n != null) npcs.add(n);
        }
        if (npcs.isEmpty()) {
            s.sendFailure(Component.literal("No loaded NPCs in '" + name + "'"));
            return null;
        }
        return npcs;
    }

    /** NPCs walk to the executor's position and hold: home moves there and return-home is switched on. */
    private static int defend(CommandSourceStack s, String name, String facing) throws CommandSyntaxException {
        return hold(s, name, s.getEntityOrException().position(), facing, "Defending you", "defending this position");
    }

    /** Same as defend, at a chosen position (the command wand uses this). */
    private static int moveTo(CommandSourceStack s, String name, Vec3 pos, String facing) throws CommandSyntaxException {
        return hold(s, name, pos, facing, "Moving out", "moving to the marked position");
    }

    private static int hold(CommandSourceStack s, String name, Vec3 pos, String facing, String replyText, String what)
            throws CommandSyntaxException {
        List<EntityNPCInterface> npcs = require(s, name);
        if (npcs == null) return 0;
        Entity self = s.getEntityOrException();
        float yaw = self.getYRot();
        if (facing != null) {
            Float y = parseFacing(s, facing);
            if (y == null) return 0;
            yaw = y;
        }
        List<EntityNPCInterface> here = npcs.stream().filter(npc -> npc.level() == self.level()).toList();
        GroupData.Shape shape = data(s).shape(name);
        march(here, shape.formation(), pos, yaw, shape.spacing(), true);
        int n = here.size();
        reply(s, npcs, replyText);
        int m = n;
        s.sendSuccess(() -> Component.literal("Group '" + name + "': " + m + " NPC(s) " + what), true);
        return n;
    }

    /**
     * Area attack: the squad walks to the centre (default: the executor), kills every hostile monster and
     * hostile-faction NPC inside the radius, and holds the spot afterwards, engaging newcomers too.
     */
    private static int attackArea(CommandSourceStack s, String name, double radius, Vec3 center)
            throws CommandSyntaxException {
        List<EntityNPCInterface> npcs = require(s, name);
        if (npcs == null) return 0;
        Entity self = s.getEntityOrException();
        Vec3 c = center != null ? center : self.position();
        List<EntityNPCInterface> here = npcs.stream()
            .filter(npc -> npc.level() == self.level() && !SiegeCrew.isCrew(npc)).toList();
        GroupData.Shape shape = data(s).shape(name);
        Formation.Spot[] spots = shape.formation().arrange(c, self.getYRot(), backRank(here),
            spacingFor(here, shape.spacing()));
        int n = here.size();
        for (int i = 0; i < n; i++) {
            EntityNPCInterface npc = here.get(i);
            GroupMover.cancel(npc);
            npc.setTarget(null);
            GroupMover.areaAttack(npc, c, radius, spots[i].pos());
        }
        reply(s, npcs, "Clearing the area");
        int m = n;
        s.sendSuccess(() -> Component.literal("Group '" + name + "': " + m + " NPC(s) clearing a "
            + (int) radius + "-block radius"), true);
        return n;
    }

    private static boolean noSiege(CommandSourceStack s) {
        if (AwRelations.available()) return false;
        s.sendFailure(Component.literal("Siege weapons need Ancient Warfare"));
        return true;
    }

    /**
     * Free members crew the free siege weapons around the executor, nearest NPC to each. Members already crewing go
     * back to picking their own targets.
     */
    private static int manWeapons(CommandSourceStack s, String name, double radius) throws CommandSyntaxException {
        if (noSiege(s)) return 0;
        List<EntityNPCInterface> npcs = require(s, name);
        if (npcs == null) return 0;
        Entity self = s.getEntityOrException();
        List<EntityNPCInterface> free = new ArrayList<>();
        List<EntityNPCInterface> crews = new ArrayList<>();
        for (EntityNPCInterface n : npcs) {
            if (n.level() != self.level()) continue;
            if (SiegeCrew.isCrew(n)) {
                SiegeCrew.resumeAuto(n);
                crews.add(n);
            } else if (!Retreat.isRetreating(n) && !Medic.isMedic(n) && Recruits.canCrew(n)) {
                free.add(n);
            }
        }
        Vec3 p = s.getPosition();
        List<Entity> weapons = new ArrayList<>(s.getLevel().getEntities((Entity) null,
            new net.minecraft.world.phys.AABB(p, p).inflate(radius),
            w -> AwSiege.isWeapon(w) && w.isAlive() && w.getPassengers().isEmpty() && !SiegeCrew.isClaimed(w)
                && w.distanceToSqr(p) <= radius * radius));
        weapons.sort(java.util.Comparator.comparingDouble(w -> w.distanceToSqr(p)));
        int n = 0;
        for (Entity weapon : weapons) {
            if (free.isEmpty()) break;
            EntityNPCInterface crew = free.stream()
                .min(java.util.Comparator.comparingDouble(f -> f.distanceToSqr(weapon))).get();
            free.remove(crew);
            SiegeCrew.man(crew, weapon, s.getPlayer());
            crews.add(crew);
            n++;
        }
        if (crews.isEmpty()) {
            s.sendFailure(Component.literal("No free siege weapon within " + (int) radius + " blocks"));
            return 0;
        }
        reply(s, crews, "Manning the weapons");
        int m = n, total = crews.size();
        s.sendSuccess(() -> Component.literal("Group '" + name + "': " + m + " NPC(s) sent to siege weapons, "
            + total + " crewing in all"), true);
        return total;
    }

    /** The nearest free member crews this particular weapon. */
    private static int manWeapon(CommandSourceStack s, String name, Entity weapon) {
        if (noSiege(s)) return 0;
        if (!AwSiege.isWeapon(weapon)) {
            s.sendFailure(Component.literal("That is not a siege weapon NPCs can use"));
            return 0;
        }
        List<EntityNPCInterface> npcs = require(s, name);
        if (npcs == null) return 0;
        if (!weapon.getPassengers().isEmpty() || SiegeCrew.isClaimed(weapon)) {
            s.sendFailure(Component.literal("That weapon already has a crew"));
            return 0;
        }
        EntityNPCInterface best = null;
        for (EntityNPCInterface n : npcs) {
            if (n.level() != weapon.level() || SiegeCrew.isCrew(n) || Medic.isMedic(n) || !Recruits.canCrew(n)) {
                continue;
            }
            if (best == null || n.distanceToSqr(weapon) < best.distanceToSqr(weapon)) best = n;
        }
        if (best == null) {
            s.sendFailure(Component.literal("No free NPC in '" + name + "' to crew it"));
            return 0;
        }
        SiegeCrew.man(best, weapon, s.getPlayer());
        reply(s, List.of(best), "Manning the weapon");
        String who = best.getName().getString();
        s.sendSuccess(() -> Component.literal("Group '" + name + "': " + who + " sent to the "
            + weapon.getName().getString()), true);
        return 1;
    }

    /** The squad's crews shoot at a spot (radius 0) or around it until another order. */
    private static int bombard(CommandSourceStack s, String name, Vec3 pos, double radius) {
        if (noSiege(s)) return 0;
        List<EntityNPCInterface> npcs = require(s, name);
        if (npcs == null) return 0;
        List<EntityNPCInterface> firing = new ArrayList<>();
        int crews = 0;
        for (EntityNPCInterface n : npcs) {
            if (!SiegeCrew.isCrew(n)) continue;
            crews++;
            if (n.level() == s.getLevel() && SiegeCrew.bombard(n, pos, radius)) firing.add(n);
        }
        if (firing.isEmpty()) {
            s.sendFailure(Component.literal(crews == 0
                ? "'" + name + "' has no crews: use /npcaddon group manweapons " + name + " first"
                : "That spot is out of range of the squad's weapons"));
            return 0;
        }
        reply(s, firing, "Bombarding");
        int m = firing.size(), total = crews;
        s.sendSuccess(() -> Component.literal("Group '" + name + "': " + m + " of " + total + " crew(s) bombarding"), true);
        return m;
    }

    /** Shows or sets the squad's stance. */
    private static int stance(CommandSourceStack s, String name, String text) {
        GroupData d = data(s);
        if (noSquad(s, name)) return 0;
        if (text == null) {
            s.sendSuccess(() -> Component.literal("Group '" + name + "' stance: " + d.stance(name).label), false);
            return 1;
        }
        Stance st = Stance.parse(text);
        if (st == null) {
            s.sendFailure(Component.literal("Stance must be aggressive, defensive, hold or passive"));
            return 0;
        }
        d.setStance(name, st);
        List<EntityNPCInterface> npcs = new ArrayList<>();
        for (UUID id : d.members(name)) {
            EntityNPCInterface n = find(s, id);
            if (n == null) continue;
            StanceManager.apply(n, st);
            npcs.add(n);
        }
        reply(s, npcs, "Stance: " + st.label);
        int m = npcs.size();
        s.sendSuccess(() -> Component.literal("Group '" + name + "': " + st.label + " (" + m + " NPC(s) updated, "
            + "unloaded ones update when they load)"), true);
        return m;
    }

    private static int attack(CommandSourceStack s, String name, Entity target) {
        if (noSquad(s, name)) return 0;
        if (!s.hasPermission(2) && !s.getServer().isPvpAllowed() && belongsToPlayer(s, target)) {
            s.sendFailure(Component.literal("Player versus player is off on this server"));
            return 0;
        }
        if (AwSiege.isGate(target)) return ram(s, name, target);
        if (!(target instanceof LivingEntity living) || !living.isAlive()) {
            s.sendFailure(Component.literal("Target must be a living entity or an Ancient Warfare gate"));
            return 0;
        }
        List<EntityNPCInterface> npcs = require(s, name);
        if (npcs == null) return 0;
        int n = 0;
        for (EntityNPCInterface npc : npcs) {
            if (npc == target || npc.level() != target.level() || Medic.isMedic(npc)) continue;
            if (SiegeCrew.isCrew(npc)) {
                SiegeCrew.attack(npc, living);
                n++;
                continue;
            }
            GroupMover.cancel(npc);
            // defend leaves return-to-home on, which drags the NPC back to its post mid-chase
            npc.ais.returnToStart = false;
            GroupMover.haltPatrol(npc);
            GroupMover.attack(npc, living);
            n++;
        }
        reply(s, npcs, "Attacking target");
        int m = n;
        s.sendSuccess(() -> Component.literal("Group '" + name + "': " + m + " NPC(s) attacking "
            + target.getName().getString()), true);
        return n;
    }

    /** Square loop of waypoints around the executor, each NPC starting at a different corner. */
    private static int patrol(CommandSourceStack s, String name, double radius) throws CommandSyntaxException {
        List<EntityNPCInterface> npcs = require(s, name);
        if (npcs == null) return 0;
        Entity self = s.getEntityOrException();
        ServerLevel level = s.getLevel();
        Vec3 c = self.position();
        int[][] corners = {{1, 1}, {1, -1}, {-1, -1}, {-1, 1}};
        List<int[]> path = new ArrayList<>();
        for (int[] k : corners) {
            BlockPos p = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                BlockPos.containing(c.x + k[0] * radius, c.y, c.z + k[1] * radius));
            path.add(new int[]{p.getX(), p.getY(), p.getZ()});
        }
        int n = 0;
        for (EntityNPCInterface npc : npcs) {
            if (npc.level() != level || SiegeCrew.isCrew(npc)) continue;
            GroupMover.cancel(npc);
            npc.setTarget(null);
            npc.ais.setMovingPath(new ArrayList<>(path));
            npc.ais.setMovingPathType(0, false);
            npc.ais.setMovingPos(n % path.size());
            npc.ais.setMovingType(2);
            n++;
        }
        reply(s, npcs, "Patrolling the area");
        int m = n;
        s.sendSuccess(() -> Component.literal("Group '" + name + "': " + m + " NPC(s) patrolling a "
            + (int) (radius * 2) + "-block square"), true);
        return n;
    }

    /**
     * The squad trails the executor, each NPC with its own slot, until stop or another order. Standing still, they
     * face the way the executor faces, or a fixed compass direction when one is given.
     */
    private static int follow(CommandSourceStack s, String name, String facing) throws CommandSyntaxException {
        List<EntityNPCInterface> npcs = require(s, name);
        if (npcs == null) return 0;
        Entity self = s.getEntityOrException();
        Float fixed = null;
        if (facing != null) {
            fixed = parseFacing(s, facing);
            if (fixed == null) return 0;
        }
        int n = 0;
        int vehicles = 0;
        List<EntityNPCInterface> followers = new ArrayList<>();
        for (EntityNPCInterface npc : npcs) {
            if (npc.level() != self.level()) continue;
            if (SiegeCrew.canDrive(npc)) {
                SiegeCrew.follow(npc, self, vehicles++);
                followers.add(npc);
                continue;
            }
            GroupMover.cancel(npc);
            npc.setTarget(null);
            GroupMover.follow(npc, self, n++);
            if (fixed != null) GroupMover.face(npc, fixed);
            else GroupMover.faceLeader(npc, self);
            followers.add(npc);
        }
        reply(s, followers, "Following you");
        n += vehicles;
        int m = n;
        s.sendSuccess(() -> Component.literal("Group '" + name + "': " + m + " NPC(s) following you"), true);
        return n;
    }

    /** Cancels moves, attacks and patrols; NPCs stand where they are. */
    private static int stop(CommandSourceStack s, String name) {
        List<EntityNPCInterface> npcs = require(s, name);
        if (npcs == null) return 0;
        for (EntityNPCInterface npc : npcs) {
            if (SiegeCrew.isCrew(npc)) {
                SiegeCrew.halt(npc); // stays at its weapon
                continue;
            }
            GroupMover.cancel(npc);
            npc.setTarget(null);
            // The patrol goal keeps walking to its current waypoint until the AI rebuild lands, so drop the
            // waypoints too: an empty path falls back to the start position, which is where the NPC stands now.
            npc.ais.setStartPos(npc.blockPosition());
            npc.ais.clearMovingPath();
            npc.ais.setMovingPos(0);
            npc.ais.setMovingType(0);
            GroupMover.haltPatrol(npc);
        }
        reply(s, npcs, "Standing down");
        int m = npcs.size();
        s.sendSuccess(() -> Component.literal("Group '" + name + "': " + m + " NPC(s) stopped"), true);
        return m;
    }
}

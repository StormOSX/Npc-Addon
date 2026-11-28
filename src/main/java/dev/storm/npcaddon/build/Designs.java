package dev.storm.npcaddon.build;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import noppes.npcs.controllers.SchematicController;
import noppes.npcs.schematics.ISchematic;
import noppes.npcs.schematics.SchematicWrapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What can be built. Three kinds of design: generated ones (random each time, fitted to two points or around a spot),
 * built-in fixed pieces, and the schematic files CustomNPCs knows about. Each turns into a list of blocks to place.
 */
public final class Designs {
    public enum Kind {
        /** Needs two points. */
        LINE,
        /** One spot and a radius. */
        RING,
        /** One spot; can be turned. */
        PIECE,
        /** One spot; can be turned. */
        FILE,
        /** Two corners of an area and a written instruction for a language model. */
        AREA
    }

    public record Design(String id, String label, Kind kind) {}

    /** One block of a plan. */
    public record Part(BlockPos pos, BlockState state) {}

    public static final int MAX_BLOCKS = 20000;
    public static final int MAX_LINE = 64;
    public static final int MIN_RING = 5;
    public static final int MAX_RING = 24;
    private static final String FILE = "file:";

    private static final Design[] OWN = {
        new Design("barricade", "Street barricade (random)", Kind.LINE),
        new Design("wall", "Stone wall (random)", Kind.LINE),
        new Design("camp", "Fortified camp (random)", Kind.RING),
        new Design("sandbags", "Sandbag line", Kind.PIECE),
        new Design("palisade", "Palisade", Kind.PIECE),
        new Design("crates", "Crates and barrels", Kind.PIECE),
    };

    /** Offered to operators only, so it is not among {@link #all()}. */
    public static final Design DESCRIBE = new Design("describe", "Describe it (language model)", Kind.AREA);

    private Designs() {}

    public static List<Design> all() {
        List<Design> out = new ArrayList<>(List.of(OWN));
        try {
            for (String name : SchematicController.Instance.list()) {
                if (name.length() > 80) continue;
                int dot = name.lastIndexOf('.');
                out.add(new Design(FILE + name, dot > 0 ? name.substring(0, dot) : name, Kind.FILE));
            }
        } catch (RuntimeException e) {
            dev.storm.npcaddon.NpcAddon.LOGGER.warn("Could not list schematics", e);
        }
        return out;
    }

    public static Design find(String id) {
        if (DESCRIBE.id.equals(id)) return DESCRIBE;
        for (Design d : all()) if (d.id.equals(id)) return d;
        return null;
    }

    // ---------------- helpers

    /** The place to start building in this column near the given height: free space on something firm, or null. */
    static BlockPos ground(ServerLevel level, int x, int y, int z) {
        for (int dy = 6; dy >= -12; dy--) {
            BlockPos at = new BlockPos(x, y + dy, z);
            BlockPos under = at.below();
            if (free(level.getBlockState(at)) && !level.getBlockState(under).getCollisionShape(level, under).isEmpty()) {
                return at;
            }
        }
        return null;
    }

    /** Space a build may take: air, plants, snow and water. */
    public static boolean free(BlockState state) {
        return state.canBeReplaced() && !state.getFluidState().is(net.minecraft.tags.FluidTags.LAVA);
    }

    /** Columns from a to b with no diagonal gaps. */
    private static List<int[]> line(BlockPos a, BlockPos b) {
        List<int[]> out = new ArrayList<>();
        int x = a.getX();
        int z = a.getZ();
        int dx = Math.abs(b.getX() - x);
        int dz = Math.abs(b.getZ() - z);
        int sx = Integer.signum(b.getX() - x);
        int sz = Integer.signum(b.getZ() - z);
        out.add(new int[]{x, z});
        int ix = 0;
        int iz = 0;
        while ((ix < dx || iz < dz) && out.size() < MAX_LINE) {
            if (iz >= dz || ix < dx && (ix + 0.5) / dx < (iz + 0.5) / dz) {
                x += sx;
                ix++;
            } else {
                z += sz;
                iz++;
            }
            out.add(new int[]{x, z});
        }
        return out;
    }

    private static void put(Map<BlockPos, BlockState> plan, BlockPos pos, BlockState state) {
        if (plan.size() < MAX_BLOCKS) plan.put(pos, state);
    }

    private static BlockState pick(RandomSource random, BlockState... from) {
        return from[random.nextInt(from.length)];
    }

    private static BlockState block(Block b) {
        return b.defaultBlockState();
    }

    private static List<Part> parts(Map<BlockPos, BlockState> plan) {
        List<Part> out = new ArrayList<>(plan.size());
        plan.forEach((pos, state) -> out.add(new Part(pos, state)));
        return out;
    }

    // ---------------- generated designs

    /**
     * A barricade or wall from a to b. The outer side (clutter, and the way it "faces") is the one away from the
     * viewer.
     */
    public static List<Part> alongLine(ServerLevel level, Design design, BlockPos a, BlockPos b, Vec3 viewer,
            long seed) {
        RandomSource random = RandomSource.create(seed);
        Map<BlockPos, BlockState> plan = new LinkedHashMap<>();
        List<int[]> columns = line(a, b);
        boolean alongX = Math.abs(b.getX() - a.getX()) >= Math.abs(b.getZ() - a.getZ());
        // One step from the line towards the side away from the viewer.
        double side = alongX ? viewer.z - (a.getZ() + 0.5) : viewer.x - (a.getX() + 0.5);
        int outX = alongX ? 0 : side > 0 ? -1 : 1;
        int outZ = alongX ? side > 0 ? -1 : 1 : 0;
        int n = columns.size();
        if (design.id().equals("wall")) wall(level, plan, columns, a.getY(), random);
        else barricade(level, plan, columns, a.getY(), outX, outZ, alongX, random, n);
        return parts(plan);
    }

    private static void barricade(ServerLevel level, Map<BlockPos, BlockState> plan, List<int[]> columns, int y,
            int outX, int outZ, boolean alongX, RandomSource random, int n) {
        // A way through for friends, away from the ends.
        int passage = n >= 5 ? 2 + random.nextInt(n - 4) : -10;
        int passageWidth = n >= 9 ? 2 : 1;
        int gapEvery = 3 + random.nextInt(2);
        BlockState log = block(Blocks.STRIPPED_SPRUCE_LOG).setValue(RotatedPillarBlock.AXIS,
            alongX ? Direction.Axis.X : Direction.Axis.Z);
        for (int i = 0; i < n; i++) {
            if (i >= passage && i < passage + passageWidth) continue;
            BlockPos at = ground(level, columns.get(i)[0], y, columns.get(i)[1]);
            if (at == null) continue;
            put(plan, at, pick(random, block(Blocks.BARREL), block(Blocks.HAY_BLOCK), block(Blocks.SPRUCE_PLANKS),
                block(Blocks.COBBLESTONE), block(Blocks.COMPOSTER), block(Blocks.CRAFTING_TABLE), log, log));
            // Every few columns stays low: a firing gap.
            if (i % gapEvery != 1) {
                put(plan, at.above(), pick(random, block(Blocks.OAK_FENCE), block(Blocks.SPRUCE_FENCE),
                    block(Blocks.BARREL), block(Blocks.SPRUCE_SLAB), log));
            }
            if (random.nextInt(4) == 0) {
                BlockPos front = ground(level, columns.get(i)[0] + outX, y, columns.get(i)[1] + outZ);
                if (front != null) {
                    put(plan, front, pick(random, block(Blocks.OAK_FENCE), block(Blocks.SPRUCE_FENCE),
                        block(Blocks.COBWEB), block(Blocks.COBBLESTONE_WALL), log));
                }
            }
        }
    }

    private static void wall(ServerLevel level, Map<BlockPos, BlockState> plan, List<int[]> columns, int y,
            RandomSource random) {
        int height = 3 + random.nextInt(2);
        for (int i = 0; i < columns.size(); i++) {
            BlockPos at = ground(level, columns.get(i)[0], y, columns.get(i)[1]);
            if (at == null) continue;
            // The top follows the first column's level where it can, so the wall reads as one.
            int top = Math.max(2, Math.min(height + 3, y + height - at.getY()));
            for (int h = 0; h < top; h++) {
                put(plan, at.above(h), random.nextInt(8) == 0
                    ? pick(random, block(Blocks.MOSSY_STONE_BRICKS), block(Blocks.CRACKED_STONE_BRICKS))
                    : block(Blocks.STONE_BRICKS));
            }
            if (i % 2 == 0) put(plan, at.above(top), block(Blocks.STONE_BRICK_WALL));
        }
    }

    /** A ring of palisade around the spot, with an entrance towards the viewer and one opposite. */
    public static List<Part> ring(ServerLevel level, BlockPos centre, int radius, Vec3 viewer, long seed) {
        RandomSource random = RandomSource.create(seed);
        Map<BlockPos, BlockState> plan = new LinkedHashMap<>();
        int r = Math.max(MIN_RING, Math.min(MAX_RING, radius));
        double entrance = Math.atan2(viewer.z - (centre.getZ() + 0.5), viewer.x - (centre.getX() + 0.5));
        BlockState trunk = pick(random, block(Blocks.SPRUCE_LOG), block(Blocks.OAK_LOG), block(Blocks.DARK_OAK_LOG));
        int base = 2 + random.nextInt(2);
        int points = r * 16;
        for (int i = 0; i < points; i++) {
            double angle = entrance + 2 * Math.PI * i / points;
            // Distance along the ring from the nearer entrance.
            double from = Math.abs(Math.IEEEremainder(angle - entrance, Math.PI)) * r;
            if (from < 1.6) continue;
            int x = centre.getX() + (int) Math.round(Math.cos(angle) * r);
            int z = centre.getZ() + (int) Math.round(Math.sin(angle) * r);
            BlockPos at = ground(level, x, centre.getY(), z);
            if (at == null || plan.containsKey(at)) continue;
            // Taller posts beside the entrances; otherwise a ragged top.
            int height = from < 3 ? base + 2 : base + (Math.floorMod(x * 31 + z * 17, 3) == 0 ? 1 : 0);
            for (int h = 0; h < height; h++) put(plan, at.above(h), trunk);
            if (from < 3) put(plan, at.above(height), block(Blocks.TORCH));
        }
        BlockPos fire = ground(level, centre.getX(), centre.getY(), centre.getZ());
        if (fire != null) put(plan, fire, block(Blocks.CAMPFIRE));
        int stores = 3 + random.nextInt(4);
        for (int i = 0; i < stores; i++) {
            double angle = random.nextDouble() * Math.PI * 2;
            double d = 2 + random.nextDouble() * Math.max(1, r - 4);
            BlockPos at = ground(level, centre.getX() + (int) Math.round(Math.cos(angle) * d), centre.getY(),
                centre.getZ() + (int) Math.round(Math.sin(angle) * d));
            if (at != null && !plan.containsKey(at)) {
                put(plan, at, pick(random, block(Blocks.BARREL), block(Blocks.HAY_BLOCK),
                    block(Blocks.CRAFTING_TABLE), block(Blocks.COMPOSTER)));
            }
        }
        return parts(plan);
    }

    // ---------------- fixed designs

    /** A built-in piece or a schematic file, centred on the spot and turned; empty if it cannot be loaded. */
    public static List<Part> placed(ServerLevel level, Design design, BlockPos at, Rotation rotation) {
        Map<BlockPos, BlockState> local = design.kind() == Kind.FILE ? file(design.id().substring(FILE.length()))
            : piece(design.id());
        if (local.isEmpty()) return List.of();
        int maxX = 0;
        int maxZ = 0;
        for (BlockPos p : local.keySet()) {
            maxX = Math.max(maxX, p.getX());
            maxZ = Math.max(maxZ, p.getZ());
        }
        BlockPos middle = new BlockPos(maxX / 2, 0, maxZ / 2);
        Map<BlockPos, BlockState> plan = new LinkedHashMap<>();
        for (Map.Entry<BlockPos, BlockState> e : local.entrySet()) {
            BlockPos offset = e.getKey().subtract(middle).rotate(rotation);
            BlockState state = e.getValue().rotate(level, at.offset(offset), rotation);
            BlockPos pos = at.offset(offset);
            // Built-in pieces are low and follow the ground; files keep their shape.
            if (design.kind() == Kind.PIECE) {
                BlockPos floor = ground(level, pos.getX(), at.getY(), pos.getZ());
                if (floor == null) continue;
                pos = floor.above(e.getKey().getY());
            }
            put(plan, pos, state);
        }
        return parts(plan);
    }

    /** A built-in piece: x runs along it, z = 1 is its front. */
    private static Map<BlockPos, BlockState> piece(String id) {
        Map<BlockPos, BlockState> out = new LinkedHashMap<>();
        for (int x = 0; x < 7; x++) {
            switch (id) {
                case "sandbags" -> {
                    out.put(new BlockPos(x, 0, 0), block(Blocks.SANDSTONE));
                    if (x != 3) out.put(new BlockPos(x, 1, 0), block(Blocks.SANDSTONE_SLAB));
                }
                case "palisade" -> {
                    int height = x % 2 == 0 ? 3 : 2;
                    for (int y = 0; y < height; y++) out.put(new BlockPos(x, y, 0), block(Blocks.SPRUCE_LOG));
                }
                case "crates" -> {
                    out.put(new BlockPos(x, 0, 0), block(x % 3 == 1 ? Blocks.CRAFTING_TABLE : Blocks.BARREL));
                    if (x % 3 == 0) out.put(new BlockPos(x, 1, 0), block(Blocks.BARREL));
                    if (x % 3 == 2) out.put(new BlockPos(x, 0, 1), block(Blocks.OAK_FENCE));
                }
                default -> {
                }
            }
        }
        return out;
    }

    /** A schematic's blocks (air left out), measured from its lowest corner. */
    private static Map<BlockPos, BlockState> file(String name) {
        Map<BlockPos, BlockState> out = new LinkedHashMap<>();
        try {
            SchematicWrapper wrapper = SchematicController.Instance.load(name);
            if (wrapper == null) return out;
            ISchematic s = wrapper.schema;
            long volume = (long) s.getWidth() * s.getHeight() * s.getLength();
            if (volume <= 0 || volume > 2_000_000) return out;
            for (int y = 0; y < s.getHeight(); y++) {
                for (int z = 0; z < s.getLength(); z++) {
                    for (int x = 0; x < s.getWidth(); x++) {
                        BlockState state = s.getBlockState(x, y, z);
                        if (state == null || state.isAir() || state.is(Blocks.STRUCTURE_VOID)) continue;
                        if (out.size() >= MAX_BLOCKS) return new LinkedHashMap<>(); // too large to build
                        out.put(new BlockPos(x, y, z), state);
                    }
                }
            }
        } catch (Exception e) {
            dev.storm.npcaddon.NpcAddon.LOGGER.warn("Could not load schematic {}", name, e);
            out.clear();
        }
        return out;
    }
}

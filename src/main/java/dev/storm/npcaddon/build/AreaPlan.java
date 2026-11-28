package dev.storm.npcaddon.build;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A rectangle of ground to design for, in its own coordinates: u to the viewer's right, v away from the viewer.
 * Describes it for the model and turns the model's shapes back into blocks.
 */
final class AreaPlan {
    static final int MAX_SIDE = 32;
    static final int MIN_SIDE = 3;
    private static final int MIN_Y = -4;
    private static final int MAX_Y = 24;
    private static final int MAX_BLOCKS = 4000;
    private static final int MAX_SHAPES = 600;
    private static final int NONE = Integer.MIN_VALUE;

    /** Which way v runs. */
    private final Direction away;
    private final int minX;
    private final int minZ;
    private final int maxX;
    private final int maxZ;
    private final int base;
    final int width;
    final int depth;
    /** Ground height of each column relative to the base, or NONE. */
    private final int[][] ground;

    AreaPlan(ServerLevel level, BlockPos a, BlockPos b, Vec3 viewer) {
        minX = Math.min(a.getX(), b.getX());
        minZ = Math.min(a.getZ(), b.getZ());
        maxX = Math.max(a.getX(), b.getX());
        maxZ = Math.max(a.getZ(), b.getZ());
        base = a.getY();
        double dx = viewer.x - (minX + maxX + 1) / 2.0;
        double dz = viewer.z - (minZ + maxZ + 1) / 2.0;
        if (Math.abs(dz) >= Math.abs(dx)) away = dz > 0 ? Direction.NORTH : Direction.SOUTH;
        else away = dx > 0 ? Direction.WEST : Direction.EAST;
        boolean alongX = away.getAxis() == Direction.Axis.Z;
        width = (alongX ? maxX - minX : maxZ - minZ) + 1;
        depth = (alongX ? maxZ - minZ : maxX - minX) + 1;
        ground = new int[width][depth];
        for (int u = 0; u < width; u++) {
            for (int v = 0; v < depth; v++) {
                BlockPos column = column(u, v);
                BlockPos at = Designs.ground(level, column.getX(), base, column.getZ());
                ground[u][v] = at == null ? NONE : at.getY() - base;
            }
        }
    }

    /** The world position of column (u, v) at the base level. */
    private BlockPos column(int u, int v) {
        return switch (away) {
            case NORTH -> new BlockPos(minX + u, base, maxZ - v);
            case SOUTH -> new BlockPos(maxX - u, base, minZ + v);
            case WEST -> new BlockPos(maxX - v, base, maxZ - u);
            default -> new BlockPos(minX + v, base, minZ + u);
        };
    }

    String describe(String instruction) {
        StringBuilder out = new StringBuilder();
        out.append("Request: ").append(instruction).append("\n\n");
        out.append("Area: width ").append(width).append(" (u), depth ").append(depth).append(" (v).\n");
        out.append("World directions: increasing v is ").append(away.getName()).append(", increasing u is ")
            .append(away.getClockWise().getName()).append(".\n");
        out.append("Use at most ").append(MAX_BLOCKS).append(" blocks.\n\n");
        out.append("Ground heights, one row per v, columns u = 0 to ").append(width - 1).append(":\n");
        for (int v = 0; v < depth; v++) {
            out.append("v=").append(v).append(':');
            for (int u = 0; u < width; u++) {
                out.append(' ');
                if (ground[u][v] == NONE) out.append('#');
                else out.append(ground[u][v]);
            }
            out.append('\n');
        }
        return out.toString();
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    /** The blocks the shapes come to. Shapes naming no real block are left out. */
    List<Designs.Part> blocks(Architect.Design design) {
        Map<BlockPos, BlockState> plan = new LinkedHashMap<>();
        int shapes = 0;
        for (Architect.Shape s : design.shapes()) {
            if (s == null || s.block() == null || ++shapes > MAX_SHAPES) continue;
            BlockState state;
            try {
                state = BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK.asLookup(), s.block().trim(), false)
                    .blockState();
            } catch (CommandSyntaxException e) {
                continue;
            }
            // Boxes are cut to the area, so a box lying wholly outside it adds nothing.
            int u1 = Math.max(0, Math.min(s.u1(), s.u2()));
            int u2 = Math.min(width - 1, Math.max(s.u1(), s.u2()));
            int v1 = Math.max(0, Math.min(s.v1(), s.v2()));
            int v2 = Math.min(depth - 1, Math.max(s.v1(), s.v2()));
            int y1 = clamp(Math.min(s.y1(), s.y2()), MIN_Y, MAX_Y);
            int y2 = clamp(Math.max(s.y1(), s.y2()), MIN_Y, MAX_Y);
            for (int u = u1; u <= u2; u++) {
                for (int v = v1; v <= v2; v++) {
                    if (s.followGround() && ground[u][v] == NONE) continue;
                    for (int y = y1; y <= y2; y++) {
                        if (s.hollow() && u > u1 && u < u2 && v > v1 && v < v2 && y > y1 && y < y2) continue;
                        BlockPos pos = column(u, v).above(y + (s.followGround() ? ground[u][v] : 0));
                        if (state.isAir()) plan.remove(pos);
                        else if (plan.size() < MAX_BLOCKS || plan.containsKey(pos)) plan.put(pos, state);
                    }
                }
            }
        }
        List<Designs.Part> out = new ArrayList<>(plan.size());
        plan.forEach((pos, state) -> out.add(new Designs.Part(pos, state)));
        return out;
    }
}

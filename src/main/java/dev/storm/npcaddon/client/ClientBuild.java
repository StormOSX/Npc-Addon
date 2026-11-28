package dev.storm.npcaddon.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.storm.npcaddon.build.Designs;
import dev.storm.npcaddon.network.BuildMenuPacket;
import dev.storm.npcaddon.network.BuildPreviewPacket;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.model.data.ModelData;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.List;

/** Client side of building: the Build tab's data, and the ghost of the structure being placed. */
@Mod.EventBusSubscriber(modid = "npcaddon", value = Dist.CLIENT)
public final class ClientBuild {
    private static final float ALPHA = 0.55f;
    private static final int FULL_BRIGHT = 0xF000F0;

    private static BuildMenuPacket menu = new BuildMenuPacket(List.of(), List.of(), List.of(), 0, 20);
    private static BuildPreviewPacket preview = BuildPreviewPacket.clear();

    private ClientBuild() {}

    public static void setMenu(BuildMenuPacket p) {
        menu = p;
    }

    static BuildMenuPacket menu() {
        return menu;
    }

    public static void setPreview(BuildPreviewPacket p) {
        preview = p;
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut e) {
        preview = BuildPreviewPacket.clear();
    }

    @SubscribeEvent
    public static void render(RenderLevelStageEvent e) {
        if (e.getStage() != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS || preview.anchor() == null) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;
        Vec3 cam = e.getCamera().getPosition();
        PoseStack pose = e.getPoseStack();
        pose.pushPose();
        pose.translate(-cam.x, -cam.y, -cam.z);
        MultiBufferSource.BufferSource buffers = mc.renderBuffers().bufferSource();
        // Every block is drawn through one see-through layer, whatever layer it normally uses.
        MultiBufferSource ghost = type -> new Faded(buffers.getBuffer(Sheets.translucentCullBlockSheet()));

        AABB bounds = new AABB(preview.anchor());
        for (Designs.Part part : preview.parts()) {
            BlockPos at = part.pos();
            bounds = bounds.minmax(new AABB(at));
            if (part.state().getRenderShape() != RenderShape.MODEL) continue;
            pose.pushPose();
            pose.translate(at.getX(), at.getY(), at.getZ());
            mc.getBlockRenderer().renderSingleBlock(part.state(), pose, ghost, FULL_BRIGHT, OverlayTexture.NO_OVERLAY,
                ModelData.EMPTY, null);
            pose.popPose();
        }
        buffers.endBatch(Sheets.translucentCullBlockSheet());

        VertexConsumer lines = buffers.getBuffer(RenderType.lines());
        LevelRenderer.renderLineBox(pose, lines, bounds.inflate(0.02), 0.3f, 0.8f, 1f, 1f);
        LevelRenderer.renderLineBox(pose, lines, new AABB(preview.anchor()).inflate(0.05), 1f, 0.8f, 0.2f, 1f);
        // Blocks without a model of their own (beds, signs and the like) show as outlines.
        for (Designs.Part part : preview.parts()) {
            if (part.state().getRenderShape() != RenderShape.MODEL) {
                LevelRenderer.renderLineBox(pose, lines, new AABB(part.pos()).deflate(0.1), 0.3f, 0.8f, 1f, 0.6f);
            }
        }
        buffers.endBatch(RenderType.lines());
        pose.popPose();
    }

    /** Passes vertices on with less opacity. */
    private record Faded(VertexConsumer to) implements VertexConsumer {
        @Override
        public VertexConsumer vertex(double x, double y, double z) {
            to.vertex(x, y, z);
            return this;
        }

        @Override
        public VertexConsumer color(int r, int g, int b, int a) {
            to.color(r, g, b, (int) (a * ALPHA));
            return this;
        }

        @Override
        public VertexConsumer uv(float u, float v) {
            to.uv(u, v);
            return this;
        }

        @Override
        public VertexConsumer overlayCoords(int u, int v) {
            to.overlayCoords(u, v);
            return this;
        }

        @Override
        public VertexConsumer uv2(int u, int v) {
            to.uv2(u, v);
            return this;
        }

        @Override
        public VertexConsumer normal(float x, float y, float z) {
            to.normal(x, y, z);
            return this;
        }

        @Override
        public void endVertex() {
            to.endVertex();
        }

        @Override
        public void defaultColor(int r, int g, int b, int a) {
            to.defaultColor(r, g, b, a);
        }

        @Override
        public void unsetDefaultColor() {
            to.unsetDefaultColor();
        }
    }
}

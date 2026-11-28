package dev.storm.npcaddon.client;

import dev.storm.npcaddon.build.Designs;
import dev.storm.npcaddon.network.BuildActionPacket;
import dev.storm.npcaddon.network.BuildActionPacket.Action;
import dev.storm.npcaddon.network.BuildMenuPacket;
import dev.storm.npcaddon.network.Net;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.List;

/** The Build tab: pick a design and a squad to preview it; stop, send builders to, or remove earlier jobs. */
public class BuildScreen extends Screen {
    private static final int PW = 420;
    private static final int PH = 246;
    private static final int ROWS = 11;
    private static final int ROW_H = 14;
    private static final int JOB_ROWS = 4;
    private static final int JOB_H = 24;
    private static final int LIST_W = 180;

    private static final int PANEL = 0xF0141922;
    private static final int HEADER = 0xFF1F2733;
    private static final int BORDER = 0xFF3A4556;
    private static final int WELL = 0xFF0E1218;
    private static final int LABEL = 0xFF8B98A8;
    private static final int SELECTED = 0xFF2B4A73;

    private int px;
    private int py;
    private int by;
    private int colA;
    private int colB;
    private int scroll;
    private int jobScroll;
    private int refreshTimer;
    private int job;
    private String design = "barricade";
    private EditBox squad;
    private EditBox radius;
    private EditBox instruction;
    private boolean suggested;

    public BuildScreen() {
        super(Component.literal("NPC Building"));
    }

    @Override
    protected void init() {
        px = (width - PW) / 2;
        py = Tabs.top(height);
        by = py + 30;
        colA = px + 8;
        colB = colA + LIST_W + 10;
        int w = PW - (colB - px) - 8;

        Tabs.build(minecraft, px, py, PW, Tabs.BUILD, this::addRenderableWidget);

        String typed = squad == null ? "" : squad.getValue();
        squad = new EditBox(font, colB + 38, by, w - 38, 16, Component.literal("Squad"));
        squad.setMaxLength(32);
        squad.setFilter(s -> s.matches("[A-Za-z0-9_]{0,32}"));
        squad.setValue(typed);
        addRenderableWidget(squad);

        String size = radius == null ? "8" : radius.getValue();
        radius = new EditBox(font, colB + w - 30, by + 20, 30, 16, Component.literal("Camp radius"));
        radius.setValue(size);
        radius.setFilter(s -> s.matches("\\d{0,2}"));
        addRenderableWidget(radius);

        String words = instruction == null ? "" : instruction.getValue();
        instruction = new EditBox(font, colA, by + 197, PW - 16, 16, Component.literal("What to build"));
        instruction.setMaxLength(BuildActionPacket.MAX_TEXT);
        instruction.setHint(Component.literal("Describe what to build, e.g. a hasty barricade of broken carts"));
        instruction.setValue(words);
        instruction.visible = design.equals(Designs.DESCRIBE.id());
        addRenderableWidget(instruction);

        addRenderableWidget(new FlatButton(colB, by + 40, w, 20, "Preview", new ItemStack(Items.BRICKS), 0x3F8F3F,
            "Place the design with the command wand, then sneak + right-click to build it", () -> {
                String name = squad.getValue().trim();
                if (name.isEmpty()) return;
                Net.CHANNEL.sendToServer(new BuildActionPacket(Action.PREVIEW, design, name, campRadius(),
                    instruction.visible ? instruction.getValue() : ""));
                minecraft.setScreen(null);
            }));

        int third = (w - 8) / 3;
        int y = by + 82 + JOB_ROWS * JOB_H;
        addRenderableWidget(new FlatButton(colB, y, third, 16, "Stop", null, 0x6B4F2F,
            "Stop building the selected job; unbuilt blocks are refunded", () -> act(Action.STOP)));
        addRenderableWidget(new FlatButton(colB + third + 4, y, third, 16, "Send", null, 0x2F5F9F,
            "Send the squad named above to work on the selected job", () -> act(Action.SEND)));
        addRenderableWidget(new FlatButton(colB + 2 * (third + 4), y, third, 16, "Remove", null, 0x8A2F2F,
            "The squad named above takes the structure down and restores what was there", () -> act(Action.REMOVE)));

        Net.CHANNEL.sendToServer(BuildActionPacket.list());
    }

    private int campRadius() {
        try {
            return Integer.parseInt(radius.getValue());
        } catch (NumberFormatException e) {
            return 8;
        }
    }

    private void act(Action action) {
        if (job != 0) {
            Net.CHANNEL.sendToServer(new BuildActionPacket(action, "", squad.getValue().trim(), job, ""));
        }
    }

    @Override
    public void tick() {
        super.tick();
        instruction.visible = design.equals(Designs.DESCRIBE.id());
        BuildMenuPacket menu = ClientBuild.menu();
        if (menu.jobs().stream().noneMatch(j -> j.id() == job)) {
            job = menu.jobs().isEmpty() ? 0 : menu.jobs().get(menu.jobs().size() - 1).id();
        }
        jobScroll = Math.max(0, Math.min(jobScroll, menu.jobs().size() - JOB_ROWS));
        if (!suggested && refreshTimer > 2 && !menu.squads().isEmpty()) {
            suggested = true;
            if (squad.getValue().isEmpty()) squad.setValue(menu.squads().get(0));
        }
        if (++refreshTimer % 20 == 0) Net.CHANNEL.sendToServer(BuildActionPacket.list());
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private boolean overDesigns(double mx, double my) {
        return mx >= colA && mx < colA + LIST_W && my >= by + 12 && my < by + 12 + ROWS * ROW_H;
    }

    private boolean overJobs(double mx, double my) {
        return mx >= colB && mx < px + PW - 8 && my >= by + 78 && my < by + 78 + JOB_ROWS * JOB_H;
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (overDesigns(mx, my)) {
            List<BuildMenuPacket.Option> list = ClientBuild.menu().designs();
            int i = scroll + (int) ((my - (by + 12)) / ROW_H);
            if (i < list.size()) design = list.get(i).id();
            return true;
        }
        if (overJobs(mx, my)) {
            List<BuildMenuPacket.Job> list = ClientBuild.menu().jobs();
            int i = jobScroll + (int) ((my - (by + 78)) / JOB_H);
            if (i < list.size()) job = list.get(i).id();
            return true;
        }
        return super.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double delta) {
        int step = (int) -Math.signum(delta);
        if (overDesigns(mx, my)) {
            int max = Math.max(0, ClientBuild.menu().designs().size() - ROWS);
            scroll = Math.max(0, Math.min(max, scroll + step));
            return true;
        }
        if (overJobs(mx, my)) {
            int max = Math.max(0, ClientBuild.menu().jobs().size() - JOB_ROWS);
            jobScroll = Math.max(0, Math.min(max, jobScroll + step));
            return true;
        }
        return super.mouseScrolled(mx, my, delta);
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float pt) {
        renderBackground(g);
        g.fill(px, py, px + PW, py + PH, PANEL);
        g.renderOutline(px, py, PW, PH, BORDER);
        g.fill(px + 1, py + 1, px + PW - 1, py + 22, HEADER);
        g.drawString(font, "Building", px + 8, py + 7, 0xFFFFFFFF);

        BuildMenuPacket menu = ClientBuild.menu();
        g.drawString(font, "DESIGN", colA, by, LABEL);
        g.fill(colA, by + 10, colA + LIST_W, by + 14 + ROWS * ROW_H, WELL);
        g.renderOutline(colA, by + 10, LIST_W, ROWS * ROW_H + 4, BORDER);
        List<BuildMenuPacket.Option> designs = menu.designs();
        for (int r = 0; r < ROWS && scroll + r < designs.size(); r++) {
            BuildMenuPacket.Option o = designs.get(scroll + r);
            int y = by + 12 + r * ROW_H;
            if (o.id().equals(design)) g.fill(colA + 1, y - 1, colA + LIST_W - 1, y + ROW_H - 1, SELECTED);
            g.drawString(font, font.plainSubstrByWidth(o.label(), LIST_W - 10), colA + 4, y + 1, 0xFFFFFFFF);
        }
        if (designs.size() > ROWS) {
            int trackH = ROWS * ROW_H;
            int barH = Math.max(8, trackH * ROWS / designs.size());
            int barY = by + 12 + (trackH - barH) * scroll / (designs.size() - ROWS);
            g.fill(colA + LIST_W - 3, barY, colA + LIST_W - 1, barY + barH, 0xFF5A6678);
        }
        g.drawString(font, "1 gold per " + menu.blocksPerGold() + " blocks. You have " + menu.gold(), colA,
            by + 172, 0xFFE0B04B);
        if (menu.squads().isEmpty()) {
            g.drawString(font, "No free builders: hire one", colA, by + 184, 0xFFE05A4B);
        }

        int w = PW - (colB - px) - 8;
        g.drawString(font, "Squad", colB, by + 4, LABEL);
        g.drawString(font, "Camp radius", colB, by + 24, LABEL);
        g.drawString(font, "JOBS", colB, by + 66, LABEL);
        g.fill(colB, by + 76, colB + w, by + 80 + JOB_ROWS * JOB_H, WELL);
        g.renderOutline(colB, by + 76, w, JOB_ROWS * JOB_H + 4, BORDER);
        List<BuildMenuPacket.Job> jobs = menu.jobs();
        if (jobs.isEmpty()) g.drawString(font, "Nothing built yet", colB + 4, by + 82, 0xFF707070);
        for (int r = 0; r < JOB_ROWS && jobScroll + r < jobs.size(); r++) {
            BuildMenuPacket.Job j = jobs.get(jobScroll + r);
            int y = by + 78 + r * JOB_H;
            if (j.id() == job) g.fill(colB + 1, y, colB + w - 1, y + JOB_H - 1, SELECTED);
            g.drawString(font, font.plainSubstrByWidth(j.design(), w - 70), colB + 4, y + 2, 0xFFFFFFFF);
            String at = j.x() + ", " + j.z();
            g.drawString(font, at, colB + w - 5 - font.width(at), y + 2, LABEL);
            String state = j.phase() == 1 ? "Finished, " + j.total() + " blocks"
                : (j.phase() == 0 ? "Building " + j.placed() + "/" + j.total() : "Removing, " + j.placed() + " left")
                    + (j.builders() == 0 ? " - waiting" : " - " + j.builders() + " at work");
            g.drawString(font, font.plainSubstrByWidth(state, w - 8), colB + 4, y + 13,
                j.phase() == 1 ? 0xFF6FCF6F : j.builders() == 0 ? 0xFFE0B04B : 0xFF8FD6C8);
        }
        super.render(g, mx, my, pt);
    }
}

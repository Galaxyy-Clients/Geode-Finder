package dev.geodefinder;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.AmethystClusterBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

import java.util.*;

public class GeodeFinder implements ClientModInitializer {
    private static final int RADIUS_CHUNKS = 128;

    private final Map<ChunkPos, List<BlockPos>> found = new HashMap<>();
    private final Set<ChunkPos> loaded = new HashSet<>();
    private final ArrayDeque<ChunkPos> queue = new ArrayDeque<>();
    private ClientLevel world;
    private boolean enabled = true, boxes = true, hud = true;
    private int ticks;

    @Override
    public void onInitializeClient() {
        KeyMapping open = KeyMappingHelper.registerKeyMapping(
                new KeyMapping("Open Geode Finder", InputConstants.J, KeyMapping.Category.MISC));

        ClientChunkEvents.CHUNK_LOAD.register((w, chunk) -> {
            checkWorld(w);
            loaded.add(chunk.getPos());
            queue.add(chunk.getPos());
        });
        ClientChunkEvents.CHUNK_UNLOAD.register((w, chunk) -> loaded.remove(chunk.getPos()));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (client.level == null || client.player == null) return;
            checkWorld(client.level);
            while (open.consumeClick()) client.gui.setScreen(new Menu());
            if (++ticks % 600 == 0 && queue.isEmpty()) queue.addAll(loaded);
            for (int i = 0; i < 4 && !queue.isEmpty(); i++) scan(queue.poll());
            if (enabled && boxes) drawBoxes(client);
        });

        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("geodefinder", "hud"),
                (graphics, delta) -> drawHud(graphics));
    }

    private void checkWorld(ClientLevel w) {
        if (w != world) {
            world = w;
            found.clear();
            loaded.clear();
            queue.clear();
        }
    }

    private void scan(ChunkPos pos) {
        if (!loaded.contains(pos)) return;
        LevelChunk chunk = world.getChunkSource().getChunkNow(pos.x(), pos.z());
        if (chunk == null) return;
        List<BlockPos> hits = new ArrayList<>();
        LevelChunkSection[] sections = chunk.getSections();
        for (int s = 0; s < sections.length; s++) {
            LevelChunkSection section = sections[s];
            if (section.hasOnlyAir() || !section.maybeHas(st -> st.is(Blocks.AMETHYST_CLUSTER))) continue;
            int baseY = (chunk.getMinSectionY() + s) * 16;
            for (int x = 0; x < 16; x++)
                for (int y = 0; y < 16; y++)
                    for (int z = 0; z < 16; z++) {
                        BlockState st = section.getBlockState(x, y, z);
                        if (!st.is(Blocks.AMETHYST_CLUSTER)) continue;
                        BlockPos p = new BlockPos(pos.getMinBlockX() + x, baseY + y, pos.getMinBlockZ() + z);
                        // Geode clusters sit on budding amethyst; this skips decorations.
                        Direction facing = st.getValue(AmethystClusterBlock.FACING);
                        if (world.getBlockState(p.relative(facing.getOpposite())).is(Blocks.BUDDING_AMETHYST))
                            hits.add(p);
                    }
        }
        if (hits.isEmpty()) found.remove(pos);
        else found.put(pos, hits);
    }

    private boolean inRange(ChunkPos c, ChunkPos me) {
        long dx = c.x() - me.x(), dz = c.z() - me.z();
        return dx * dx + dz * dz <= (long) RADIUS_CHUNKS * RADIUS_CHUNKS;
    }

    private List<BlockPos> inRangeClusters(Minecraft client) {
        ChunkPos me = client.player.chunkPosition();
        List<BlockPos> out = new ArrayList<>();
        found.forEach((c, l) -> { if (inRange(c, me)) out.addAll(l); });
        out.sort(Comparator.comparingDouble(p -> p.distSqr(client.player.blockPosition())));
        return out;
    }

    private void drawBoxes(Minecraft client) {
        double max = client.options.renderDistance().get() * 16.0;
        try (var ignored = client.collectPerTickGizmos()) {
            for (List<BlockPos> l : found.values())
                for (BlockPos p : l)
                    if (p.closerThan(client.player.blockPosition(), max))
                        Gizmos.cuboid(p, GizmoStyle.stroke(0xFFC878FF)).setAlwaysOnTop();
        }
    }

    /** Nearest geodes as {position, cluster count}. */
    private List<Map.Entry<BlockPos, Integer>> geodes(Minecraft client) {
        List<Map.Entry<BlockPos, Integer>> out = new ArrayList<>();
        for (BlockPos p : inRangeClusters(client)) {
            var match = out.stream().filter(e -> e.getKey().distSqr(p) <= 256).findFirst();
            if (match.isPresent()) match.get().setValue(match.get().getValue() + 1);
            else out.add(new AbstractMap.SimpleEntry<>(p, 1));
        }
        return out;
    }

    private void panel(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        g.fill(x, y, x + w, y + h, 0xD0120C1C);
        g.fill(x, y, x + w, y + 2, 0xFFC878FF);
    }

    private void drawHud(GuiGraphicsExtractor g) {
        Minecraft client = Minecraft.getInstance();
        if (!enabled || !hud || client.player == null) return;
        List<BlockPos> all = inRangeClusters(client);
        var font = client.font;
        panel(g, 6, 6, 150, 34);
        g.text(font, "Geode Finder  " + all.size(), 12, 13, 0xFFE2BBFF, true);
        g.text(font, all.isEmpty() ? "Explore to scan" : "Nearest " + all.get(0).toShortString(),
                12, 26, 0xFFFFFFFF, true);
    }

    private class Menu extends Screen {
        Menu() { super(Component.literal("Geode Finder")); }

        @Override
        protected void init() {
            toggle(0, "Finder", () -> enabled, () -> enabled = !enabled);
            toggle(1, "Boxes", () -> boxes, () -> boxes = !boxes);
            toggle(2, "HUD", () -> hud, () -> hud = !hud);
        }

        private void toggle(int i, String name, java.util.function.BooleanSupplier get, Runnable flip) {
            addRenderableWidget(Button.builder(label(name, get.getAsBoolean()), b -> {
                flip.run();
                b.setMessage(label(name, get.getAsBoolean()));
            }).bounds(width / 2 - 116 + i * 78, height / 2 + 45, 76, 20).build());
        }

        private Component label(String name, boolean on) {
            return Component.literal(name + (on ? ": ON" : ": OFF"));
        }

        @Override
        public void extractRenderState(GuiGraphicsExtractor g) {
            int x = width / 2 - 124, y = height / 2 - 75;
            panel(g, x, y, 248, 148);
            g.text(font, "GEODE FINDER", x + 10, y + 12, 0xFFE2BBFF, true);
            var list = geodes(minecraft);
            if (list.isEmpty()) g.text(font, "No grown clusters found yet.", x + 10, y + 32, 0xFFAAAAAA, true);
            for (int i = 0; i < Math.min(5, list.size()); i++) {
                BlockPos p = list.get(i).getKey();
                g.text(font, p.toShortString(), x + 10, y + 32 + i * 16, 0xFFFFFFFF, true);
                g.text(font, list.get(i).getValue() + " clusters", x + 170, y + 32 + i * 16, 0xFFC878FF, true);
            }
            super.extractRenderState(g);
        }

        @Override
        public boolean isPauseScreen() { return false; }
    }
}

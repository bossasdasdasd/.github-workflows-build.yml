package pl.froglight;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.text.ClickEvent;
import net.minecraft.text.HoverEvent;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.ChunkSectionPos;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.ChunkStatus;
import net.minecraft.world.chunk.WorldChunk;

import java.util.*;

public class FroglightFinder implements ClientModInitializer {
    private static final int CHUNKS_PER_TICK = 4;
    private static final int MIN_FROGLIGHTS = 5;
    private static final int MARKER_RADIUS = 3;
    private static final int SAME_FARM_DISTANCE = 48;
    private static final int PAUSE_TICKS = 100;

    private boolean enabled = true;
    private int pause = 0;
    private ClientWorld lastWorld;
    private final Deque<ChunkPos> queue = new ArrayDeque<>();
    private final Map<ChunkPos, List<BlockPos>> froglights = new HashMap<>();
    // znalezione miejsca, osobno dla kazdego wymiaru
    private final Map<String, List<BlockPos>> found = new HashMap<>();

    @Override
    public void onInitializeClient() {
                KeyBinding key = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "Włącz/wyłącz FrogFinder", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_G,
                KeyBinding.Category.create(Identifier.of("froglightfinder", "main"))));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (key.wasPressed()) {
                if (client.player == null) continue;
                enabled = !enabled;
                reset();
                client.player.sendMessage(Text.literal(
                        "FrogFinder: " + (enabled ? "włączony" : "wyłączony")), true);
            }
        });
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registry) -> dispatcher.register(
                ClientCommandManager.literal("frogfinder")
                        .then(ClientCommandManager.literal("toggle").executes(ctx -> {
                            enabled = !enabled;
                            reset();
                            ctx.getSource().sendFeedback(Text.literal(
                                    "FrogFinder: " + (enabled ? "włączony" : "wyłączony")
                                            + " (działa tylko w singleplayerze)"));
                            return 1;
                        }))
                        .then(ClientCommandManager.literal("clear").executes(ctx -> {
                            found.clear();
                            ctx.getSource().sendFeedback(Text.literal("FrogFinder: wyczyszczono listę."));
                            return 1;
                        }))));
    }

    private void reset() {
        queue.clear();
        froglights.clear();
        pause = 0;
    }

    private void tick(MinecraftClient client) {
        if (client.world != lastWorld) {
            if (client.world == null) found.clear();
            lastWorld = client.world;
            reset();
        }
        if (!enabled || client.world == null || client.player == null
                || !client.isInSingleplayer()) return;
        if (pause > 0) {
            pause--;
            return;
        }
        if (queue.isEmpty()) fillQueue(client);

        for (int i = 0; i < CHUNKS_PER_TICK && !queue.isEmpty(); i++) {
            scan(client.world, queue.poll());
        }
        if (queue.isEmpty()) {
            report(client);
            froglights.clear();
            pause = PAUSE_TICKS;
        }
    }

    private void fillQueue(MinecraftClient client) {
        int r = client.options.getViewDistance().getValue();
        ChunkPos me = client.player.getChunkPos();
        for (int x = -r; x <= r; x++)
            for (int z = -r; z <= r; z++)
                queue.add(new ChunkPos(me.x + x, me.z + z));
    }

    private static boolean isFroglight(BlockState s) {
        return s.isOf(Blocks.OCHRE_FROGLIGHT) || s.isOf(Blocks.VERDANT_FROGLIGHT)
                || s.isOf(Blocks.PEARLESCENT_FROGLIGHT);
    }

    private void scan(ClientWorld world, ChunkPos pos) {
        if (!(world.getChunkManager().getChunk(pos.x, pos.z, ChunkStatus.FULL, false)
                instanceof WorldChunk chunk)) return;
        List<BlockPos> hits = new ArrayList<>();
        ChunkSection[] sections = chunk.getSectionArray();
        for (int i = 0; i < sections.length; i++) {
            if (!sections[i].hasAny(FroglightFinder::isFroglight)) continue;
            int baseY = ChunkSectionPos.getBlockCoord(chunk.sectionIndexToCoord(i));
            for (int x = 0; x < 16; x++)
                for (int y = 0; y < 16; y++)
                    for (int z = 0; z < 16; z++)
                        if (isFroglight(sections[i].getBlockState(x, y, z)))
                            hits.add(new BlockPos(pos.getStartX() + x, baseY + y, pos.getStartZ() + z));
        }
        if (!hits.isEmpty()) froglights.put(pos, hits);
    }

    private static boolean hasFarmBlock(ClientWorld world, BlockPos center) {
        for (BlockPos p : BlockPos.iterate(center.add(-MARKER_RADIUS, -MARKER_RADIUS, -MARKER_RADIUS),
                center.add(MARKER_RADIUS, MARKER_RADIUS, MARKER_RADIUS))) {
            BlockState s = world.getBlockState(p);
            if (s.isOf(Blocks.MAGMA_BLOCK) || s.isOf(Blocks.HOPPER) || s.isOf(Blocks.POWDER_SNOW)) return true;
        }
        return false;
    }

    /** Laczy sasiadujace chunki w klastry i zglasza te, ktore wygladaja na farmy. */
    private void report(MinecraftClient client) {
        Set<ChunkPos> left = new HashSet<>(froglights.keySet());
        while (!left.isEmpty()) {
            Deque<ChunkPos> open = new ArrayDeque<>();
            ChunkPos start = left.iterator().next();
            left.remove(start);
            open.add(start);
            List<BlockPos> cluster = new ArrayList<>();
            while (!open.isEmpty()) {
                ChunkPos c = open.poll();
                cluster.addAll(froglights.get(c));
                for (int x = -1; x <= 1; x++)
                    for (int z = -1; z <= 1; z++) {
                        ChunkPos n = new ChunkPos(c.x + x, c.z + z);
                        if (left.remove(n)) open.add(n);
                    }
            }
            if (cluster.size() < MIN_FROGLIGHTS) continue;
            if (cluster.stream().noneMatch(p -> hasFarmBlock(client.world, p))) continue;
            announce(client, cluster);
        }
    }

    private void announce(MinecraftClient client, List<BlockPos> cluster) {
        int x = (int) Math.floor(cluster.stream().mapToInt(BlockPos::getX).average().orElse(0));
        int y = (int) Math.floor(cluster.stream().mapToInt(BlockPos::getY).average().orElse(0));
        int z = (int) Math.floor(cluster.stream().mapToInt(BlockPos::getZ).average().orElse(0));
        BlockPos center = new BlockPos(x, y, z);

        String dim = client.world.getRegistryKey().getValue().toString();
        List<BlockPos> known = found.computeIfAbsent(dim, k -> new ArrayList<>());
        if (known.stream().anyMatch(p -> p.isWithinDistance(center, SAME_FARM_DISTANCE))) return;
        known.add(center);

        String coords = x + " " + y + " " + z;
        Text button = Text.literal(" [KOPIUJ]").styled(s -> s
                .withColor(Formatting.GREEN)
                .withClickEvent(new ClickEvent.CopyToClipboard(coords))
                .withHoverEvent(new HoverEvent.ShowText(Text.literal("Kopiuj koordynaty"))));
        client.player.sendMessage(Text.literal("Farma froglightów: X=" + x + " Y=" + y + " Z=" + z
                + " (bloków: " + cluster.size() + ")").append(button), false);
    }
}

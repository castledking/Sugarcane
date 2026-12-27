package lab;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.BundlePacket;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundForgetLevelChunkPacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.lighting.LayerLightEventListener;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Runs inside of the unmodified game client, as {@code -javaagent}. It changes no class of the game. It reads commands
 * from standard input, and tells what the client itself has loaded, lit and received.
 */
public final class ClientAgent {
    /** Chunks that arrived and were not taken back, as the network thread sees it. */
    private static final Set<Long> KNOWN = ConcurrentHashMap.newKeySet();
    private static final AtomicLong CHUNKS = new AtomicLong(), CHANGES = new AtomicLong(), LIGHTS = new AtomicLong(), EARLY = new AtomicLong(), RESPAWNS = new AtomicLong();
    private static final List<String> FIRST = new ArrayList<>();
    private static Channel watched;

    public static void premain(String args) {
        Thread thread = new Thread(ClientAgent::run, "agent");
        thread.setDaemon(true);
        thread.start();
        Thread watcher = new Thread(ClientAgent::watch, "agent-watch");
        watcher.setDaemon(true);
        watcher.start();
    }

    private static Minecraft game() {
        return Minecraft.getInstance();
    }

    /** Looks at every packet right before the game handles it. The game is not up yet when this starts. */
    private static void watch() {
        try {
            Field joining = ConnectScreen.class.getDeclaredField("connection"), channel = Connection.class.getDeclaredField("channel");
            joining.setAccessible(true);
            channel.setAccessible(true);
            while (true) {
                Thread.sleep(1);
                Minecraft game = game();
                if (game == null || game.gui == null) continue;
                Connection connection = game.gui.screen() instanceof ConnectScreen screen ? (Connection) joining.get(screen)
                    : game.getConnection() != null ? game.getConnection().getConnection() : null;
                Channel now = connection == null ? null : (Channel) channel.get(connection);
                if (now == null || now == watched || now.pipeline().get("packet_handler") == null) continue;
                now.pipeline().addBefore("packet_handler", "agent", new ChannelInboundHandlerAdapter() {
                    @Override
                    public void channelRead(ChannelHandlerContext ctx, Object message) {
                        if (message instanceof BundlePacket<?> bundle) {
                            for (Packet<?> packet : bundle.subPackets()) look(packet);
                        } else {
                            look(message);
                        }
                        ctx.fireChannelRead(message);
                    }
                });
                watched = now;
            }
        } catch (Throwable t) {
            t.printStackTrace();
        }
    }

    private static void look(Object packet) {
        switch (packet) {
            case ClientboundLevelChunkWithLightPacket chunk -> {
                CHUNKS.incrementAndGet();
                KNOWN.add(ChunkPos.pack(chunk.x(), chunk.z()));
            }
            case ClientboundForgetLevelChunkPacket forget -> KNOWN.remove(forget.pos().pack());
            case ClientboundLoginPacket login -> KNOWN.clear();
            case ClientboundRespawnPacket respawn -> {
                RESPAWNS.incrementAndGet();
                KNOWN.clear();
            }
            case ClientboundBlockUpdatePacket change -> changed(change.getPos(), "block");
            case ClientboundSectionBlocksUpdatePacket changes -> changes.runUpdates((pos, state) -> changed(pos, "blocks"));
            case ClientboundBlockEntityDataPacket data -> changed(data.getPos(), "block entity");
            case ClientboundLightUpdatePacket light -> {
                LIGHTS.incrementAndGet();
                expect(light.x(), light.z(), "light");
            }
            default -> {
            }
        }
    }

    private static void changed(BlockPos pos, String what) {
        CHANGES.incrementAndGet();
        expect(pos.getX() >> 4, pos.getZ() >> 4, what);
    }

    private static void expect(int x, int z, String what) {
        if (KNOWN.contains(ChunkPos.pack(x, z))) return;
        EARLY.incrementAndGet();
        synchronized (FIRST) {
            if (FIRST.size() < 5) FIRST.add(what + " in " + x + " " + z + " after " + CHUNKS + " chunks");
        }
    }

    private static void run() {
        try (BufferedReader in = new BufferedReader(new InputStreamReader(System.in))) {
            for (String line; (line = in.readLine()) != null; ) {
                String[] words = line.split(" ");
                if (words[0].equals("quit")) {
                    game().execute(game()::stop);
                    continue;
                }
                while (game() == null) Thread.sleep(100);
                String answer = line.startsWith("status") ? game().submit(ClientAgent::status).join() : game().submit(() -> act(words)).join();
                say(words[0] + " " + answer);
            }
        } catch (Throwable t) {
            t.printStackTrace();
        }
    }

    private static void say(String text) {
        System.out.println("CLIENT " + text);
    }

    private static String act(String[] words) {
        Minecraft game = game();
        BlockPos pos = words.length == 4 ? new BlockPos(Integer.parseInt(words[1]), Integer.parseInt(words[2]), Integer.parseInt(words[3])) : null;
        switch (words[0]) {
            case "dump" -> {
                try {
                    return "" + dump(Path.of(words[1]), Integer.parseInt(words[2]));
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            }
            case "shot" -> Screenshot.takeScreenshot(game.gameRenderer.mainRenderTarget(), image -> {
                try (image) {
                    image.writeToFile(Path.of(words[1]));
                    say("saved " + words[1]);
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            });
            case "break" -> {
                return "" + game.gameMode.startDestroyBlock(pos, Direction.UP);
            }
            case "place" -> {
                return "" + game.gameMode.useItemOn(game.player, InteractionHand.MAIN_HAND,
                    new BlockHitResult(Vec3.atCenterOf(pos).add(0, 0.5, 0), Direction.UP, pos, false));
            }
            case "look" -> {
                game.player.setYRot(Float.parseFloat(words[1]));
                game.player.setXRot(Float.parseFloat(words[2]));
            }
            default -> throw new IllegalArgumentException(words[0]);
        }
        return "";
    }

    private static String status() {
        Minecraft game = game();
        ClientLevel level = game.level;
        String screen = game.gui.screen() == null ? "" : game.gui.screen().getClass().getSimpleName() + ": " + game.gui.screen().getNarrationMessage().getString();
        TreeMap<String, Object> out = new TreeMap<>();
        out.put("screen", quote(screen));
        out.put("connected", game.getConnection() != null && game.getConnection().getConnection().isConnected());
        out.put("packets_chunks", CHUNKS);
        out.put("packets_changes", CHANGES);
        out.put("packets_lights", LIGHTS);
        out.put("packets_early", EARLY);
        out.put("respawns", RESPAWNS);
        synchronized (FIRST) {
            out.put("first_early", "[" + FIRST.stream().map(ClientAgent::quote).collect(Collectors.joining(",")) + "]");
        }
        out.put("fps", game.getFps());
        if (level != null && game.player != null) {
            out.put("world", quote(level.dimension().identifier().toString()));
            out.put("x", String.format(Locale.ROOT, "%.2f", game.player.getX()));
            out.put("y", String.format(Locale.ROOT, "%.2f", game.player.getY()));
            out.put("z", String.format(Locale.ROOT, "%.2f", game.player.getZ()));
            out.put("loaded", level.getChunkSource().getLoadedChunksCount());
            out.put("view", game.options.getEffectiveRenderDistance());
            out.put("known", "[" + KNOWN.stream().map(String::valueOf).collect(Collectors.joining(",")) + "]");
            // Chunks that arrived, but that the game does not have. It ignores those that are too far away
            out.put("lost", KNOWN.stream().filter(key -> level.getChunkSource().getChunk(ChunkPos.getX(key), ChunkPos.getZ(key), ChunkStatus.FULL, false) == null).count());
            out.put("drawn", game.levelRenderer.visibleSections().size());
            out.put("all_drawn", game.levelRenderer.hasRenderedAllSections());
            out.put("light_work", level.getLightEngine().hasLightWork() || !waitingLight(level).isEmpty());
        }
        return "{" + out.entrySet().stream().map(e -> quote(e.getKey()) + ":" + e.getValue()).collect(Collectors.joining(",")) + "}";
    }

    /** Light that arrived and that the game takes over bit by bit, a few in each frame. */
    private static java.util.Deque<?> waitingLight(ClientLevel level) {
        try {
            Field queue = ClientLevel.class.getDeclaredField("lightUpdateQueue");
            queue.setAccessible(true);
            return (java.util.Deque<?>) queue.get(level);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String quote(String text) {
        return '"' + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ") + '"';
    }

    /** All chunks around the player with every block and both kinds of light, in the same format as ClientProbe on the server. */
    private static int dump(Path file, int radius) throws IOException {
        ClientLevel level = game().level;
        ChunkPos middle = game().player.chunkPosition();
        int chunks = 0;
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(file), 1 << 16))) {
            for (int x = middle.x() - radius; x <= middle.x() + radius; x++) {
                for (int z = middle.z() - radius; z <= middle.z() + radius; z++) {
                    LevelChunk chunk = level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false);
                    if (chunk == null) continue;
                    chunks++;
                    out.writeInt(x);
                    out.writeInt(z);
                    out.writeInt(chunk.getSections().length);
                    for (LevelChunkSection section : chunk.getSections()) {
                        for (int i = 0; i < 4096; i++) {
                            BlockState state = section.getBlockState(i & 15, i >> 8, i >> 4 & 15);
                            // The game never tells its clients how old a fire is
                            out.writeInt(Block.getId(state.is(Blocks.FIRE) ? state.setValue(FireBlock.AGE, 0) : state));
                        }
                    }
                    BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
                    LayerLightEventListener sky = level.getLightEngine().getLayerListener(LightLayer.SKY), block = level.getLightEngine().getLayerListener(LightLayer.BLOCK);
                    for (int i = 0; i < chunk.getSections().length * 4096; i++) {
                        pos.set((x << 4) + (i & 15), level.getMinY() + (i >> 8), (z << 4) + (i >> 4 & 15));
                        out.writeByte(sky.getLightValue(pos) << 4 | block.getLightValue(pos));
                    }
                }
            }
        }
        return chunks;
    }
}

package lab;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Chest;
import org.bukkit.block.Sign;
import org.bukkit.block.TileState;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.sign.Side;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** Two places with nine awkward chunks each, whose blocks change while players come and go. */
public final class ChunkProbe extends JavaPlugin {
    /** How many kinds of blocks a section has besides air. Each of these is stored and sent in another way. */
    private static final int[] KINDS = {2, 5, 15, 16, 40, 100, 255, 256, 500};
    private static final int[] PLACES = {4104 >> 4, 12296 >> 4};
    private final List<BlockData> blocks = new ArrayList<>();

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        World world = Bukkit.getWorlds().getFirst();
        switch (args[0]) {
            case "hook" -> hook(Bukkit.getPlayerExact(args[1]));
            case "prepare" -> {
                for (Material material : Material.values()) {
                    if (material.isLegacy() || !material.isBlock() || !material.isOccluding() || material.hasGravity()) continue;
                    if (material.name().endsWith("CORAL_BLOCK") && !material.name().startsWith("DEAD")) continue; // dies on its own
                    BlockData data = material.createBlockData();
                    if (!data.isRandomlyTicked() && !(data.createBlockState() instanceof TileState)) this.blocks.add(data);
                }
                String[] sides = {"none", "side", "up"};
                for (int i = 0; i < 16 * 27; i++) { // There are not enough solid blocks for the largest sections
                    this.blocks.add(Bukkit.createBlockData("minecraft:redstone_wire[power=" + i / 27 + ",north=" + sides[i / 9 % 3] + ",east="
                        + sides[i / 3 % 3] + ",west=" + sides[i % 3] + "]"));
                }
                System.out.println("CHUNKS ids {\"diamond\":" + id(Material.DIAMOND_ORE.createBlockData()) + ",\"stone\":" + id(Material.STONE.createBlockData())
                    + ",\"deepslate\":" + id(Material.DEEPSLATE.createBlockData()) + ",\"blocks\":" + this.blocks.size() + "}");
                each(world, (chunk, number) -> {
                    chunk.addPluginChunkTicket(this);
                    this.fill(chunk, number);
                    System.out.println("CHUNKS filled " + number);
                });
            }
            case "churn" -> {
                int ticks = Integer.parseInt(args[1]);
                each(world, (chunk, number) -> {
                    int[] tick = {0};
                    Bukkit.getRegionScheduler().runAtFixedRate(this, world, chunk.getX(), chunk.getZ(), task -> {
                        if (tick[0]++ < ticks) {
                            this.churn(chunk, number, tick[0]);
                            return;
                        }
                        task.cancel();
                        System.out.println("CHUNKS churned " + number);
                    }, 1, 1);
                });
            }
            case "truth" -> each(world, (chunk, number) -> {
                try {
                    Files.write(Path.of(args[1] + "-" + number + ".bin"), truth(chunk));
                } catch (IOException | ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
                System.out.println("CHUNKS truth " + number);
            });
            case "repeated" -> System.out.println("CHUNKS repeated " + repeated());
            default -> throw new IllegalArgumentException(args[0]);
        }
        return true;
    }

    private interface Action {
        void run(Chunk chunk, int number);
    }

    private void each(World world, Action action) {
        for (int i = 0; i < 18; i++) {
            int number = i, x = PLACES[i / 9] - 1 + i % 3, z = i / 3 % 3 - 1;
            world.getChunkAtAsync(x, z).thenAccept(chunk -> Bukkit.getRegionScheduler().execute(this, world, x, z, () -> action.run(chunk, number)));
        }
    }

    private void fill(Chunk chunk, int number) {
        Random random = new Random(number);
        for (int section = 0; section < KINDS.length; section++) {
            int kinds = KINDS[(section + number) % KINDS.length], first = random.nextInt(this.blocks.size());
            for (int i = 0; i < 4096; i++) {
                BlockData data = this.blocks.get((first + (i < kinds ? i : random.nextInt(kinds))) % this.blocks.size());
                chunk.getBlock(i & 15, -48 + section * 16 + (i >> 8), i >> 4 & 15).setBlockData(data, false);
            }
        }
        for (int i = 0; i < 27 * 8; i++) { // Diamonds inside of stone, one above and one below zero. Nothing may tell where they are
            int x = i % 6, y = i / 36, z = i / 6 % 6;
            boolean ore = x % 5 != 0 && z % 5 != 0 && y % 5 != 0;
            chunk.getBlock(5 + x, 20 + y, 5 + z).setType(ore ? Material.DIAMOND_ORE : Material.STONE, false);
            chunk.getBlock(5 + x, -30 + y, 5 + z).setType(ore ? Material.DIAMOND_ORE : Material.STONE, false);
        }
        for (int i = 0; i < 4; i++) {
            Block chest = chunk.getBlock(1 + i * 4, 120, 2), sign = chunk.getBlock(1 + i * 4, 120, 6);
            chest.setType(i % 2 == 0 ? Material.CHEST : Material.TRAPPED_CHEST, false);
            Chest state = (Chest) chest.getState();
            state.setCustomName("Chest " + number + "/" + i);
            state.update();
            ((Chest) chest.getState()).getBlockInventory().addItem(new ItemStack(Material.DIAMOND, i + 1));
            sign.setType(Material.OAK_SIGN, false);
            Sign text = (Sign) sign.getState();
            for (int line = 0; line < 4; line++) text.getSide(Side.FRONT).setLine(line, "Line " + line + " of " + number + "/" + i);
            text.update();
        }
    }

    /** Every place changes only once, so a change that is lost or comes too early stays wrong. */
    private void churn(Chunk chunk, int number, int tick) {
        for (int i = 0; i < 6; i++) {
            int place = (tick * 6 + i) * 1021 & 4095; // Each of the 4096 once
            int height = 64 + number % 3 * 16; // The same section, as several changes at once are sent together
            chunk.getBlock(place & 15, height + (place >> 8), place >> 4 & 15).setBlockData(this.blocks.get((tick * 7 + i + number) % this.blocks.size()), false);
        }
        int place = tick * 1021 & 4095;
        chunk.getBlock(place & 15, 32 + (place >> 8), place >> 4 & 15).setType(tick % 2 == 0 ? Material.STONE : Material.GLASS, false);
    }

    /** Looks at every packet of this player and changes nothing, as plugins like ProtocolLib and PacketEvents do. */
    private static void hook(Player player) {
        try {
            Object handle = player.getClass().getMethod("getHandle").invoke(player);
            Object listener = handle.getClass().getField("connection").get(handle);
            Object connection = listener.getClass().getField("connection").get(listener);
            Channel channel = (Channel) connection.getClass().getField("channel").get(connection);
            channel.eventLoop().execute(() -> channel.pipeline().addBefore("packet_handler", "chunk_hook", new ChannelDuplexHandler()));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Class<?> server(String name) throws ClassNotFoundException {
        return Class.forName(name, true, Bukkit.getServer().getClass().getClassLoader());
    }

    private static int id(BlockData data) {
        try {
            Object state = data.getClass().getMethod("getState").invoke(data);
            return (Integer) server("net.minecraft.world.level.block.Block").getMethod("getId", server("net.minecraft.world.level.block.state.BlockState")).invoke(null, state);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** All sections, written by the game itself into a buffer of exactly the size that it calculates. */
    private static byte[] truth(Chunk chunk) throws ReflectiveOperationException {
        Object world = chunk.getWorld().getClass().getMethod("getHandle").invoke(chunk.getWorld());
        Object handle = world.getClass().getMethod("getChunk", int.class, int.class).invoke(world, chunk.getX(), chunk.getZ());
        int size = 0;
        for (Object section : (Object[]) handle.getClass().getMethod("getSections").invoke(handle)) {
            size += (Integer) section.getClass().getMethod("getSerializedSize").invoke(section);
        }
        byte[] bytes = new byte[size];
        ByteBuf buffer = Unpooled.wrappedBuffer(bytes).writerIndex(0);
        Class<?> friendly = server("net.minecraft.network.FriendlyByteBuf");
        server("net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData").getMethod("extractChunkData", friendly, handle.getClass())
            .invoke(null, friendly.getConstructor(ByteBuf.class).newInstance(buffer), handle);
        return bytes;
    }

    /** How many packets the server keeps compressed because several players got them. */
    private static long repeated() {
        try {
            Field field = server("io.papermc.paper.sugarcane.WorkerCompression").getDeclaredField("REPEATED");
            field.setAccessible(true);
            return ((com.google.common.cache.Cache<?, ?>) field.get(null)).size();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}

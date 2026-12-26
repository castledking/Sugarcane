package lab;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;
import java.util.stream.Collectors;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.lighting.LayerLightEventListener;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.FluidLevelChangeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** The server's side of the check with a real client: places to look at, trips to them, and what is really there. */
public final class ClientProbe extends JavaPlugin implements Listener {
    private static final int LAYERS = 80;
    /** Blocks that let light through, make light, block a part of it or all of it. None of them changes on its own. */
    private final BlockData[] blocks = java.util.stream.Stream.of("air", "air", "air", "air", "stone", "glass", "tinted_glass", "oak_leaves[persistent=true]", "glowstone",
        "sea_lantern", "redstone_lamp[lit=true]", "oak_slab[type=bottom]", "oak_slab[type=top]", "stone_stairs[facing=east]", "soul_torch", "white_wool", "shroomlight",
        "iron_bars", "end_rod", "cobweb", "packed_ice", "deepslate", "oak_fence").map(name -> Bukkit.createBlockData("minecraft:" + name)).toArray(BlockData[]::new);

    @Override
    public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        event.getPlayer().setGameMode(GameMode.CREATIVE);
        event.getPlayer().setAllowFlight(true);
        event.getPlayer().setFlying(true);
        event.getPlayer().getInventory().setItemInMainHand(new ItemStack(Material.GLOWSTONE, 64));
    }

    /** Water and lava stand still. A chunk that leaves while light in it changes has the new block and the old light, on every server. */
    @EventHandler
    public void onFlow(BlockFromToEvent event) {
        event.setCancelled(true);
    }

    @EventHandler
    public void onLevel(FluidLevelChangeEvent event) {
        event.setCancelled(true);
    }

    @EventHandler
    public void onBreak(BlockBreakEvent event) {
        say("broke " + event.getBlock().getX() + " " + event.getBlock().getY() + " " + event.getBlock().getZ());
    }

    @EventHandler
    public void onPlace(BlockPlaceEvent event) {
        say("placed " + event.getBlock().getX() + " " + event.getBlock().getY() + " " + event.getBlock().getZ());
    }

    private static void say(String text) {
        System.out.println("PROBE " + text);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        switch (args[0]) {
            // fill <world> <chunk x> <chunk z>: rooms full of odd blocks in the nine chunks around it
            // churn <world> <chunk x> <chunk z> <ticks>: six changes per tick in each of them
            case "fill", "churn" -> {
                boolean fill = args[0].equals("fill");
                World world = world(args[1]);
                int ticks = fill ? 1 : Integer.parseInt(args[4]);
                for (int i = 0; i < 9; i++) {
                    int x = Integer.parseInt(args[2]) - 1 + i % 3, z = Integer.parseInt(args[3]) - 1 + i / 3, number = i;
                    world.getChunkAtAsync(x, z).thenAccept(chunk -> {
                        chunk.addPluginChunkTicket(this);
                        Random random = new Random(number * 31L + x);
                        int[] tick = {0};
                        Bukkit.getRegionScheduler().runAtFixedRate(this, world, x, z, task -> {
                            for (int j = 0; j < (fill ? 256 * LAYERS : 6); j++) {
                                int at = fill ? j : random.nextInt(256 * LAYERS);
                                BlockData data = this.blocks[random.nextInt(this.blocks.length)];
                                if (fill && (at >> 8) % 16 > 9) data = this.blocks[0]; // room for the changes
                                world.getBlockAt((x << 4) + (at & 15), bottom(world) + (at >> 8), (z << 4) + (at >> 4 & 15)).setBlockData(data, false);
                            }
                            if (++tick[0] < ticks) return;
                            task.cancel();
                            say(args[0] + "ed " + number);
                        }, 1, 1);
                    });
                }
            }
            case "load" -> { // load <world> <chunk x> <chunk z> <around x> <around z>: until the server stops
                World world = world(args[1]);
                int middleX = Integer.parseInt(args[2]), middleZ = Integer.parseInt(args[3]), aroundX = Integer.parseInt(args[4]), aroundZ = Integer.parseInt(args[5]);
                java.util.List<java.util.concurrent.CompletableFuture<?>> chunks = new java.util.ArrayList<>();
                for (int x = middleX - aroundX; x <= middleX + aroundX; x++) {
                    for (int z = middleZ - aroundZ; z <= middleZ + aroundZ; z++) {
                        chunks.add(world.getChunkAtAsync(x, z).thenAccept(chunk -> chunk.addPluginChunkTicket(this)));
                    }
                }
                java.util.concurrent.CompletableFuture.allOf(chunks.toArray(new java.util.concurrent.CompletableFuture<?>[0])).thenRun(() -> say("loaded " + chunks.size()));
            }
            case "busy" -> { // busy <seconds>: the server's worker threads always have 60 ms of something else to do first
                long end = System.nanoTime() + Long.parseLong(args[1]) * 1_000_000_000L;
                java.util.concurrent.Executor workers = net.minecraft.util.Util.backgroundExecutor();
                for (int i = 0; i < 16; i++) {
                    workers.execute(new Runnable() {
                        @Override
                        public void run() {
                            java.util.concurrent.locks.LockSupport.parkNanos(60_000_000L);
                            if (System.nanoTime() < end) workers.execute(this);
                        }
                    });
                }
                say("busy");
            }
            case "set" -> { // set <world> <x> <y> <z> <block>
                World world = world(args[1]);
                int x = Integer.parseInt(args[2]), y = Integer.parseInt(args[3]), z = Integer.parseInt(args[4]);
                world.getChunkAtAsync(x >> 4, z >> 4).thenAccept(chunk -> Bukkit.getRegionScheduler().execute(this, world, x >> 4, z >> 4, () -> {
                    world.getBlockAt(x, y, z).setBlockData(Bukkit.createBlockData("minecraft:" + args[5]), false);
                    say("set " + args[5]);
                }));
            }
            case "go" -> { // go <player> <world> <x> <y> <z>
                Player player = Bukkit.getPlayerExact(args[1]);
                Location to = new Location(world(args[2]), Double.parseDouble(args[3]), Double.parseDouble(args[4]), Double.parseDouble(args[5]), 0, 25);
                player.getScheduler().run(this, task -> player.teleportAsync(to).thenAccept(done -> say("went " + args[1] + " " + done)), null);
            }
            case "sent" -> { // sent <player>: every chunk that the server thinks this player has
                Player player = Bukkit.getPlayerExact(args[1]);
                player.getScheduler().run(this, task -> say("sent " + args[1] + " {\"world\":\"" + player.getWorld().getKey() + "\",\"chunks\":["
                    + player.getSentChunkKeys().stream().map(String::valueOf).collect(Collectors.joining(",")) + "]}"), null);
            }
            case "truth" -> { // truth <file> <player> <radius>
                Player player = Bukkit.getPlayerExact(args[2]);
                player.getScheduler().run(this, task -> {
                    try {
                        say("truth " + args[1] + " " + dump(Path.of(args[1]), player, Integer.parseInt(args[3])));
                    } catch (IOException e) {
                        throw new IllegalStateException(e);
                    }
                }, null);
            }
            default -> throw new IllegalArgumentException(args[0]);
        }
        return true;
    }

    private static int bottom(World world) {
        return world.getEnvironment() == World.Environment.NORMAL ? 100 : 32;
    }

    private static World world(String name) {
        return Bukkit.getWorld(org.bukkit.NamespacedKey.minecraft(name));
    }

    /** The same format as in ClientAgent. */
    private static int dump(Path file, Player player, int radius) throws IOException {
        ServerLevel level = ((CraftWorld) player.getWorld()).getHandle();
        int middleX = player.getLocation().getBlockX() >> 4, middleZ = player.getLocation().getBlockZ() >> 4, chunks = 0;
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(file), 1 << 16))) {
            for (int x = middleX - radius; x <= middleX + radius; x++) {
                for (int z = middleZ - radius; z <= middleZ + radius; z++) {
                    LevelChunk chunk = level.getChunkIfLoaded(x, z);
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

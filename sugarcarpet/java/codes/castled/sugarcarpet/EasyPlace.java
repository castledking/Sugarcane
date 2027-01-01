package codes.castled.sugarcarpet;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.Direction;
import net.minecraft.network.HandlerNames;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.piston.PistonHeadBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.BlockHitResult;
import org.bukkit.block.Block;
import org.bukkit.craftbukkit.block.CraftBlock;
import org.bukkit.craftbukkit.block.data.CraftBlockData;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;

/** Opt-in Carpet v2 / Servux v3 orientation. The server still handles the actual placement. */
final class EasyPlace implements Listener {
    private static final String HANDLER = "sugarcarpet_placement";
    private final Map<UUID, Input> inputs = new ConcurrentHashMap<>();

    void select(Player player, String mode) {
        if (!mode.equals("off") && !mode.equals("v2") && !mode.equals("v3")) {
            throw new IllegalArgumentException("Use /easyplace v2, /easyplace v3 or /easyplace off.");
        }
        remove(player);
        if (!mode.equals("off")) {
            Channel channel = WorldData.handle(player).connection.connection.channel;
            Input input = new Input(channel, mode.equals("v3"));
            channel.pipeline().addBefore(HandlerNames.PACKET_HANDLER, HANDLER, input);
            inputs.put(player.getUniqueId(), input);
        }
        player.sendMessage("Easy Place " + mode + " for this connection.");
    }

    void close() {
        inputs.values().forEach(Input::detach);
        inputs.clear();
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) { remove(event.getPlayer()); }

    private void remove(Player player) {
        Input old = inputs.remove(player.getUniqueId());
        if (old != null) old.detach();
    }

    private record Click(BlockHitResult hit, boolean offhand, int bits, long time) {}

    private static final class Input extends ChannelInboundHandlerAdapter {
        private final Channel channel;
        private final boolean v3;
        private final ArrayDeque<Click> clicks = new ArrayDeque<>();
        private Click placing;

        private Input(Channel channel, boolean v3) {
            this.channel = channel;
            this.v3 = v3;
        }

        void detach() {
            if (channel.pipeline().context(this) != null) channel.pipeline().remove(this);
        }

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object packet) throws Exception {
            if (packet instanceof ServerboundUseItemOnPacket use) {
                var hit = use.hitResult();
                var location = hit.getLocation();
                double x = location.x - hit.getBlockPos().getX();
                int bits = -1;
                // Only strip a finite protocol prefix. The original target, face,
                // Y/Z offsets, reach, hand, sequence and timestamp are preserved.
                if (x >= 2 && x < 4098 && ((int) x & 1) == 0) {
                    bits = (int) x - 2;
                    var normalized = location.subtract((int) x, 0, 0);
                    hit = new BlockHitResult(normalized, hit.getDirection(), hit.getBlockPos(), hit.isInside(), hit.isWorldBorderHit());
                    packet = new ServerboundUseItemOnPacket(use.hand(), hit, use.sequence(), use.timestamp());
                }
                synchronized (clicks) {
                    if (clicks.size() == 16) clicks.removeFirst();
                    clicks.addLast(new Click(hit, use.hand() == net.minecraft.world.InteractionHand.OFF_HAND, bits, System.nanoTime()));
                }
            }
            ctx.fireChannelRead(packet);
        }

        Click take(PlayerInteractEvent event) {
            var point = event.getInteractionPoint();
            if (point == null) return null;
            synchronized (clicks) {
                while (!clicks.isEmpty()) {
                    Click click = clicks.removeFirst();
                    var hit = click.hit();
                    if (System.nanoTime() - click.time() > 500_000_000L
                        || click.offhand() != (event.getHand() == EquipmentSlot.OFF_HAND)
                        || !hit.getBlockPos().equals(((CraftBlock) event.getClickedBlock()).getPosition())
                        || hit.getLocation().distanceToSqr(point.getX(), point.getY(), point.getZ()) > 1e-10) continue;
                    return click.bits() >= 0 ? click : null;
                }
            }
            return null;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void click(PlayerInteractEvent event) {
        Input input = inputs.get(event.getPlayer().getUniqueId());
        if (input == null || event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        input.placing = input.take(event);
        if (event.useItemInHand() == org.bukkit.event.Event.Result.DENY) input.placing = null;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void place(BlockPlaceEvent event) {
        Player player = event.getPlayer();
        Input input = inputs.get(player.getUniqueId());
        if (input == null) return;
        Click click = input.placing;
        input.placing = null;
        if (click == null || !event.canBuild() || event instanceof BlockMultiPlaceEvent
            || !player.hasPermission("sugarcarpet.easyplace") || System.nanoTime() - click.time() > 500_000_000L
            || click.offhand() != (event.getHand() == EquipmentSlot.OFF_HAND)) return;
        Block block = event.getBlockPlaced();
        var pos = ((CraftBlock) block).getPosition();
        var hit = click.hit();
        if (!pos.equals(hit.getBlockPos()) && !pos.equals(hit.getBlockPos().relative(hit.getDirection()))) return;
        BlockState original = ((CraftBlockData) block.getBlockData()).getState();
        BlockState desired = orient(original, click.bits(), input.v3);
        if (desired == original) return;
        var level = WorldData.handle(player).level();
        if (!desired.canSurvive(level, pos) || !level.isUnobstructed(desired, pos, net.minecraft.world.phys.shapes.CollisionContext.empty())) {
            event.setCancelled(true);
            return;
        }
        block.setBlockData(CraftBlockData.createData(desired), false);
    }

    static BlockState orient(BlockState state, int bits, boolean v3) {
        var block = state.getBlock();
        if (block instanceof DoorBlock || block instanceof BedBlock || block instanceof ChestBlock
            || block instanceof BaseRailBlock || block instanceof PistonHeadBlock || state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)) {
            return state;
        }
        var facing = facing(state);
        int value = bits >>> 1;
        if (facing != null) {
            int id = value & 7;
            if (id == 7) return state;
            Direction requested = id == 6 ? state.getValue(facing).getOpposite() : Direction.from3DDataValue(id);
            if (!facing.getPossibleValues().contains(requested)) return state;
            state = state.setValue(facing, requested);
            value >>>= 3;
        } else if (state.hasProperty(BlockStateProperties.AXIS) && (value & 3) < 3) {
            return state.setValue(BlockStateProperties.AXIS, Direction.Axis.values()[value & 3]);
        }
        if (!v3) value = bits >>> 5;
        if (state.hasProperty(BlockStateProperties.DELAY)) {
            int delay = v3 ? (value & 3) + 1 : value;
            if (delay >= 1 && delay <= 4) state = state.setValue(BlockStateProperties.DELAY, delay);
        } else if (state.hasProperty(BlockStateProperties.SLAB_TYPE) && state.getValue(BlockStateProperties.SLAB_TYPE) != SlabType.DOUBLE) {
            if (v3 && (value & 3) > 1) return state;
            boolean top = v3 ? (value & 1) == 0 : value > 0;
            state = state.setValue(BlockStateProperties.SLAB_TYPE, top ? SlabType.TOP : SlabType.BOTTOM);
        } else if (state.hasProperty(BlockStateProperties.HALF)) {
            boolean top = v3 ? (value & 1) == 0 : value > 0;
            state = state.setValue(BlockStateProperties.HALF, top ? net.minecraft.world.level.block.state.properties.Half.TOP
                : net.minecraft.world.level.block.state.properties.Half.BOTTOM);
        }
        return state;
    }

    private static EnumProperty<Direction> facing(BlockState state) {
        if (state.hasProperty(BlockStateProperties.FACING)) return BlockStateProperties.FACING;
        if (state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) return BlockStateProperties.HORIZONTAL_FACING;
        if (state.hasProperty(BlockStateProperties.FACING_HOPPER)) return BlockStateProperties.FACING_HOPPER;
        return null;
    }
}

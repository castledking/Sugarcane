package codes.castled.sugarcarpet;

import com.mojang.authlib.GameProfile;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.embedded.EmbeddedChannel;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/** Stationary farm helpers. World players only, with no login, saved identity or network socket. */
final class Bots implements Listener {
    private final SugarCarpet plugin;
    private final Map<String, Worker> active = new ConcurrentHashMap<>();
    private volatile boolean closing;

    Bots(SugarCarpet plugin) {
        this.plugin = plugin;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        for (Worker worker : active.values()) {
            WorldData.handle(event.getPlayer()).connection.send(worker.profile);
        }
    }

    void close() {
        closing = true;
        // Canvas has already stopped region workers by the time plugins are disabled
        // during server shutdown. World teardown owns removal at that point.
        if (Bukkit.isStopping()) {
            for (Worker worker : active.values()) worker.releaseChannel();
            active.clear();
            return;
        }
        for (Worker worker : active.values()) {
            if (Bukkit.isOwnedByCurrentRegion(worker.getBukkitEntity())) worker.retire();
        }
    }

    boolean command(CommandSender sender, String[] args) {
        if (args.length == 1 && args[0].equals("list")) {
            sender.sendMessage(active.isEmpty() ? "No farm helpers." : "Farm helpers " + String.join(", ", active.keySet()));
            return true;
        }
        if (args.length < 2 || !args[0].matches("[a-zA-Z0-9_]{1,12}")) return false;
        String name = args[0].toLowerCase(Locale.ROOT);
        if (args[1].equals("spawn")) {
            if (!(sender instanceof Player player)) throw new IllegalArgumentException("Stand where you want the helper.");
            spawn(player, name);
            return true;
        }
        Worker worker = active.get(name);
        if (worker == null) throw new IllegalArgumentException("Unknown farm helper.");
        String action = args[1];
        int delay = 0;
        if (action.equals("attack") || action.equals("use")) {
            if (args.length == 3 && args[2].equals("continuous")) delay = 1;
            else if (args.length == 4 && args[2].equals("interval")) {
                delay = Integer.parseInt(args[3]);
                if (delay < 1 || delay > 72000) throw new IllegalArgumentException("Choose 1 to 72000 ticks.");
            } else if (args.length > 2 && !(args.length == 3 && args[2].equals("once"))) return false;
        } else if (!(action.equals("kill") || action.equals("stop") || action.equals("look"))) return false;
        if (action.equals("look") && args.length != 4) return false;
        float yaw = action.equals("look") ? Float.parseFloat(args[2]) : 0;
        float pitch = action.equals("look") ? Float.parseFloat(args[3]) : 0;
        if (!Float.isFinite(yaw) || !Float.isFinite(pitch) || Math.abs(pitch) > 90) return false;
        int period = delay;
        worker.getBukkitEntity().getScheduler().run(plugin, task -> {
            if (active.get(name) != worker) return;
            switch (action) {
                case "kill" -> worker.retire();
                case "stop" -> worker.action = null;
                case "look" -> {
                    worker.setYRot(yaw);
                    worker.setYHeadRot(yaw);
                    worker.setXRot(pitch);
                }
                default -> {
                    worker.action = action;
                    worker.cooldown = 0;
                    worker.period = period;
                }
            }
        }, null);
        sender.sendMessage("Scheduled " + action + " for " + name + ".");
        return true;
    }

    private synchronized void spawn(Player owner, String name) {
        if (active.size() >= 8 || active.containsKey(name) || Bukkit.getPlayerExact("SC_" + name) != null) {
            throw new IllegalArgumentException("Name in use or eight helpers already active.");
        }
        var player = WorldData.handle(owner);
        Worker worker = new Worker(player, name);
        active.put(name, worker);
        try {
            broadcast(worker.profile);
            player.level().addNewPlayer(worker);
            if (!worker.valid) throw new IllegalArgumentException("Could not place a helper here.");
        } catch (RuntimeException failure) {
            worker.retire();
            throw failure;
        }
        owner.sendMessage("Spawned SC_" + name + ".");
    }

    private void broadcast(Packet<?> packet) {
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            // Packet is immutable. Send via the viewer's owner if it lives in another region.
            if (Bukkit.isOwnedByCurrentRegion(viewer)) WorldData.handle(viewer).connection.send(packet);
            else if (!closing) viewer.getScheduler().run(plugin, task -> WorldData.handle(viewer).connection.send(packet), null);
        }
    }

    private final class Worker extends ServerPlayer {
        final String key;
        final ClientboundPlayerInfoUpdatePacket profile;
        String action;
        int period, cooldown;

        Worker(ServerPlayer owner, String key) {
            super(owner.level().getServer(), owner.level(), new GameProfile(UUID.randomUUID(), "SC_" + key), ClientInformation.createDefault());
            this.key = key;
            snapTo(owner.position(), owner.getYRot(), owner.getXRot());
            setYHeadRot(owner.getYRot());
            connection = new ServerGamePacketListenerImpl(level().getServer(), new LocalConnection(), this,
                CommonListenerCookie.createInitial(getGameProfile(), false)) {
                @Override public boolean hasClientLoaded() { return true; }
                @Override public void tickClientLoadTimeout() {}
            };
            setGameMode(GameType.SURVIVAL);
            getBukkitEntity().setCanPickupItems(false);
            profile = ClientboundPlayerInfoUpdatePacket.createPlayerInitializing(List.of(this));
        }

        @Override public boolean canUsePortal(boolean ignorePassenger) { return false; }

        @Override public void tick() {
            if (closing || !isAlive() || !connection.connection.isConnected()) {
                retire();
                return;
            }
            super.tick();
            doTick();
            if (action == null || --cooldown > 0) return;
            if (action.equals("attack")) attackMob();
            else useBlock();
            cooldown = period;
            if (period == 0) action = null;
        }

        private void attackMob() {
            var eye = getEyePosition();
            var end = eye.add(getLookAngle().scale(3));
            double closest = pick(3, 1, false).getLocation().distanceToSqr(eye);
            Entity target = null;
            for (Entity entity : level().getEntities(this, getBoundingBox().inflate(3), e -> e instanceof Mob)) {
                if (!Bukkit.isOwnedByCurrentRegion(entity.getBukkitEntity()) || !entity.isAlive()) continue;
                var hit = entity.getBoundingBox().clip(eye, end);
                if (hit.isPresent() && hit.get().distanceToSqr(eye) < closest) {
                    closest = hit.get().distanceToSqr(eye);
                    target = entity;
                }
            }
            if (target != null) attack(target);
            swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT, false);
        }

        private void useBlock() {
            if (pick(4.5, 1, false) instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK) {
                var pos = hit.getBlockPos();
                if (!Bukkit.isOwnedByCurrentRegion(level().getWorld(), pos.getX() >> 4, pos.getZ() >> 4)) return;
                gameMode.useItemOn(this, level(), getMainHandItem(), InteractionHand.MAIN_HAND, hit);
                if (containerMenu != inventoryMenu) closeContainer();
                swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT, false);
            }
        }

        void retire() {
            if (!active.remove(key, this)) return;
            if (valid) level().removePlayerImmediately(this, Entity.RemovalReason.DISCARDED);
            getAdvancements().clearTriggers();
            getTextFilter().leave();
            releaseChannel();
            broadcast(new ClientboundPlayerInfoRemovePacket(List.of(getUUID())));
        }

        void releaseChannel() {
            ((EmbeddedChannel) connection.connection.channel).finishAndReleaseAll();
        }
    }

    private static final class LocalConnection extends Connection {
        LocalConnection() {
            super(PacketFlow.SERVERBOUND);
            channel = new EmbeddedChannel();
            address = new InetSocketAddress("127.0.0.1", 0);
        }

        @Override public void send(Packet<?> packet, ChannelFutureListener listener, boolean flush) {}
        @Override public void flushChannel() {}
    }
}

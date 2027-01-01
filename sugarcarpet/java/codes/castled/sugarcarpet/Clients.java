package codes.castled.sugarcarpet;

import static codes.castled.sugarcarpet.protocol.Wire.*;

import codes.castled.sugarcarpet.core.Rules;
import codes.castled.sugarcarpet.protocol.Wire;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.DiscardedPayload;
import net.minecraft.resources.Identifier;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.messaging.PluginMessageListener;

final class Clients implements Listener, PluginMessageListener {
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();
    private final SugarCarpet plugin;
    private final Rules rules;
    private final int radius;
    private final Set<String> channels = new HashSet<>();

    Clients(SugarCarpet plugin, Rules rules) {
        this.plugin = plugin;
        this.rules = rules;
        radius = Math.clamp(plugin.getConfig().getInt("structure-radius", 5), 0, 8);
        var messenger = Bukkit.getMessenger();
        for (String channel : List.of(CARPET, HUD, STRUCTURES, ENTITIES, TWEAKS, LITEMATICS)) {
            if (Wire.version(channel) == 2 && !channel.equals(CARPET) && !plugin.getConfig().getBoolean("allow-nbt")) continue;
            if (!messenger.getIncomingChannelRegistrations(channel).isEmpty()) {
                plugin.getLogger().warning("Leaving " + channel + " to its existing provider");
                continue;
            }
            messenger.registerIncomingPluginChannel(plugin, channel, this);
            channels.add(channel);
        }
        Bukkit.getPluginManager().registerEvents(this, plugin);
        Bukkit.getOnlinePlayers().forEach(p -> p.getScheduler().run(plugin, task -> connect(p), null));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void join(PlayerJoinEvent event) {
        connect(event.getPlayer());
    }

    private void connect(Player player) {
        Session session = new Session(player);
        sessions.put(player.getUniqueId(), session);
        if (channels.contains(CARPET)) session.send(CARPET, hello());
    }

    @EventHandler
    public void leave(PlayerQuitEvent event) {
        Session session = session(event.getPlayer());
        if (session != null) sessions.remove(event.getPlayer().getUniqueId(), session);
    }

    @EventHandler
    public void changeWorld(PlayerChangedWorldEvent event) {
        Session session = session(event.getPlayer());
        if (session != null) session.seconds = 0;
    }

    Session session(Player player) {
        Session session = sessions.get(player.getUniqueId());
        return session != null && session.player == player ? session : null;
    }

    void refreshRules() {
        for (Session s : sessions.values()) {
            if (!s.carpet) continue;
            s.player.getScheduler().run(plugin, task -> {
                if (session(s.player) == s && s.carpet) s.send(CARPET, Wire.rules(rules.values()));
            }, null);
        }
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] payload) {
        Session session = session(player);
        if (session == null || !session.allowRequest()) return;
        Wire.Request request = Wire.decode(channel, payload);
        if (request == null) return;
        if (Bukkit.isOwnedByCurrentRegion(player)) session.accept(channel, request);
        else player.getScheduler().run(plugin, task -> {
            if (session(player) == session) session.accept(channel, request);
        }, null);
    }

    // Mutable state below belongs to the player. The only cross-region reads are
    // the volatile handshake flag and the synchronized request budget.
    final class Session {
        private final Player player;
        private volatile boolean carpet;
        private boolean hud, structures, tps, caps, logTps, logCaps;
        private final Set<String> nbt = new HashSet<>();
        private long reset, nextStructures;
        private int remaining, seconds;
        private ScheduledTask ticker;

        Session(Player player) { this.player = player; }
        boolean carpet() { return carpet; }

        synchronized boolean allowRequest() {
            long now = System.nanoTime();
            if (now - reset >= 0) {
                reset = now + 1_000_000_000L;
                remaining = 40;
            }
            return remaining-- > 0;
        }

        void send(String channel, byte[] payload) {
            if (payload == null) return;
            // Carpet listens without advertising its channel to Bukkit.
            var packet = new DiscardedPayload(Identifier.parse(channel), payload);
            WorldData.handle(player).connection.send(new ClientboundCustomPayloadPacket(packet));
        }

        void accept(String channel, Request request) {
            CompoundTag body = request.data();
            int type = request.type();
            if (channel.equals(CARPET)) {
                if (!carpet && body.getString("420").filter(s -> !s.isBlank() && s.length() <= 64).isPresent()) {
                    carpet = true;
                    send(CARPET, Wire.rules(rules.values()));
                }
                return;
            }
            if (channel.equals(HUD)) {
                if (type == 9) {
                    hud = tps = caps = false;
                    return;
                }
                if (!player.hasPermission("sugarcarpet.hud") || !matching(channel, body)) return;
                if (type == 2) {
                    hud = true;
                    CompoundTag tag = WorldData.spawn();
                    CompoundTag loggers = new CompoundTag();
                    loggers.putBoolean("tps", true);
                    loggers.putBoolean("mob_caps", true);
                    tag.put("Loggers", loggers);
                    send(channel, metadata(channel, tag));
                    send(channel, data(5, WorldData.weather(player.getWorld())));
                    schedule();
                } else if (hud && type == 4) {
                    send(channel, data(3, WorldData.spawn()));
                } else if (hud && type == 8) {
                    tps = body.getBooleanOr("TPS", false);
                    caps = body.getBooleanOr("MOB_CAPS", false);
                }
            } else if (channel.equals(STRUCTURES)) {
                if (type == 4) {
                    structures = false;
                } else if (matching(channel, body) && player.hasPermission("sugarcarpet.structures")) {
                    structures = true;
                    CompoundTag tag = new CompoundTag();
                    tag.putInt("timeout", 600);
                    send(channel, metadata(channel, tag));
                    sendStructures();
                    schedule();
                }
            } else if (player.hasPermission("sugarcarpet.nbt")) {
                if (type == 2 && matching(channel, body)) {
                    nbt.add(channel);
                    send(channel, metadata(channel, new CompoundTag()));
                } else if (nbt.contains(channel) && (type == 3 || type == 4)) {
                    CompoundTag tag = WorldData.inspect(player, request.block(), request.entity());
                    if (tag != null) send(channel, data(type + 2, tag, request));
                }
            }
        }

        private boolean matching(String channel, CompoundTag tag) {
            return tag != null && tag.getIntOr("version", -1) == Wire.version(channel);
        }

        private void sendStructures() {
            long now = System.nanoTime();
            if (now - nextStructures < 0) return;
            nextStructures = now + 1_000_000_000L;
            send(STRUCTURES, data(2, WorldData.structures(player, radius)));
        }

        private void schedule() {
            if (ticker == null) ticker = player.getScheduler().runAtFixedRate(plugin, this::tick, null, 1, 20);
        }

        String toggle(String logger) {
            switch (logger) {
                case "tps" -> logTps = !logTps;
                case "mobcaps" -> logCaps = !logCaps;
                case "clear" -> logTps = logCaps = false;
                default -> { return "Use /log tps, /log mobcaps or /log clear."; }
            }
            if (logTps || logCaps) schedule();
            return "TPS " + (logTps ? "on" : "off") + ", mobcaps " + (logCaps ? "on" : "off");
        }

        private void tick(ScheduledTask task) {
            if (session(player) != this) {
                task.cancel();
                return;
            }
            if ((hud || logTps || logCaps) && !player.hasPermission("sugarcarpet.hud")) {
                hud = tps = caps = logTps = logCaps = false;
            }
            if (structures && !player.hasPermission("sugarcarpet.structures")) structures = false;
            if (!hud && !structures && !logTps && !logCaps) {
                task.cancel();
                ticker = null;
                return;
            }
            if (structures && seconds % 5 == 0) sendStructures();
            if (hud && seconds % 10 == 0) send(HUD, data(5, WorldData.weather(player.getWorld())));
            ++seconds;
            var timing = tps || logTps ? WorldData.timing() : null;
            var mobs = caps || logCaps ? WorldData.caps(player) : null;
            if (hud && (tps || caps)) {
                CompoundTag tag = new CompoundTag();
                if (tps) tag.put("tps", timing.tag(WorldData.handle(player).level()));
                if (caps) tag.put("mob_caps", mobs.tag());
                send(HUD, data(7, tag));
            }
            if (logTps || logCaps) {
                String message = (logTps ? timing.summary() : "") + (logTps && logCaps ? "  |  " : "") + (logCaps ? mobs.summary() : "");
                player.sendActionBar(Component.text(message, NamedTextColor.GREEN));
            }
        }
    }
}

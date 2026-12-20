package lab;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientChatCommandUnsigned;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

public final class PacketProbe extends JavaPlugin {
    private final ConcurrentMap<String, Integer> received = new ConcurrentHashMap<>();
    private final AtomicInteger count = new AtomicInteger();
    private final PacketListenerAbstract listener = new PacketListenerAbstract() {
        @Override public void onPacketReceive(PacketReceiveEvent event) {
            if (event.getPacketType() != PacketType.Play.Client.CHAT_COMMAND_UNSIGNED) return;
            var command = new WrapperPlayClientChatCommandUnsigned(event).getCommand();
            if (!command.startsWith("wireprobe ")) return;
            String key = event.getUser().getName() + " " + command;
            int protocol = event.getUser().getClientVersion().getProtocolVersion();
            if (received.putIfAbsent(key, protocol) != null) throw new IllegalStateException("Duplicate packet");
            count.incrementAndGet();
        }
    };

    @Override public void onEnable() {
        PacketEvents.getAPI().getEventManager().registerListener(listener);
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player p) || args.length != 1 || !Bukkit.isOwnedByCurrentRegion(p)) return false;
        Integer client = received.remove(p.getName() + " wireprobe " + args[0]);
        if (client == null) throw new IllegalStateException("Owner command without corresponding packet");
        int server = PacketEvents.getAPI().getServerManager().getVersion().getProtocolVersion();
        String message = "SCWIRE " + p.getName() + " " + args[0] + " " + client + " " + server;
        getLogger().info(message);
        p.sendMessage(message);
        return true;
    }

    @Override public void onDisable() {
        PacketEvents.getAPI().getEventManager().unregisterListener(listener);
        if (!received.isEmpty() || count.get() != 4) throw new IllegalStateException("Missing or unconsumed packet");
        getLogger().info("MATCHED 4");
    }
}

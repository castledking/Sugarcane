package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.io.File;
import java.sql.SQLException;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Exact 2.9.3 common-module assembly. No other future or ownerless callback gets a scheduler. */
public final class HmcAdapter {
    static final String PIN = "84bf441b5a4d69fa2580e4ab86561148d24ab7a130546c0c1998d25c1729c215";
    private static final Set<PluginMeta> REVIEWED = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final Logger LOGGER = LoggerFactory.getLogger("SugarcaneLegacy");

    private HmcAdapter() {}

    static void review(PluginMeta meta, String pin) {
        if (PIN.equals(pin) && "HMCCosmetics".equals(meta.getName()) && "2.9.3".equals(meta.getVersion())
                && !meta.isFoliaSupported()) REVIEWED.add(meta);
    }

    static boolean reviewed(PluginMeta meta) {
        return REVIEWED.contains(meta);
    }

    public static byte[] adapt(PluginMeta meta, String path, byte[] bytes) {
        if (!path.startsWith(HmcClasses.ROOT) || !path.endsWith(".class") || !reviewed(meta)) return bytes;
        String name = path.substring(0, path.length() - 6);
        byte[] patched = HmcClasses.transform(name, bytes);
        if (name.equals(HmcClasses.LISTENER)) {
            LOGGER.info("Routing HMCCosmetics 2.9.3 joins to player owners. Off-owner packet overlays are unavailable.");
        }
        return patched;
    }

    private static LegacyCompat.Session session(Plugin plugin, UUID id, Object callback) {
        var session = LegacyCompat.playerSession(plugin, id);
        if (session.cosmetics == null || callback.getClass().getClassLoader() != plugin.getClass().getClassLoader()) {
            throw LegacyCompat.denied(session, "cosmetics", null, "unreviewed callback");
        }
        return session;
    }

    public static <T> CompletableFuture<T> read(Supplier<T> query, UUID id, Plugin plugin) {
        return session(plugin, id, query).cosmetics.read(id, query);
    }

    public static void failedRead(SQLException ex) {
        // The original catch returned a new empty profile. A subsequent quit could overwrite a valid row.
        throw new CompletionException(ex);
    }

    public static <T> CompletableFuture<Void> load(CompletableFuture<T> data, Consumer<T> initialize,
                                                   Player player, Plugin plugin) {
        UUID id = player.getUniqueId();
        var session = session(plugin, id, initialize);
        if (Bukkit.getPlayer(id) != player) {
            throw LegacyCompat.denied(session, "cosmetics join", null, "stale player instance");
        }
        var owner = new Owner.Following(player);
        return data.thenAccept(value -> {
            if (!session.live()) return;
            if (value == null) throw new IllegalStateException("Empty cosmetics load for " + id);
            // The plugin consumes this stage solely for exception reporting. The task owns initialization.
            LegacyCompat.submit(session, owner, (Runnable) () -> {
                if (player.isConnected() && Bukkit.getPlayer(id) == player) initialize.accept(value);
            }, 1, -1);
        }).whenComplete((ignored, failure) -> {
            if (failure != null && session.live()) LOGGER.error("Failed to initialize cosmetics for {}", id, failure);
        });
    }

    static void checkSettings(Plugin plugin) {
        var file = new File(plugin.getDataFolder(), "config.yml");
        if (!file.exists()) return; // The pinned embedded defaults are SQLite and Bukkit search.
        var config = YamlConfiguration.loadConfiguration(file);
        if (!"sqlite".equalsIgnoreCase(config.getString("database-settings.type"))
                || !"BUKKIT".equalsIgnoreCase(config.getString("cosmetic-settings.player-search-implmentation"))) {
            throw new UnsupportedOperationException("[SugarcaneLegacy] HMCCosmetics requires SQLite and Bukkit player search.");
        }
    }

    public static void checkSnapshot(Plugin plugin, UUID id) {
        LegacyCompat.cosmeticWriter(plugin, id);
    }

    public record Snapshot(UUID id, String value) {}

    public static void save(Plugin plugin, Snapshot row, Runnable write) {
        if (write.getClass().getClassLoader() != plugin.getClass().getClassLoader()) {
            throw new UnsupportedOperationException("[SugarcaneLegacy] Foreign cosmetics writer");
        }
        LegacyCompat.cosmeticWriter(plugin, row.id()).write(row.id(), write);
    }

    static boolean selfService(String[] args) {
        if (args.length == 0) return true;
        // The upstream parser can strip -s before interpreting positional targets.
        for (String arg : args) if (arg.equalsIgnoreCase("-s")) return false;
        return switch (args[0].toLowerCase(Locale.ROOT)) {
            case "help", "show", "hide", "toggle", "hiddenreasons" -> args.length == 1;
            case "apply", "unapply", "menu" -> args.length <= 2;
            default -> false;
        };
    }

    public static boolean allowCommand(CommandSender sender, String[] args) {
        if (selfService(args) && (!(sender instanceof Player p) || Bukkit.isOwnedByCurrentRegion(p))) return true;
        sender.sendMessage("[SugarcaneLegacy] HMCCosmetics supports self-service menus and cosmetics only. "
            + "Use /cosmetics on the player. Apply configuration changes at restart.");
        return false;
    }

    public static List<Player> ownedViewers(List<Player> viewers) {
        // The original method returns a fresh mutable list. Hibiscus sends through each viewer's connection.
        viewers.removeIf(player -> !Bukkit.isOwnedByCurrentRegion(player));
        return viewers;
    }
}

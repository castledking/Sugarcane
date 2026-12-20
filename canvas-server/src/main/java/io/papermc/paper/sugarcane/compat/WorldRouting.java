package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.block.BlockEvent;
import org.bukkit.event.entity.EntityEvent;
import org.bukkit.event.hanging.HangingEvent;
import org.bukkit.event.inventory.InventoryEvent;
import org.bukkit.event.player.PlayerEvent;
import org.bukkit.event.vehicle.VehicleEvent;
import org.bukkit.event.weather.WeatherEvent;
import org.bukkit.event.world.WorldEvent;
import org.bukkit.plugin.Plugin;

/**
 * Optional event and player command filter. A native plugin selected at discovery
 * supplies data only. No plugin callbacks, unregistration or waiting during dispatch.
 */
public final class WorldRouting {
    private static final AtomicReference<WorldRouting> ACTIVE = new AtomicReference<>();
    private static final StackWalker CALLER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    private final Plugin provider;
    private final Map<String, List<String>> rules;
    private final boolean blacklist;
    private final boolean denyAsync;
    private final boolean denyUnknown;

    WorldRouting(Plugin provider, Map<String, List<String>> patterns,
                 boolean blacklist, boolean denyAsync, boolean denyUnknown) {
        this.provider = provider;
        Map<String, List<String>> copy = new HashMap<>();
        patterns.forEach((name, values) -> {
            String key = name.toLowerCase(Locale.ROOT);
            if (key.isBlank() || key.equalsIgnoreCase(provider.getName()) || copy.containsKey(key)) {
                throw new IllegalArgumentException("Invalid, duplicate or self-targeted routing rule");
            }
            List<String> entries = values.stream().map(value -> value.toLowerCase(Locale.ROOT)).toList();
            for (String entry : entries) {
                int star = entry.indexOf('*');
                if (entry.isBlank() || star >= 0 && (star != entry.lastIndexOf('*') || star != 0 && star != entry.length() - 1)) {
                    throw new IllegalArgumentException("Expected a world name or one leading or trailing wildcard");
                }
            }
            if (entries.isEmpty()) throw new IllegalArgumentException("Empty world routing rule");
            copy.put(key, entries);
        });
        this.rules = Map.copyOf(copy);
        this.blacklist = blacklist;
        this.denyAsync = denyAsync;
        this.denyUnknown = denyUnknown;
    }

    static void open(Plugin plugin) {
        if (!ACTIVE.compareAndSet(null, new WorldRouting(plugin, Map.of(), true, false, false))) {
            throw new IllegalStateException("A world router is already active");
        }
    }

    static void close(Plugin plugin) {
        ACTIVE.updateAndGet(old -> old != null && old.provider == plugin ? null : old);
    }

    /**
     * Validate and detach the entire table before the provider commits its file.
     * A late writer cannot replace a newer snapshot or revive an old session.
     */
    public static Runnable prepare(Plugin provider, Map<String, List<String>> patterns,
                                   boolean blacklist, boolean denyAsync, boolean denyUnknown) {
        WorldRouting previous = ACTIVE.get();
        if (previous == null || previous.provider != provider || !provider.isEnabled()
                || CALLER.getCallerClass().getClassLoader() != provider.getClass().getClassLoader()) {
            throw new IllegalStateException("Expected the enabled native plugin pinned by bridge.world-router");
        }
        WorldRouting next = new WorldRouting(provider, patterns, blacklist, denyAsync, denyUnknown);
        return () -> {
            if (!ACTIVE.compareAndSet(previous, next)) throw new IllegalStateException("Stale world routing update");
        };
    }

    /** Capture once per event so a concurrent edit cannot split its priority chain. */
    public static WorldRouting current() {
        WorldRouting current = ACTIVE.get();
        return current == null || current.rules.isEmpty() ? null : current;
    }

    private List<String> rule(Plugin plugin) {
        return this.rules.get(plugin.getName().toLowerCase(Locale.ROOT));
    }

    public boolean blocks(Plugin plugin, Event event) {
        List<String> entries = rule(plugin);
        if (entries == null) return false;
        if (event.isAsynchronous()) return this.denyAsync;
        World world = switch (event) {
            case PlayerEvent e -> owned(e.getPlayer());
            case EntityEvent e -> owned(e.getEntity());
            case BlockEvent e -> e.getBlock().getWorld();
            case WorldEvent e -> e.getWorld();
            case HangingEvent e -> owned(e.getEntity());
            case InventoryEvent e -> owned(e.getView().getPlayer());
            case VehicleEvent e -> owned(e.getVehicle());
            case WeatherEvent e -> e.getWorld();
            default -> null;
        };
        return world == null ? this.denyUnknown : blocks(entries, world.getName());
    }

    boolean blocks(Command command, CommandSender sender) {
        if (!(sender instanceof Player player)) return false;
        Plugin plugin = command instanceof PluginIdentifiableCommand identified ? identified.getPlugin()
                : command.getClass().getClassLoader() instanceof ConfiguredPluginClassLoader loader ? loader.getPlugin() : null;
        List<String> entries = plugin == null ? null : rule(plugin);
        return entries != null && blocks(entries, owned(player).getName());
    }

    private static World owned(Entity subject) {
        if (!Bukkit.isOwnedByCurrentRegion(subject)) {
            throw new IllegalStateException("[Sugarcane] Refused world lookup outside the subject's owning region");
        }
        return subject.getWorld();
    }

    private boolean blocks(List<String> entries, String worldName) {
        String world = worldName.toLowerCase(Locale.ROOT);
        for (String entry : entries) {
            if (entry.endsWith("*") ? world.startsWith(entry.substring(0, entry.length() - 1))
                    : entry.startsWith("*") ? world.endsWith(entry.substring(1)) : world.equals(entry)) {
                return this.blacklist;
            }
        }
        return !this.blacklist;
    }
}

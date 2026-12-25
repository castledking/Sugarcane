package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * AdvancedBan runs each command on an async task and hands the result to runTask. Without that handoff a ban is saved,
 * but the player stays online. All four reviewed callbacks are safe on the global tick: one disconnects a player, which
 * the server allows from any thread, one runs a console command and two fire the plugin's own events.
 */
final class BanHandoffs {
    static final String PIN = "3843ceb7da94f5805f86d4e0d9eb68d32cf850e4586be41b48acdaec6c0ac7aa";
    private static final Set<String> SITES = Set.of(
        "me.leoko.advancedban.utils.Punishment",
        "me.leoko.advancedban.bukkit.BukkitMethods");
    private static final Set<PluginMeta> REVIEWED = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    private BanHandoffs() {}

    static void review(PluginMeta meta, String fingerprint) {
        if ("AdvancedBan".equals(meta.getName()) && "2.3.0".equals(meta.getVersion())
                && !meta.isFoliaSupported() && PIN.equals(fingerprint)) {
            REVIEWED.add(meta);
        }
    }

    /** The caller has verified the session, the callback loader and that a tracked async task is submitting. */
    static boolean permits(PluginMeta meta, Object callback, long delay, long period) {
        // Every reviewed site passes a lambda, whose nest host is the class that declared it.
        Class<?> type = callback.getClass();
        return delay == 0 && period < 0 && type.isHidden() && REVIEWED.contains(meta)
            && SITES.contains(type.getNestHost().getName());
    }
}

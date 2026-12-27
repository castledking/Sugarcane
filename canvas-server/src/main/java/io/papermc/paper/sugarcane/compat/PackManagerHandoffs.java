package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import org.jspecify.annotations.Nullable;

/**
 * ResourcePackManager prepares, mixes and hosts its pack on async tasks and publishes each result with runTask.
 * The reviewed continuations run its own global startup, update a locked boss bar or queue packets and messages.
 * None of them reads a world or changes player state, so the global tick is enough. Other runTask calls stay
 * refused, including the updater, plugin hot swap and changelog notice. The notice writes an unsynchronized map
 * and YAML tree that player regions also write. The plugin prints the refusal's message as a warning and continues,
 * so that one reviewed site gets a message meant for the server's owner.
 */
final class PackManagerHandoffs {
    static final String PIN = "37c1ae7cb2a3f518cacee9c865e956745a640b4df47535772c8c9071539cd3f4";
    private static final String ROOT = "com.magmaguy.resourcepackmanager.";
    private static final Set<String> SITES = Set.of(
        ROOT + "autohost.AutoHost",
        ROOT + "thirdparty.ThirdPartyResourcePack",
        ROOT + "magmacore.command.LogifyCommand",
        ROOT + "magmacore.initialization.PluginInitializationManager",
        ROOT + "magmacore.initialization.PluginInitializationProgressBar");
    private static final String CHANGELOG = ROOT + "magmacore.nightbreak.NightbreakChangelogManager";
    private static final Set<PluginMeta> REVIEWED = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    private PackManagerHandoffs() {}

    static void review(PluginMeta meta, String fingerprint) {
        if ("ResourcePackManager".equals(meta.getName()) && "2.4.6".equals(meta.getVersion())
                && !meta.isFoliaSupported() && PIN.equals(fingerprint)) {
            REVIEWED.add(meta);
        }
    }

    /** The caller has verified the session, the callback loader and that a tracked async task is submitting. */
    static boolean permits(PluginMeta meta, Object callback, long delay, long period) {
        String site = site(meta, callback, delay, period);
        return site != null && SITES.contains(site);
    }

    /** The plugin logs this text after "Could not apply fetched changelogs". Anything unreviewed gets the usual refusal. */
    static @Nullable String explain(PluginMeta meta, Object callback, long delay, long period) {
        return CHANGELOG.equals(site(meta, callback, delay, period))
            ? "[SugarcaneLegacy] ResourcePackManager 2.4.6 changelog notices are turned off on Canvas because they edit data"
                + " that player regions also use. Resource packs are not affected. You can ignore this message."
            : null;
    }

    // Every reviewed site passes a lambda, whose nest host is the top-level class that declared it.
    private static @Nullable String site(PluginMeta meta, Object callback, long delay, long period) {
        Class<?> type = callback.getClass();
        return delay == 0 && period < 0 && type.isHidden() && REVIEWED.contains(meta) ? type.getNestHost().getName() : null;
    }
}

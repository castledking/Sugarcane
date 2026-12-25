package io.papermc.paper.sugarcane.compat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.NullMarked;

/** What the compatibility layer turned away since the server started, for {@code /sugarcane doctor}. */
@NullMarked
public final class CompatReport {
    static final int LIMIT = 200;
    private static final Map<String, Refusal> REFUSALS = new LinkedHashMap<>();
    private static final Map<String, String> NOT_LOADED = new TreeMap<>();
    private static long untracked;

    private CompatReport() {
    }

    public record Refusal(String plugin, String operation, String reason, long count, Instant first, Instant last) {
    }

    /** Operations can name coordinates after an equals sign. Those are dropped so that one problem stays one row. */
    static synchronized void refused(String plugin, String operation, String why) {
        int detail = operation.indexOf('=');
        String kind = detail < 0 ? operation : operation.substring(0, detail);
        // The number behind a lambda is different on every start.
        String reason = why.replaceAll("\\$\\$Lambda/0x[0-9a-f]+", " (lambda)");
        String key = plugin + '\n' + kind + '\n' + reason;
        Instant now = Instant.now();
        Refusal known = REFUSALS.get(key);
        if (known != null) {
            REFUSALS.put(key, new Refusal(plugin, kind, reason, known.count() + 1, known.first(), now));
        } else if (REFUSALS.size() < LIMIT) {
            REFUSALS.put(key, new Refusal(plugin, kind, reason, 1, now, now));
        } else {
            untracked++;
        }
    }

    static synchronized void notLoaded(String plugin, String reason) {
        NOT_LOADED.put(plugin, reason);
    }

    /** Most frequent first. */
    public static synchronized List<Refusal> refusals() {
        List<Refusal> rows = new ArrayList<>(REFUSALS.values());
        rows.sort(Comparator.comparingLong(Refusal::count).reversed());
        return rows;
    }

    /** Refusals that no longer fit in the list. */
    public static synchronized long untracked() {
        return untracked;
    }

    public static synchronized Map<String, String> notLoaded() {
        return new TreeMap<>(NOT_LOADED);
    }

    /** Forgets refused work. Plugins that were not loaded stay listed, because that is still true. */
    public static synchronized void clear() {
        REFUSALS.clear();
        untracked = 0;
    }

    /** How a plugin that was not written for region threading is being run, or null when it needs no help. */
    public static @org.jspecify.annotations.Nullable String mode(Plugin plugin) {
        LegacyProfiles.Profile profile = LegacyProfiles.profile(plugin.getPluginMeta());
        if (profile == null) return null;
        return (LegacyProfiles.reviewed(plugin.getPluginMeta()) ? "matched to a reviewed build, " : "automatic, ")
            + profile.name().toLowerCase(java.util.Locale.ROOT).replace('_', ' ');
    }
}

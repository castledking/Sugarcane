package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/** The reviewed GP timer fans out one child per player. Only its parent may stay global. */
final class ClaimAccrual {
    private static final String TASK = "me.ryanhamshire.GriefPrevention.DeliverClaimBlocksTask";
    private static final Set<PluginMeta> REVIEWED = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    private ClaimAccrual() {}

    static void review(PluginMeta meta, String fingerprint) {
        if ("GriefPrevention".equals(meta.getName()) && "16.18.8".equals(meta.getVersion())
                && "60ed1a49a6afeae4531f56d7462f2417f62fda624a260ea0f6c4a2b5664b6df8".equals(fingerprint)) {
            REVIEWED.add(meta);
        }
    }

    private record Fields(VarHandle instance, VarHandle player) {}

    private static final ClassValue<Fields> FIELDS = new ClassValue<>() {
        @Override protected Fields computeValue(Class<?> type) {
            try {
                var lookup = MethodHandles.privateLookupIn(type, MethodHandles.lookup());
                return new Fields(lookup.unreflectVarHandle(type.getDeclaredField("instance")),
                    lookup.findVarHandle(type, "player", Player.class));
            } catch (ReflectiveOperationException ex) {
                throw new IllegalStateException("Unexpected GriefPrevention accrual task", ex);
            }
        }
    };

    static Owner route(Plugin plugin, Object callback, LegacyTask parent, Owner fallback, long period) {
        if (fallback != Owner.Global.INSTANCE || parent == null || period >= 0
                || !TASK.equals(callback.getClass().getName()) || !REVIEWED.contains(plugin.getPluginMeta())) {
            return fallback;
        }
        // LegacyCompat has verified session identity and the callback loader. Never read a
        // player location here. The entity scheduler follows transfers and retires on quit.
        Fields fields = FIELDS.get(callback.getClass());
        Player player = (Player) fields.player.get(callback);
        if (!parent.repeats(callback.getClass(), 12000L) || fields.instance.get(callback) != plugin || player == null) {
            throw new UnsupportedOperationException("Unexpected GriefPrevention accrual child");
        }
        return new Owner.Following(player);
    }
}

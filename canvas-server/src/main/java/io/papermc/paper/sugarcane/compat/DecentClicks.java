package io.papermc.paper.sugarcane.compat;

import com.destroystokyo.paper.event.player.PlayerUseUnknownEntityEvent;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import org.bukkit.event.EventException;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;

/** Bind the reviewed packet listener to virtual entity hits without reading players on Netty. */
public final class DecentClicks {
    private static final String API = "eu.decentsoftware.holograms.nms.api.";

    private DecentClicks() {}

    public static void listen(PluginManager manager, Listener listener, Plugin plugin, Object handler)
            throws ReflectiveOperationException {
        var loader = plugin.getClass().getClassLoader();
        if (!DecentViewers.enabled(plugin.getPluginMeta()) || handler.getClass().getClassLoader() != loader
                || listener.getClass().getClassLoader() != loader) {
            throw new IllegalStateException("Unexpected DecentHolograms listener");
        }
        Class<?> type = loader.loadClass(API + "event.NmsEntityInteractAction");
        Class<?> packet = loader.loadClass(API + "event.NmsEntityInteractEvent");
        var lookup = MethodHandles.publicLookup();
        MethodHandle create = lookup.findConstructor(packet, MethodType.methodType(void.class, org.bukkit.entity.Player.class, int.class, type));
        MethodHandle deliver = lookup.findVirtual(loader.loadClass(API + "NmsPacketListener"), "onEntityInteract",
            MethodType.methodType(void.class, packet)).bindTo(handler);
        Object left = type.getField("LEFT_CLICK").get(null);
        Object right = type.getField("RIGHT_CLICK").get(null);
        Object shiftLeft = type.getField("SHIFT_LEFT_CLICK").get(null);
        Object shiftRight = type.getField("SHIFT_RIGHT_CLICK").get(null);

        manager.registerEvent(PlayerUseUnknownEntityEvent.class, listener, EventPriority.NORMAL, (ignored, raw) -> {
            if (!(raw instanceof PlayerUseUnknownEntityEvent hit) || hit.getHand() != EquipmentSlot.HAND) return;
            var player = hit.getPlayer();
            DecentViewers.requireViewer(player);
            boolean shift = player.isSneaking();
            Object action = hit.isAttack() ? (shift ? shiftLeft : left) : (shift ? shiftRight : right);
            try {
                // Keep the plugin's visibility, range, entity ID, cooldown and cancellation checks.
                deliver.invoke(create.invoke(player, hit.getEntityId(), action));
            } catch (Error fatal) {
                throw fatal;
            } catch (Throwable failure) {
                throw new EventException(failure);
            }
        }, plugin);
    }
}

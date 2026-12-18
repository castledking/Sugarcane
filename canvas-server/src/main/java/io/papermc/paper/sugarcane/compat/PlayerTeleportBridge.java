package io.papermc.paper.sugarcane.compat;

import io.canvasmc.canvas.event.EntityTeleportAsyncEvent;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** A final veto for Bukkit API player transfers, on the source owner before removal. */
public final class PlayerTeleportBridge {
    private static final Logger LOGGER = LoggerFactory.getLogger("SugarcaneLegacy");

    private PlayerTeleportBridge() {}

    public static boolean hasListeners() {
        return LegacyProfiles.playerTeleportVeto() && PlayerTeleportEvent.getHandlerList().getRegisteredListeners().length != 0;
    }

    public static boolean allow(EntityTeleportAsyncEvent canvas) {
        if (!(canvas.getEntity() instanceof Player player) || !Bukkit.isOwnedByCurrentRegion(player)) {
            LOGGER.error("Denied player teleport because its source region does not own the player");
            return false;
        }
        Location proposed = canvas.getTo().clone();
        if (!proposed.isWorldLoaded()) {
            LOGGER.warn("Denied player teleport to an unavailable world");
            return false;
        }
        PlayerTeleportEvent veto = new PlayerTeleportEvent(player, player.getLocation(), proposed.clone(), canvas.getCause());
        if (!TeleportMaterials.call(veto)) return false;
        // A new destination has not passed the native listeners. Never send it without their approval.
        if (!proposed.equals(veto.getTo()) || !proposed.equals(canvas.getTo())) {
            LOGGER.warn("Denied redirected PlayerTeleportEvent for {}. Cancel and request a separate teleportAsync on the player owner.",
                player.getUniqueId());
            return false;
        }
        return true;
    }
}

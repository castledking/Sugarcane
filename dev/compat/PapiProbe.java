package lab;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.java.JavaPlugin;

/** Test-only expansion: %probe_who% resolves to the target player's name. Never install on a live server. */
public final class PapiProbe extends JavaPlugin {
    @Override
    public void onEnable() {
        new PlaceholderExpansion() {
            @Override public String getIdentifier() { return "probe"; }
            @Override public String getAuthor() { return "sugarcane-lab"; }
            @Override public String getVersion() { return "1"; }
            @Override public String onRequest(OfflinePlayer player, String params) {
                return switch (params) {
                    case "who" -> player == null ? "none" : player.getName();
                    case "ping" -> "pong";
                    default -> null;
                };
            }
        }.register();
        getLogger().info("PAPIPROBE_READY");
    }
}

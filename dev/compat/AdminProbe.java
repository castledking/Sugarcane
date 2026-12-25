package lab;

import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

/** Keeps asking for the main thread from a background timer that belongs to nobody, which is refused every time. */
public final class AdminProbe extends JavaPlugin {
    @Override
    public void onEnable() {
        getLogger().info("ADMIN enabled " + getName());
        Bukkit.getScheduler().runTaskTimerAsynchronously(this, () -> {
            try {
                Bukkit.getScheduler().runTask(this, () -> getLogger().severe("ADMIN ran"));
            } catch (UnsupportedOperationException expected) {
                // The doctor should be the one to mention this.
            }
        }, 20, 20);
    }
}

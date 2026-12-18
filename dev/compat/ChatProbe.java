package lab;

import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** Disposable listener. Only the immediate reply may follow the sender. */
public final class ChatProbe extends JavaPlugin implements Listener {
    @Override public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    private void refuse(Runnable submission) {
        try {
            submission.run();
            throw new AssertionError("Unexpected chat timer");
        } catch (UnsupportedOperationException ex) {
            if (!ex.getMessage().contains("[SugarcaneLegacy]")) throw ex;
        }
    }

    @EventHandler
    public void reply(AsyncPlayerChatEvent chat) {
        if (!chat.isAsynchronous() || !chat.getMessage().equals("test reply")) return;
        var player = chat.getPlayer();
        var scheduler = Bukkit.getScheduler();
        refuse(() -> scheduler.runTaskLater(this, () -> {}, 5));
        refuse(() -> scheduler.runTaskTimer(this, () -> {}, 0, 5));
        if (!getName().equals("ChatProbe")) {
            refuse(() -> scheduler.runTask(this, () -> {}));
            getLogger().info("CHAT refused");
            return;
        }
        scheduler.runTask(this, () -> {
            if (!Bukkit.isOwnedByCurrentRegion(player) || Bukkit.isGlobalTickThread()) {
                throw new AssertionError("Chat reply ran off the player owner");
            }
            getLogger().info("CHAT owner " + player.getName());
        });
        scheduler.runTaskAsynchronously(this, () -> {
            refuse(() -> scheduler.runTask(this, () -> {}));
            getLogger().info("CHAT detached");
        });
    }
}

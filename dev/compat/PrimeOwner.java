package lab;
import org.bukkit.Bukkit;
import org.bukkit.event.*;
import org.bukkit.plugin.java.JavaPlugin;
import su.nightexpress.coinsengine.api.event.ChangeBalanceEvent;
public final class PrimeOwner extends JavaPlugin implements Listener {
    @Override public void onEnable() {
        if (!Boolean.getBoolean("prime.auditOwner") || Bukkit.getOnlineMode() || Bukkit.getPort()!=25566)
            throw new IllegalStateException("Needs isolated players");
        Bukkit.getPluginManager().registerEvents(this,this);
    }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled=true)
    public void payment(ChangeBalanceEvent e) {
        var p=e.getPlayer();
        if (p==null) return;
        var stack=java.util.Arrays.stream(Thread.currentThread().getStackTrace())
            .map(StackTraceElement::getClassName)
            .filter(s->s.startsWith("me.byteswing.primeseller."))
            .distinct().toList();
        if (stack.isEmpty()) return;
        getLogger().info("SALE player="+p.getName()+" old="+e.getOldAmount()+" new="+e.getNewAmount()
            +" owned="+Bukkit.isOwnedByCurrentRegion(p)+" global="+Bukkit.isGlobalTickThread()+" stack="+stack);
    }
}

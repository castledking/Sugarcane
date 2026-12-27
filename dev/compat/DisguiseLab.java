package lab;

import me.libraryaddict.disguise.DisguiseAPI;
import me.libraryaddict.disguise.disguisetypes.DisguiseType;
import me.libraryaddict.disguise.disguisetypes.MobDisguise;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/** Disposable lab fixture for the LibsDisguises Folia tracker check. Never install on a live server. */
public final class DisguiseLab extends JavaPlugin {
    @Override
    public void onEnable() {
        if (!Boolean.getBoolean("lab.disguises")) throw new IllegalStateException("Use only the disconnected fixture");
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player) || args.length == 0) return true;
        switch (args[0]) {
            case "apply" -> player.getScheduler().run(this, task -> {
                DisguiseAPI.disguiseToAll(player, new MobDisguise(DisguiseType.COW));
                getLogger().info("DISGUISELAB applied " + player.getName() + " disguised=" + DisguiseAPI.isDisguised(player));
            }, null);
            case "check" -> {
                Player target = Bukkit.getPlayerExact(args[1]);
                if (target == null) {
                    getLogger().info("DISGUISELAB sees " + args[1] + " as offline");
                    return true;
                }
                target.getScheduler().run(this, task -> {
                    var disguise = DisguiseAPI.getDisguise(player, target);
                    getLogger().info("DISGUISELAB sees " + target.getName() + " as "
                        + (disguise == null ? "none" : disguise.getType().name()));
                }, null);
            }
            case "clear" -> player.getScheduler().run(this, task -> {
                DisguiseAPI.undisguiseToAll(player);
                getLogger().info("DISGUISELAB cleared " + player.getName() + " disguised=" + DisguiseAPI.isDisguised(player));
            }, null);
            default -> { }
        }
        return true;
    }
}

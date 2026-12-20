package lab;

import java.util.Objects;
import net.milkbowl.vault.chat.Chat;
import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.permission.Permission;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/** Isolated test server only. Operates on the calling test player's account. */
public final class VaultProbe extends JavaPlugin {
    private <T> T service(Class<T> api) {
        return Objects.requireNonNull(getServer().getServicesManager().load(api), api.getName());
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player) || args.length != 1 || player.isOp()
                || !Bukkit.isOwnedByCurrentRegion(player)) {
            throw new IllegalStateException("Expected a non-operator on the owning region");
        }
        boolean field = switch (player.getName()) {
            case "FieldTest" -> true;
            case "RidgeTest" -> false;
            default -> throw new IllegalArgumentException("Unknown test player");
        };
        Permission permissions = service(Permission.class);
        Chat chat = service(Chat.class);
        Economy economy = service(Economy.class);
        OfflinePlayer account = player;
        boolean allowed = permissions.playerHas(player, "vaultprobe.bonus");
        String prefix = chat.getPlayerPrefix(player);
        double before = economy.getBalance(account);
        String result = "read";
        switch (args[0]) {
            case "check" -> {}
            case "deposit" -> result = economy.depositPlayer(account, field ? 37 : 62).type.name();
            case "withdraw" -> result = economy.withdrawPlayer(account, field ? 12 : 23).type.name();
            case "bonus" -> result = allowed ? economy.depositPlayer(account, 5).type.name() : "denied";
            default -> throw new IllegalArgumentException("Unexpected test action");
        }
        String message = "VAULT " + player.getName() + " " + args[0] + " " + prefix + " " + allowed + " "
                + before + " " + result + " " + economy.getBalance(account);
        getLogger().info(message + " | " + permissions.getName() + " | " + chat.getName() + " | " + economy.getName());
        player.sendMessage(message);
        return true;
    }
}

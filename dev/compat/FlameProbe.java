package lab;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.milkbowl.vault.economy.AbstractEconomy;
import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Allay;
import org.bukkit.entity.Player;
import org.bukkit.entity.Silverfish;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/** Isolated test server only. Reads state on the owning region, so the plugin under test cannot influence it. */
public final class FlameProbe extends JavaPlugin {
    @Override
    public void onEnable() {
        if (getServer().getPluginManager().getPlugin("Vault") != null) Bank.register(this);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        switch (args[0]) {
            case "items" -> {
                Player player = Objects.requireNonNull(Bukkit.getPlayerExact(args[1]), args[1]);
                player.getScheduler().run(this, task -> {
                    Map<String, Integer> items = new TreeMap<>();
                    for (ItemStack item : player.getInventory().getContents()) {
                        if (item != null) items.merge(item.getType().name(), item.getAmount(), Integer::sum);
                    }
                    ItemStack hand = player.getInventory().getItemInMainHand();
                    Object model = hand.hasItemMeta() && hand.getItemMeta().hasCustomModelData()
                        ? hand.getItemMeta().getCustomModelData() : "none";
                    getLogger().info("FLAME items " + args[2] + " " + player.getName() + " " + items + " model=" + model);
                }, null);
            }
            case "silverfish" -> {
                World world = Bukkit.getWorlds().getFirst();
                Location at = new Location(world, Integer.parseInt(args[2]) + .5, -60, 12.5);
                boolean infested = args[1].equals("infested");
                Bukkit.getRegionScheduler().run(this, at, task -> {
                    Allay allay = world.spawn(at, Allay.class, a -> {
                        a.setAI(false);
                        if (infested) a.addPotionEffect(new PotionEffect(PotionEffectType.INFESTED, 600, 0));
                    });
                    Silverfish fish = world.spawn(at.clone().add(1, 0, 0), Silverfish.class);
                    long present = world.getNearbyEntities(at, 4, 4, 4, Silverfish.class::isInstance).size();
                    getLogger().info("FLAME silverfish " + args[1] + " " + args[2] + " present=" + present);
                    fish.remove();
                    allay.remove();
                });
            }
            // Tells a plugin's lost broadcast apart from a lost server broadcast.
            case "broadcast" -> {
                Player player = Objects.requireNonNull(Bukkit.getPlayerExact(args[1]), args[1]);
                player.getScheduler().run(this, task -> getLogger().info("FLAME broadcast "
                    + Bukkit.broadcast(net.kyori.adventure.text.Component.text("CONTROL " + args[2]))
                    + " " + Bukkit.getPluginManager().getPermissionSubscriptions("bukkit.broadcast.user").size()
                    + " " + player.hasPermission("bukkit.broadcast.user") + " " + Bukkit.getOnlinePlayers().size()), null);
            }
            case "money" -> getLogger().info("FLAME money " + args[1] + " " + Bank.report());
            default -> throw new IllegalArgumentException(args[0]);
        }
        return true;
    }

    /** A plain thread-safe Vault economy. Loaded only next to Vault. */
    private static final class Bank extends AbstractEconomy {
        private static final Map<UUID, Double> MONEY = new ConcurrentHashMap<>();

        static void register(JavaPlugin plugin) {
            Bukkit.getServicesManager().register(Economy.class, new Bank(), plugin, ServicePriority.Normal);
        }

        static String report() {
            Map<String, Double> named = new TreeMap<>();
            MONEY.forEach((id, value) -> named.put(String.valueOf(Bukkit.getOfflinePlayer(id).getName()), value));
            return named.toString();
        }

        private static UUID id(String name) {
            return Bukkit.getOfflinePlayer(name).getUniqueId();
        }

        private static double balance(UUID id) {
            return MONEY.computeIfAbsent(id, key -> 100D);
        }

        private static EconomyResponse change(UUID id, double amount) {
            balance(id);
            double[] left = {0};
            boolean[] done = {false};
            MONEY.compute(id, (key, value) -> {
                done[0] = value + amount >= 0;
                return left[0] = done[0] ? value + amount : value;
            });
            return new EconomyResponse(Math.abs(amount), left[0],
                done[0] ? EconomyResponse.ResponseType.SUCCESS : EconomyResponse.ResponseType.FAILURE, done[0] ? "" : "funds");
        }

        @Override public boolean isEnabled() { return true; }
        @Override public String getName() { return "FlameProbe"; }
        @Override public boolean hasBankSupport() { return false; }
        @Override public int fractionalDigits() { return 2; }
        @Override public String format(double amount) { return "$" + amount; }
        @Override public String currencyNamePlural() { return "dollars"; }
        @Override public String currencyNameSingular() { return "dollar"; }
        @Override public boolean hasAccount(String name) { return true; }
        @Override public boolean hasAccount(String name, String world) { return true; }
        @Override public boolean hasAccount(OfflinePlayer player) { return true; }
        @Override public double getBalance(String name) { return balance(id(name)); }
        @Override public double getBalance(String name, String world) { return balance(id(name)); }
        @Override public double getBalance(OfflinePlayer player) { return balance(player.getUniqueId()); }
        @Override public boolean has(String name, double amount) { return balance(id(name)) >= amount; }
        @Override public boolean has(String name, String world, double amount) { return balance(id(name)) >= amount; }
        @Override public boolean has(OfflinePlayer player, double amount) { return balance(player.getUniqueId()) >= amount; }
        @Override public EconomyResponse withdrawPlayer(String name, double amount) { return change(id(name), -amount); }
        @Override public EconomyResponse withdrawPlayer(String name, String world, double amount) { return change(id(name), -amount); }
        @Override public EconomyResponse withdrawPlayer(OfflinePlayer player, double amount) { return change(player.getUniqueId(), -amount); }
        @Override public EconomyResponse depositPlayer(String name, double amount) { return change(id(name), amount); }
        @Override public EconomyResponse depositPlayer(String name, String world, double amount) { return change(id(name), amount); }
        @Override public EconomyResponse depositPlayer(OfflinePlayer player, double amount) { return change(player.getUniqueId(), amount); }
        @Override public EconomyResponse createBank(String name, String player) { return none(); }
        @Override public EconomyResponse deleteBank(String name) { return none(); }
        @Override public EconomyResponse bankBalance(String name) { return none(); }
        @Override public EconomyResponse bankHas(String name, double amount) { return none(); }
        @Override public EconomyResponse bankWithdraw(String name, double amount) { return none(); }
        @Override public EconomyResponse bankDeposit(String name, double amount) { return none(); }
        @Override public EconomyResponse isBankOwner(String name, String player) { return none(); }
        @Override public EconomyResponse isBankMember(String name, String player) { return none(); }
        @Override public List<String> getBanks() { return List.of(); }
        @Override public boolean createPlayerAccount(String name) { return true; }
        @Override public boolean createPlayerAccount(String name, String world) { return true; }

        private static EconomyResponse none() {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.NOT_IMPLEMENTED, "no banks");
        }
    }
}

package codes.castled.sugarcarpet;

import codes.castled.sugarcarpet.core.Counter;
import codes.castled.sugarcarpet.core.Rules;
import codes.castled.sugarcarpet.protocol.Wire;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

public final class SugarCarpet extends JavaPlugin {
    private final NativeRules hooks = NativeRules.find();
    private final Rules rules = new Rules(hooks.supported());
    private final Mechanics mechanics = new Mechanics(rules);
    private Clients clients;
    private final Bots bots = new Bots(this);
    private final EasyPlace placement = new EasyPlace();

    @Override
    public void onEnable() {
        if (!getServer().getMinecraftVersion().equals(Wire.VERSION)) {
            getLogger().severe("This build needs Minecraft " + Wire.VERSION);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        saveDefaultConfig();
        var config = getConfig().getConfigurationSection("rules");
        if (config != null) {
            for (String name : config.getKeys(false)) {
                try {
                    rules.set(name, config.getString(name, ""));
                } catch (IllegalArgumentException invalid) {
                    getLogger().warning("Ignoring " + name + " in config.yml. " + invalid.getMessage());
                }
            }
        }
        hooks.apply(rules);
        getServer().getPluginManager().registerEvents(mechanics, this);
        mechanics.updateHoppers(this);
        getServer().getPluginManager().registerEvents(bots, this);
        getServer().getPluginManager().registerEvents(placement, this);
        clients = new Clients(this, rules);
        getLogger().info("Carpet and Servux enabled. Native Sugarcane rules " + (hooks.supported() ? "available." : "unavailable."));
    }

    @Override
    public void onDisable() {
        bots.close();
        placement.close();
        if (clients != null) hooks.apply(new Rules(true));
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            switch (command.getName()) {
                case "easyplace" -> {
                    if (!(sender instanceof Player player) || args.length != 1) return false;
                    placement.select(player, args[0]);
                }
                case "player" -> { return bots.command(sender, args); }
                case "carpet" -> carpet(sender, args);
                case "counter" -> counter(sender, args);
                case "log", "mobcaps", "distance", "draw" -> {
                    if (!(sender instanceof Player player)) throw new IllegalArgumentException("Run this command in game.");
                    var session = clients.session(player);
                    if (session == null) return true;
                    switch (command.getName()) {
                        case "log" -> sender.sendMessage(session.toggle(args.length == 1 ? args[0] : ""));
                        case "mobcaps" -> sender.sendMessage(WorldData.caps(player).summary());
                        case "distance" -> {
                            if (args.length != 3) return false;
                            var from = player.getLocation();
                            var to = point(from, args, 0);
                            sender.sendMessage(String.format(Locale.ROOT, "%.3f blocks, %.3f horizontal, %.3f vertical",
                                from.distance(to), Math.hypot(from.getX() - to.getX(), from.getZ() - to.getZ()),
                                Math.abs(from.getY() - to.getY())));
                        }
                        case "draw" -> {
                            if (args.length != 7 || !(args[0].equals("line") || args[0].equals("box"))) return false;
                            if (!session.carpet()) throw new IllegalArgumentException("Install the Fabric Carpet client to see shapes.");
                            Location origin = player.getLocation();
                            session.send(Wire.CARPET, Wire.shape(args[0], WorldData.handle(player).level().dimension().identifier().toString(),
                                point(origin, args, 1).toVector().toVector3d(), point(origin, args, 4).toVector().toVector3d()));
                            sender.sendMessage("Showing " + args[0] + " for 30 seconds.");
                        }
                    }
                }
                default -> { return false; }
            }
        } catch (IllegalArgumentException invalid) {
            sender.sendMessage(invalid.getMessage());
        }
        return true;
    }

    private static Location point(Location base, String[] args, int offset) {
        Location point = base.clone();
        double[] values = {base.getX(), base.getY(), base.getZ()};
        for (int i = 0; i < values.length; ++i) {
            String raw = args[offset + i];
            boolean relative = raw.startsWith("~");
            if (relative) raw = raw.substring(1);
            try {
                double value = relative && raw.isEmpty() ? 0 : Double.parseDouble(raw);
                values[i] = value + (relative ? values[i] : 0);
                if (!Double.isFinite(values[i]) || Math.abs(values[i]) > 30_000_000) throw new NumberFormatException();
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("Enter valid coordinates, for example ~ ~2 ~.");
            }
        }
        point.setX(values[0]);
        point.setY(values[1]);
        point.setZ(values[2]);
        return point;
    }

    private synchronized void carpet(CommandSender sender, String[] args) {
        if (args.length == 0 || args[0].equals("list")) {
            sender.sendMessage("SugarCarpet " + getPluginMeta().getVersion() + (hooks.supported() ? " • Sugarcane" : " • standalone"));
            rules.definitions().forEach((name, rule) -> sender.sendMessage(name + " = " + rules.get(name) + "  " + rule.help()));
            return;
        }
        boolean save = args[0].equals("setDefault");
        boolean reset = args[0].equals("removeDefault");
        int index = save || reset ? 1 : 0;
        if (args.length <= index) throw new IllegalArgumentException("Specify a rule from /carpet list.");
        String name = args[index];
        var rule = rules.definitions().get(name);
        if (rule == null) throw new IllegalArgumentException("Unsupported rule " + name + ".");
        if (args.length == 1) {
            sender.sendMessage(name + " = " + rules.get(name) + "  " + rule.help());
            return;
        }
        if (!sender.hasPermission("sugarcarpet.admin")) throw new IllegalArgumentException("You cannot change server rules.");
        if (args.length != (reset ? 2 : index + 2)) throw new IllegalArgumentException("Check /carpet list for available rules.");
        String value = reset ? rule.initial() : rule.parse(args[index + 1]);
        if (save || reset) {
            Object old = getConfig().get("rules." + name);
            getConfig().set("rules." + name, reset ? null : value);
            try {
                getConfig().save(new File(getDataFolder(), "config.yml"));
            } catch (IOException failure) {
                getConfig().set("rules." + name, old);
                getLogger().warning("Could not save config.yml. " + failure.getMessage());
                sender.sendMessage("Saving failed. The rule is unchanged.");
                return;
            }
        }
        rules.set(name, value);
        if (name.equals("hopperCounters")) mechanics.updateHoppers(this);
        hooks.apply(rules);
        clients.refreshRules();
        sender.sendMessage(name + " = " + value + (save ? " (saved)" : reset ? " (default restored)" : " (until restart)"));
    }

    private void counter(CommandSender sender, String[] args) {
        if (!rules.enabled("hopperCounters")) throw new IllegalArgumentException("Hopper counters are off.");
        if (args.length == 0) {
            mechanics.counters.forEach((color, counter) -> {
                var values = counter.read(System.nanoTime());
                if (values.total() > 0) sender.sendMessage(color + " " + values.total());
            });
            sender.sendMessage("Use /counter <color> for details.");
            return;
        }
        Counter counter = mechanics.counters.get(args[0]);
        if (counter == null) throw new IllegalArgumentException("Choose a wool color.");
        if (args.length > 1) {
            if (!sender.hasPermission("sugarcarpet.admin") || args.length != 2 || !args[1].equals("reset")) {
                throw new IllegalArgumentException("Only administrators can use /counter <color> reset.");
            }
            counter.reset();
        }
        var values = counter.read(System.nanoTime());
        sender.sendMessage(String.format(Locale.ROOT, "%s total %d (%.1f/hour)", args[0], values.total(), values.hourly()));
        values.items().entrySet().stream().sorted(Map.Entry.<String, Long>comparingByValue().reversed()).limit(12)
            .forEach(item -> sender.sendMessage(item.getKey() + " " + item.getValue()));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 0) return List.of();
        boolean admin = sender.hasPermission("sugarcarpet.admin");
        List<String> choices = new ArrayList<>();
        switch (command.getName()) {
            case "carpet" -> {
                boolean sub = args[0].equals("setDefault") || args[0].equals("removeDefault");
                if (args.length == 1) {
                    choices.add("list");
                    if (admin) choices.addAll(List.of("setDefault", "removeDefault"));
                }
                if (args.length == 1 || (admin && sub && args.length == 2)) choices.addAll(rules.definitions().keySet());
                if (admin && !args[0].equals("removeDefault") && args.length == (sub ? 3 : 2)) {
                    var rule = rules.definitions().get(args[sub ? 1 : 0]);
                    if (rule != null) choices.addAll(rule.suggestions());
                }
            }
            case "easyplace" -> { if (args.length == 1) choices.addAll(List.of("off", "v2", "v3")); }
            case "player" -> {
                if (args.length == 1) choices.add("list");
                if (args.length == 2) choices.addAll(List.of("spawn", "stop", "use", "attack", "look", "kill"));
                if (args.length == 3) choices.addAll(List.of("once", "continuous", "interval"));
            }
            case "log" -> { if (args.length == 1) choices.addAll(List.of("tps", "mobcaps", "clear")); }
            case "draw" -> { if (args.length == 1) choices.addAll(List.of("box", "line")); }
            case "counter" -> {
                if (args.length == 1) choices.addAll(mechanics.counters.keySet());
                if (args.length == 2 && admin) choices.add("reset");
            }
        }
        return choices.stream().filter(choice -> choice.startsWith(args[args.length - 1])).toList();
    }
}

package io.papermc.paper.sugarcane.admin;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.logging.LogUtils;
import io.canvasmc.canvas.commands.SubCommand;
import io.papermc.paper.sugarcane.admin.ServerReport.Finding;
import io.papermc.paper.sugarcane.admin.ServerReport.Link;
import io.papermc.paper.sugarcane.admin.ServerReport.Region;
import io.papermc.paper.sugarcane.admin.SettingsText.Kind;
import io.papermc.paper.sugarcane.admin.SettingsText.Option;
import io.papermc.paper.sugarcane.compat.CompatReport;
import io.papermc.paper.threadedregions.RegionizedServer;
import io.papermc.paper.threadedregions.commands.CommandUtil;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.DimensionArgument;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.permissions.Permissions;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

/** {@code /sugarcane}. Each part has its own {@code sugarcane.command.<part>} permission, and admins have them all. */
public final class SugarcaneCommand implements SubCommand {
    private static final Logger LOGGER = LogUtils.getClassLogger();
    private static final int ROWS = 8;
    private static final Map<String, String> PARTS = new LinkedHashMap<>();

    static {
        PARTS.put("status", "Version, players, threads and memory");
        PARTS.put("regions", "Busiest regions, with what is in them");
        PARTS.put("network", "Players whose connection is falling behind");
        PARTS.put("doctor", "Slow regions, plugins that did not load and refused plugin actions");
        PARTS.put("menu", "Change settings in a game menu");
        PARTS.put("find", "Search the settings by name");
        PARTS.put("get", "Show one setting");
        PARTS.put("set", "Change one setting");
        PARTS.put("reload", "Load the settings files again");
    }

    private static final SuggestionProvider<CommandSourceStack> FILES = (context, builder) -> {
        for (SettingsFile file : SettingsFile.values()) {
            if (file.id().startsWith(builder.getRemainingLowerCase())) builder.suggest(file.id());
        }
        return builder.buildFuture();
    };
    private static final SuggestionProvider<CommandSourceStack> OPTIONS = (context, builder) -> {
        SettingsFile file = SettingsFile.byId(StringArgument.getString(context, "file"));
        if (file == null) return builder.buildFuture();
        String typed = builder.getRemainingLowerCase().replace("\"", "");
        try {
            for (Option option : file.read().options()) {
                if (option.path().contains(typed)) builder.suggest(quoted(option.path()));
            }
        } catch (IOException ex) {
            LOGGER.warn("Cannot read {}", file.fileName(), ex);
        }
        return builder.buildFuture();
    };
    private static final SuggestionProvider<CommandSourceStack> VALUES = (context, builder) -> {
        SettingsFile file = SettingsFile.byId(StringArgument.getString(context, "file"));
        try {
            Option option = file == null ? null : file.read().find(StringArgument.getString(context, "option"));
            if (option != null && option.kind() == Kind.BOOLEAN) builder.suggest("true").suggest("false");
            else if (option != null && !option.secret() && option.kind() != Kind.LIST && !option.value().isEmpty()) builder.suggest(option.value());
        } catch (IOException ex) {
            LOGGER.warn("Cannot read {}", file.fileName(), ex);
        }
        return builder.buildFuture();
    };

    @Override
    public String getName() {
        return "sugarcane";
    }

    @Override
    public String getDescription() {
        return "Server health, settings and plugin compatibility";
    }

    private static boolean allowed(CommandSourceStack source, String part) {
        return source.hasPermission(Permissions.COMMANDS_ADMIN, "sugarcane.command." + part);
    }

    private static LiteralArgumentBuilder<CommandSourceStack> part(String name) {
        return literal(name).requires(source -> allowed(source, name));
    }

    private static RequiredArgumentBuilder<CommandSourceStack, String> file() {
        return argument("file", StringArgument.word()).suggests(FILES);
    }

    private static RequiredArgumentBuilder<CommandSourceStack, String> option() {
        return argument("option", StringArgument.string()).suggests(OPTIONS);
    }

    @Override
    public LiteralArgumentBuilder<CommandSourceStack> construct(LiteralArgumentBuilder<CommandSourceStack> base, CommandBuildContext context) {
        return base.requires(source -> PARTS.keySet().stream().anyMatch(part -> allowed(source, part)))
            .executes(run((sender, command) -> help(sender, command.getSource())))
            .then(part("status").executes(run((sender, command) -> status(sender))))
            .then(part("regions").executes(run((sender, command) -> regions(sender, null)))
                .then(argument("world", DimensionArgument.dimension())
                    .executes(run((sender, command) -> regions(sender, DimensionArgument.getDimension(command, "world"))))))
            .then(part("network").executes(run((sender, command) -> network(sender))))
            .then(part("doctor").executes(run((sender, command) -> doctor(sender)))
                .then(literal("export").executes(run((sender, command) -> export(sender))))
                .then(literal("clear").executes(run((sender, command) -> {
                    CompatReport.clear();
                    say(sender, "Forgot the refused plugin actions. New ones will show up here.");
                }))))
            .then(part("find").then(argument("text", StringArgument.greedyString())
                .executes(run((sender, command) -> find(sender, StringArgument.getString(command, "text"))))))
            .then(part("get").then(file().then(option()
                .executes(run((sender, command) -> get(sender, chosen(command), path(command)))))))
            .then(part("set").then(file().then(option()
                .executes(run((sender, command) -> get(sender, chosen(command), path(command))))
                .then(argument("value", StringArgument.greedyString()).suggests(VALUES)
                    .executes(global((sender, command) -> set(sender, chosen(command), path(command), value(command))))))))
            .then(part("reload").executes(global((sender, command) -> reload(sender, SettingsFile.SERVER, SettingsFile.WORLDS, SettingsFile.PAPER)))
                .then(file().executes(global((sender, command) -> reload(sender, chosen(command))))))
            .then(part("menu").executes(run((sender, command) -> menu(sender, null, "", null)))
                .then(literal("set").requires(source -> allowed(source, "set")).then(file().then(option()
                    .executes(run((sender, command) -> menu(sender, chosen(command), path(command), "Type a value first.")))
                    .then(argument("value", StringArgument.greedyString())
                        .executes(global((sender, command) -> menuSet(sender, chosen(command), path(command), value(command))))))))
                .then(file().executes(run((sender, command) -> menu(sender, chosen(command), "", null)))
                    .then(option().executes(run((sender, command) -> menu(sender, chosen(command), path(command), null))))));
    }

    private interface Work {
        void run(CommandSender sender, CommandContext<CommandSourceStack> command) throws Exception;
    }

    private static Command<CommandSourceStack> run(Work work) {
        return command -> {
            attempt(work, command);
            return Command.SINGLE_SUCCESS;
        };
    }

    /** Settings are written and applied one at a time, on the tick that belongs to the whole server. */
    private static Command<CommandSourceStack> global(Work work) {
        return command -> {
            RegionizedServer.getInstance().scheduleToOrExecute(() -> attempt(work, command));
            return Command.SINGLE_SUCCESS;
        };
    }

    private static void attempt(Work work, CommandContext<CommandSourceStack> command) {
        CommandSender sender = command.getSource().getBukkitSender();
        try {
            work.run(sender, command);
        } catch (IllegalArgumentException ex) {
            // These carry a message for the person who typed the command.
            sender.sendMessage(Component.text(String.valueOf(ex.getMessage()), NamedTextColor.RED));
        } catch (Exception ex) {
            LOGGER.error("/{} failed", command.getInput(), ex);
            sender.sendMessage(Component.text("That did not work. The server log has the reason.", NamedTextColor.RED));
        }
    }

    private static SettingsFile chosen(CommandContext<CommandSourceStack> command) {
        String id = StringArgument.getString(command, "file");
        SettingsFile file = SettingsFile.byId(id);
        if (file == null) throw new IllegalArgumentException("There is no settings file " + id + ". Use server, worlds, paper or paper-worlds.");
        return file;
    }

    private static String path(CommandContext<CommandSourceStack> command) {
        return StringArgument.getString(command, "option");
    }

    private static String value(CommandContext<CommandSourceStack> command) {
        return StringArgument.getString(command, "value");
    }

    /** Some names contain a colon, which a plain word argument stops at. */
    static String quoted(String path) {
        return path.matches("[A-Za-z0-9_.+-]*") ? path : '"' + path + '"';
    }

    private static void say(CommandSender sender, String text) {
        sender.sendMessage(Component.text(text, NamedTextColor.GRAY));
    }

    private static void title(CommandSender sender, String text) {
        sender.sendMessage(Component.text(text, NamedTextColor.GREEN));
    }

    private static void help(CommandSender sender, CommandSourceStack source) {
        title(sender, "Sugarcane");
        PARTS.forEach((part, about) -> {
            if (!allowed(source, part)) return;
            sender.sendMessage(Component.text("/sugarcane " + part, NamedTextColor.AQUA)
                .clickEvent(ClickEvent.suggestCommand("/sugarcane " + part + " "))
                .append(Component.text("  " + about, NamedTextColor.GRAY)));
        });
    }

    private static void status(CommandSender sender) {
        List<Region> regions = ServerReport.regions(null);
        List<String> lines = ServerReport.status(regions);
        title(sender, lines.getFirst());
        lines.subList(1, lines.size()).forEach(line -> say(sender, line));
        long problems = ServerReport.findings(regions, false).stream().filter(row -> row.level() == ServerReport.Level.PROBLEM).count();
        if (problems > 0) {
            sender.sendMessage(Component.text(ServerReport.count(problems, "thing") + " to look at: /sugarcane doctor", NamedTextColor.YELLOW)
                .clickEvent(ClickEvent.runCommand("/sugarcane doctor")));
        }
    }

    private static void regions(CommandSender sender, @Nullable ServerLevel world) {
        List<Region> regions = ServerReport.regions(world);
        title(sender, ServerReport.count(regions.size(), "region") + (world == null ? "" : " in " + world.getWorld().getName())
            + ", busiest first (last 15 seconds)");
        for (Region region : regions.subList(0, Math.min(ROWS, regions.size()))) {
            TextComponent.Builder row = Component.text().append(Component.text(region.place(), NamedTextColor.AQUA))
                .append(Component.text(String.format(Locale.ROOT, "  %.1f TPS", region.tps()), CommandUtil.getColourForTPS(region.tps())))
                .append(Component.text(String.format(Locale.ROOT, ", %.2f ms, %s busy, %s, %d x %d blocks",
                    region.mspt(), ServerReport.percent(region.busy()), region.contents(), region.width(), region.depth()), NamedTextColor.GRAY));
            if (sender instanceof Player) {
                row.hoverEvent(Component.text("Click to teleport"))
                    .clickEvent(ClickEvent.runCommand("/minecraft:execute as @s in " + region.world().getWorld().getKey()
                        + " run minecraft:tp " + region.x() + ".5 100 " + region.z() + ".5"));
            }
            sender.sendMessage(row);
        }
        if (regions.size() > ROWS) say(sender, "and " + (regions.size() - ROWS) + " more");
        say(sender, "Regions split by themselves when their loaded areas no longer touch. One connected area always stays one region.");
    }

    private static void network(CommandSender sender) {
        List<Link> links = ServerReport.links();
        long total = links.stream().mapToLong(Link::unsent).sum();
        title(sender, ServerReport.bytes(total) + " waiting to be sent to " + ServerReport.count(links.size(), "player"));
        for (Link link : links.subList(0, Math.min(ROWS, links.size()))) {
            sender.sendMessage(Component.text(link.player(), NamedTextColor.AQUA).append(Component.text("  "
                + link.waiting() + " waiting, " + link.ping() + " ms ping" + (link.held() ? ", gets fewer updates (" + link.leftOut() + " left out)" : link.slow() ? ", falling behind" : ""),
                link.slow() ? NamedTextColor.RED : link.full() ? NamedTextColor.YELLOW : NamedTextColor.GRAY)));
        }
        ServerReport.network().forEach(line -> say(sender, line));
    }

    private static void doctor(CommandSender sender) {
        List<Finding> findings = ServerReport.findings(ServerReport.regions(null), false);
        List<String> helped = ServerReport.helped();
        title(sender, findings.isEmpty() ? "Nothing needs attention" : "Worth a look");
        for (Finding finding : findings) {
            sender.sendMessage(Component.text(finding.level() == ServerReport.Level.PROBLEM ? "! " : "- ",
                    finding.level() == ServerReport.Level.PROBLEM ? NamedTextColor.RED : NamedTextColor.YELLOW)
                .append(Component.text(finding.text(), NamedTextColor.GRAY)));
        }
        if (!helped.isEmpty()) say(sender, "Running through the compatibility layer: " + String.join(", ", helped));
        say(sender, "/sugarcane doctor export saves a report you can share.");
    }

    private static void export(CommandSender sender) throws IOException {
        Path folder = Path.of("logs");
        Files.createDirectories(folder);
        Path file = folder.resolve("sugarcane-report-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + ".txt");
        Files.writeString(file, ServerReport.share());
        title(sender, "Saved " + file);
        say(sender, "It lists your plugins, but no player names, addresses or coordinates.");
    }

    private static void find(CommandSender sender, String text) throws IOException {
        String wanted = text.strip().toLowerCase(Locale.ROOT).replace(' ', '-');
        int found = 0;
        for (SettingsFile file : SettingsFile.values()) {
            for (Option option : file.read().options()) {
                if (!option.path().toLowerCase(Locale.ROOT).contains(wanted)) continue;
                if (++found > 2 * ROWS) continue;
                sender.sendMessage(Component.text(file.id() + " " + option.path(), NamedTextColor.AQUA)
                    .clickEvent(ClickEvent.suggestCommand("/sugarcane set " + file.id() + " " + quoted(option.path()) + " "))
                    .append(Component.text(" = " + option.shown(), NamedTextColor.GRAY)));
            }
        }
        if (found == 0) say(sender, "No setting has \"" + text + "\" in its name.");
        if (found > 2 * ROWS) say(sender, "and " + (found - 2 * ROWS) + " more. Try a longer name.");
    }

    private static void get(CommandSender sender, SettingsFile file, String path) throws IOException {
        Option option = file.read().find(path);
        if (option == null) throw new IllegalArgumentException("There is no setting " + path + " in " + file.fileName() + ". Try /sugarcane find.");
        sender.sendMessage(Component.text(path, NamedTextColor.AQUA).append(Component.text(" = " + option.shown(), NamedTextColor.GRAY)));
        if (!option.help().isEmpty()) say(sender, option.help());
    }

    /** Saves a value and returns what to tell the player. */
    private static String change(CommandSender sender, SettingsFile file, String path, String value) throws IOException {
        SettingsFile.Change change = file.set(path, value);
        String text = path + " was " + change.before().value() + " and is now " + change.after().value() + ".";
        LOGGER.info("{} changed {} in {}: {} -> {}", sender.getName(), path, file.fileName(), change.before().value(), change.after().value());
        if (change.before().value().equals(change.after().value())) return path + " is already " + change.after().value() + ".";
        return text + (file.needsRestart(path) ? " It takes effect after a restart."
            : file.paper() ? " It is loaded. A few Paper settings are only read at startup, so restart if you see no difference."
            : " It is in effect now.");
    }

    private static void set(CommandSender sender, SettingsFile file, String path, String value) throws IOException {
        title(sender, change(sender, file, path, value));
    }

    private static void reload(CommandSender sender, SettingsFile... files) {
        for (SettingsFile file : files) {
            try {
                file.check(file.text());
                file.apply();
            } catch (IOException | RuntimeException ex) {
                LOGGER.warn("Cannot load {}", file.fileName(), ex);
                sender.sendMessage(Component.text(file.fileName() + " was not loaded, and the running settings stay. "
                    + SettingsFile.reason(ex), NamedTextColor.RED));
                continue;
            }
            title(sender, "Loaded " + (file.paper() ? "Paper's settings files" : file.fileName()));
        }
        say(sender, "Settings that are only read at startup still need a restart.");
    }

    private static void menu(CommandSender sender, @Nullable SettingsFile file, String path, @Nullable String notice) throws IOException {
        if (!(sender instanceof Player player)) {
            throw new IllegalArgumentException("The menu needs a player. From here, use /sugarcane find, get and set.");
        }
        player.showDialog(file == null ? SettingsMenu.home(notice) : SettingsMenu.page(file, path, notice));
    }

    private static void menuSet(CommandSender sender, SettingsFile file, String path, String value) throws IOException {
        String notice;
        try {
            notice = change(sender, file, path, value);
        } catch (IllegalArgumentException ex) {
            notice = ex.getMessage();
        }
        menu(sender, file, path, notice);
    }
}

package io.papermc.paper.sugarcane.admin;

import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import io.papermc.paper.sugarcane.admin.SettingsText.Kind;
import io.papermc.paper.sugarcane.admin.SettingsText.Option;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.jspecify.annotations.Nullable;

/**
 * The settings as a game menu. Every button runs an ordinary {@code /sugarcane} command, so the menu can do
 * nothing that the player could not type, and closing it leaves nothing behind.
 */
final class SettingsMenu {
    private static final int WIDTH = 300;
    private static final String INPUT = "value";

    private SettingsMenu() {
    }

    static Dialog home(@Nullable String notice) {
        List<ActionButton> buttons = new ArrayList<>();
        for (SettingsFile file : SettingsFile.values()) {
            buttons.add(button(Component.text(file.fileName()), Component.text(file.about), "sugarcane menu " + file.id()));
        }
        buttons.add(button(Component.text("Server status"), null, "sugarcane status"));
        buttons.add(button(Component.text("Busiest regions"), null, "sugarcane regions"));
        buttons.add(button(Component.text("Check for problems"), null, "sugarcane doctor"));
        return menu("Sugarcane", notice == null ? "Pick a settings file or a report." : notice, List.of(), buttons, null);
    }

    /** A file, one of its sections, or a single setting. */
    static Dialog page(SettingsFile file, String path, @Nullable String notice) throws IOException {
        SettingsText settings = file.read();
        Option option = settings.find(path);
        if (option != null) return edit(file, option, notice);

        String inside = path.isEmpty() ? "" : path + ".";
        Set<String> sections = new LinkedHashSet<>();
        List<ActionButton> buttons = new ArrayList<>();
        for (Option found : settings.options()) {
            if (!found.path().startsWith(inside)) continue;
            String rest = found.path().substring(inside.length());
            int dot = rest.indexOf('.');
            if (dot >= 0) {
                String section = rest.substring(0, dot);
                if (sections.add(section)) buttons.add(button(Component.text(title(section) + " >", NamedTextColor.AQUA), null, open(file, inside + section)));
            } else {
                buttons.add(button(Component.text(title(rest) + ": ").append(Component.text(cut(found.shown(), 24), NamedTextColor.YELLOW)),
                    found.help().isEmpty() ? null : Component.text(cut(found.help(), 400)), open(file, found.path())));
            }
        }
        if (buttons.isEmpty()) throw new IllegalArgumentException("There is no setting " + path + " in " + file.fileName() + ".");
        int up = path.lastIndexOf('.');
        String back = path.isEmpty() ? "sugarcane menu" : up < 0 ? "sugarcane menu " + file.id() : open(file, path.substring(0, up));
        return menu(path.isEmpty() ? file.fileName() : path, notice == null ? file.about : notice, List.of(), buttons, back);
    }

    private static Dialog edit(SettingsFile file, Option option, @Nullable String notice) {
        StringBuilder body = new StringBuilder(notice == null ? "" : notice + "\n\n");
        if (!option.help().isEmpty()) body.append(option.help()).append("\n\n");
        body.append("Now: ").append(cut(option.shown(), 600));
        if (file.needsRestart(option.path())) body.append("\nA change needs a restart.");
        List<DialogInput> inputs = List.of();
        List<ActionButton> buttons = new ArrayList<>();
        String set = "sugarcane menu set " + file.id() + " " + SugarcaneCommand.quoted(option.path()) + " ";
        if (option.secret()) {
            body.append("\nThis is a secret. Change it in the file.");
        } else if (option.kind() == Kind.LIST) {
            body.append("\nThis is a list. Change it in the file, then use /sugarcane reload.");
        } else if (option.kind() == Kind.BOOLEAN) {
            boolean on = Boolean.parseBoolean(option.value());
            buttons.add(button(Component.text(on ? "Turn off" : "Turn on"), null, set + !on));
        } else {
            inputs = List.of(DialogInput.text(INPUT, Component.text(title(option.name()))).width(WIDTH)
                .initial(option.value()).maxLength(Math.max(256, option.value().length())).build());
            buttons.add(ActionButton.builder(Component.text("Save")).width(WIDTH)
                .action(DialogAction.commandTemplate(set + "$(" + INPUT + ")")).build());
        }
        return menu(option.path(), body.toString(), inputs, buttons, option.section().isEmpty()
            ? "sugarcane menu " + file.id() : open(file, option.section()));
    }

    private static String open(SettingsFile file, String path) {
        return "sugarcane menu " + file.id() + " " + SugarcaneCommand.quoted(path);
    }

    private static ActionButton button(Component label, @Nullable Component tooltip, String command) {
        return ActionButton.builder(label).tooltip(tooltip).width(WIDTH)
            .action(DialogAction.staticAction(ClickEvent.runCommand("/" + command))).build();
    }

    private static Dialog menu(String title, String body, List<DialogInput> inputs, List<ActionButton> buttons, @Nullable String back) {
        ActionButton exit = back == null ? ActionButton.builder(Component.text("Close")).width(WIDTH).build()
            : button(Component.text("< Back"), null, back);
        // A menu needs a button of its own besides the way out.
        List<ActionButton> all = buttons.isEmpty() ? List.of(exit) : buttons;
        return Dialog.create(factory -> factory.empty()
            .base(DialogBase.builder(Component.text(title)).canCloseWithEscape(true).pause(false)
                .body(List.of(DialogBody.plainMessage(Component.text(body), 400))).inputs(inputs).build())
            .type(DialogType.multiAction(all, buttons.isEmpty() ? null : exit, all.size() > 6 ? 2 : 1)));
    }

    /** {@code guard-severity} becomes "Guard severity". Names that are ids stay as they are. */
    private static String title(String name) {
        if (name.indexOf(':') >= 0 || name.isEmpty()) return name;
        String words = name.replace('-', ' ');
        return Character.toUpperCase(words.charAt(0)) + words.substring(1);
    }

    private static String cut(String text, int length) {
        return text.length() <= length ? text : text.substring(0, length - 3) + "...";
    }
}

package io.papermc.paper.sugarcane.admin;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.Mark;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;
import org.yaml.snakeyaml.representer.Representer;

/** One settings file as text. Changing a value replaces only that value, so comments and layout stay as they were. */
final class SettingsText {
    private static final Set<String> YES = Set.of("true", "on", "yes");
    private static final Set<String> NO = Set.of("false", "off", "no");
    private static final int MAX_VALUE = 1000;

    enum Kind { BOOLEAN, INTEGER, DECIMAL, TEXT, LIST }

    record Option(String path, String value, Kind kind, String help, int from, int to, boolean quoted) {
        /** The part of the path before the last name, or an empty string at the top level. */
        String section() {
            int dot = this.path.lastIndexOf('.');
            return dot < 0 ? "" : this.path.substring(0, dot);
        }

        String name() {
            return this.path.substring(this.path.lastIndexOf('.') + 1);
        }

        /** Passwords and forwarding secrets are never shown, and never accepted in a command that gets logged. */
        boolean secret() {
            String name = this.name().toLowerCase(Locale.ROOT);
            return name.contains("secret") || name.contains("password") || name.contains("token");
        }

        String shown() {
            return this.secret() ? "(hidden)" : this.value;
        }
    }

    private final String text;
    private final List<Option> options = new ArrayList<>();

    private SettingsText(String text) {
        this.text = text;
    }

    static SettingsText parse(String text) {
        SettingsText result = new SettingsText(text);
        LoaderOptions loader = new LoaderOptions();
        DumperOptions dumper = new DumperOptions();
        Node root = new Yaml(new SafeConstructor(loader), new Representer(dumper), dumper, loader).compose(new StringReader(text));
        if (root instanceof MappingNode mapping) result.collect(mapping, "", text.split("\n", -1));
        return result;
    }

    private void collect(MappingNode mapping, String prefix, String[] lines) {
        for (NodeTuple tuple : mapping.getValue()) {
            if (!(tuple.getKeyNode() instanceof ScalarNode key)) continue;
            // Paper keeps its own file version here.
            if (prefix.isEmpty() && key.getValue().equals("_version")) continue;
            String path = prefix.isEmpty() ? key.getValue() : prefix + "." + key.getValue();
            String help = help(lines, key.getStartMark().getLine());
            Node value = tuple.getValueNode();
            if (value instanceof MappingNode section) {
                this.collect(section, path, lines);
            } else if (value instanceof SequenceNode list) {
                List<String> items = new ArrayList<>();
                for (Node item : list.getValue()) items.add(item instanceof ScalarNode scalar ? scalar.getValue() : "...");
                this.options.add(new Option(path, items.toString(), Kind.LIST, help, 0, 0, false));
            } else if (value instanceof ScalarNode scalar) {
                this.options.add(new Option(path, scalar.getValue(), kind(scalar.getTag()), help,
                    this.offset(scalar.getStartMark()), this.offset(scalar.getEndMark()),
                    scalar.getScalarStyle() != DumperOptions.ScalarStyle.PLAIN));
            }
        }
    }

    // Marks count characters the way people do, so anything outside the basic plane is one step there and two here.
    private int offset(Mark mark) {
        return this.text.offsetByCodePoints(0, mark.getIndex());
    }

    private static Kind kind(Tag tag) {
        if (tag.equals(Tag.BOOL)) return Kind.BOOLEAN;
        if (tag.equals(Tag.INT)) return Kind.INTEGER;
        return tag.equals(Tag.FLOAT) ? Kind.DECIMAL : Kind.TEXT;
    }

    /** The comment lines right above a setting. */
    private static String help(String[] lines, int line) {
        int first = line;
        while (first > 0 && lines[first - 1].strip().startsWith("#")) first--;
        StringBuilder help = new StringBuilder();
        for (int i = first; i < line; i++) {
            String comment = lines[i].strip().substring(1).strip();
            // The file's own introduction can sit above the first setting.
            if (comment.isEmpty() && first == 0) {
                help.setLength(0);
                continue;
            }
            if (!help.isEmpty()) help.append(comment.isEmpty() || comment.startsWith("- ") ? '\n' : ' ');
            help.append(comment);
        }
        return help.toString().strip();
    }

    List<Option> options() {
        return List.copyOf(this.options);
    }

    @Nullable Option find(String path) {
        for (Option option : this.options) {
            if (option.path().equals(path)) return option;
        }
        return null;
    }

    /**
     * The whole file with one value replaced.
     *
     * @param words also accept a word such as {@code default} for a number, which some Paper settings use
     * @throws IllegalArgumentException with a message for the person who typed the value
     */
    String with(Option option, String input, boolean words) {
        String value = input.strip();
        if (option.secret()) throw new IllegalArgumentException("This is a secret, and commands are logged. Change it in the file.");
        if (value.length() > MAX_VALUE || value.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("That value is too long or has characters that don't fit on one line.");
        }
        String written = switch (option.kind()) {
            case BOOLEAN -> {
                String lower = value.toLowerCase(Locale.ROOT);
                if (YES.contains(lower)) yield "true";
                if (NO.contains(lower)) yield "false";
                throw new IllegalArgumentException("This setting is true or false.");
            }
            case INTEGER, DECIMAL -> number(option.kind(), value, words);
            case TEXT -> option.quoted() || value.equals("null") || !value.matches("-?[A-Za-z0-9_+][A-Za-z0-9_.+-]*")
                ? quote(value) : value;
            case LIST -> throw new IllegalArgumentException("This setting is a list. Change it in the file, then use /sugarcane reload.");
        };
        // An empty value has no width, so it needs its own space after the colon.
        String space = option.from() == option.to() && option.from() > 0 && this.text.charAt(option.from() - 1) == ':' ? " " : "";
        String changed = this.text.substring(0, option.from()) + space + written + this.text.substring(option.to());
        this.checkOnly(option, changed);
        return changed;
    }

    private static String number(Kind kind, String value, boolean words) {
        try {
            if (kind == Kind.INTEGER) return Long.toString(Long.parseLong(value));
            double number = Double.parseDouble(value);
            if (Double.isFinite(number) && value.matches("[+-]?[0-9.]+")) return Double.toString(number);
        } catch (NumberFormatException ignored) {
            if (words && value.matches("[a-z][a-z-]*")) return value;
        }
        throw new IllegalArgumentException(kind == Kind.INTEGER ? "This setting is a whole number." : "This setting is a number.");
    }

    private static String quote(String value) {
        return '"' + value.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }

    /** Reads the new text back. Nothing except the one value may have changed. */
    private void checkOnly(Option option, String changed) {
        List<Option> after = parse(changed).options;
        boolean same = after.size() == this.options.size();
        for (int i = 0; same && i < after.size(); i++) {
            Option before = this.options.get(i);
            same = before.path().equals(after.get(i).path())
                && (before.path().equals(option.path()) || before.value().equals(after.get(i).value()));
        }
        if (!same) throw new IllegalArgumentException("That value would change other settings in the file, so nothing was saved.");
    }
}

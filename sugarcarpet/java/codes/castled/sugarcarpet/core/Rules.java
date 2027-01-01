package codes.castled.sugarcarpet.core;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class Rules {
    public record Definition(String initial, String help, int maximum) {
        public List<String> suggestions() {
            return maximum == 0 ? List.of("true", "false") : List.of("1", "12", "24", "64");
        }

        public String parse(String value) {
            if (maximum == 0) {
                if ("true".equalsIgnoreCase(value)) return "true";
                if ("false".equalsIgnoreCase(value)) return "false";
                throw new IllegalArgumentException("Use true or false.");
            }
            try {
                int number = Integer.parseInt(value);
                if (number >= 1 && number <= maximum) return Integer.toString(number);
            } catch (NumberFormatException ignored) {
                // Same message for a malformed value and one outside the allowed range.
            }
            throw new IllegalArgumentException("Use a number from 1 to " + maximum + ".");
        }
    }

    private final Map<String, Definition> definitions = new LinkedHashMap<>();
    private final Map<String, String> current = new ConcurrentHashMap<>();

    public Rules(boolean nativeHooks) {
        add("explosionNoBlockDamage", "Keep blocks intact during explosions.");
        add("xpNoCooldown", "Remove the delay between XP orb pickups.");
        add("hopperCounters", "Consume and count items pushed into wool by hoppers.");
        if (nativeHooks) {
            definitions.put("pushLimit", new Definition("12", "Maximum number of blocks moved by one piston.", 64));
            add("movableBlockEntities", "Move closed barrels, hoppers, droppers and dispensers with pistons.");
            add("tntDoNotUpdate", "Do not prime TNT on placement next to existing power.");
        }
        definitions.forEach((name, rule) -> current.put(name, rule.initial()));
    }

    private void add(String name, String help) {
        definitions.put(name, new Definition("false", help, 0));
    }

    public boolean enabled(String key) { return "true".equals(current.get(key)); }
    public Map<String, String> values() { return Map.copyOf(current); }
    public Map<String, Definition> definitions() { return Collections.unmodifiableMap(definitions); }
    public String get(String name) { return current.get(name); }

    public String set(String key, String value) {
        Definition rule = definitions.get(key);
        if (rule == null) throw new IllegalArgumentException("Unsupported rule " + key + ".");
        String parsed = rule.parse(value);
        current.put(key, parsed);
        return parsed;
    }
}

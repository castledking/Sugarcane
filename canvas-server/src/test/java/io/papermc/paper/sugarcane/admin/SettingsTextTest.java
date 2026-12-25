package io.papermc.paper.sugarcane.admin;

import io.papermc.paper.sugarcane.admin.SettingsText.Kind;
import io.papermc.paper.sugarcane.admin.SettingsText.Option;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Normal
class SettingsTextTest {
    private static final String FILE = """
        # Introduction to the file \uD83C\uDF3F
        #
        # First help line
        # second line
        enabled: false
        _version: 3
        limits:
           # How many
           count: 5
           speed: 0.5
           mode: "FAST"
           word: default
           empty:
           names:
           - one
           - two
           minecraft:elytra: 7
        proxy:
           secret: 'hunter2'
        """;
    private final SettingsText settings = SettingsText.parse(FILE);

    private Option option(String path) {
        Option option = this.settings.find(path);
        if (option == null) throw new AssertionError(path);
        return option;
    }

    private String set(String path, String value) {
        return this.settings.with(this.option(path), value, false);
    }

    @Test
    void readsOptionsWithTheirHelp() {
        assertEquals(Kind.BOOLEAN, this.option("enabled").kind());
        assertEquals("First help line second line", this.option("enabled").help());
        assertEquals("How many", this.option("limits.count").help());
        assertEquals("", this.option("limits.speed").help());
        assertEquals("[one, two]", this.option("limits.names").value());
        assertEquals("limits", this.option("limits.count").section());
        assertEquals("7", this.option("limits.minecraft:elytra").value());
        assertNull(this.settings.find("_version"));
        assertNull(this.settings.find("limits"));
    }

    @Test
    void changesOnlyTheOneValue() {
        assertEquals(FILE.replace("count: 5", "count: 12"), this.set("limits.count", " 12 "));
        assertEquals(FILE.replace("enabled: false", "enabled: true"), this.set("enabled", "ON"));
        assertEquals(FILE.replace("\"FAST\"", "\"slow \\\"x\\\" # \\\\\""), this.set("limits.mode", "slow \"x\" # \\"));
        assertEquals(FILE.replace("word: default", "word: 3"), this.set("limits.word", "3"));
        assertEquals(FILE.replace("word: default", "word: \"a: b\""), this.set("limits.word", "a: b"));
        assertEquals(FILE.replace("empty:", "empty: x"), this.set("limits.empty", "x"));
        assertEquals("slow \"x\" # \\", SettingsText.parse(this.set("limits.mode", "slow \"x\" # \\")).find("limits.mode").value());
    }

    @Test
    void refusesValuesOfTheWrongKind() {
        for (String[] bad : new String[][] {{"enabled", "maybe"}, {"limits.count", "2.5"}, {"limits.count", "many"},
            {"limits.speed", "NaN"}, {"limits.speed", "1e999"}, {"limits.names", "three"}, {"limits.mode", "a\nb: c"}}) {
            assertThrows(IllegalArgumentException.class, () -> this.set(bad[0], bad[1]), bad[0] + "=" + bad[1]);
        }
        assertTrue(this.settings.with(this.option("limits.count"), "default", true).contains("count: default"));
    }

    @Test
    void neverShowsOrTakesSecrets() {
        assertEquals("(hidden)", this.option("proxy.secret").shown());
        assertEquals("5", this.option("limits.count").shown());
        String message = assertThrows(IllegalArgumentException.class, () -> this.set("proxy.secret", "new")).getMessage();
        assertFalse(message.contains("hunter2"));
    }
}

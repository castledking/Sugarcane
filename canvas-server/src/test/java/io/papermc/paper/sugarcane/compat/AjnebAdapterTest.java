package io.papermc.paper.sugarcane.compat;

import io.papermc.paper.plugin.configuration.PluginMeta;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Normal
class AjnebAdapterTest {
    @Test
    void gatesOnPluginFingerprintAndPackage() {
        PluginMeta kits = mock(PluginMeta.class);
        when(kits.getName()).thenReturn("PlayerKits2");
        PluginMeta codex = mock(PluginMeta.class);
        when(codex.getName()).thenReturn("Codex");
        String pin = "bd8e2dbafa1bcc340bae7b331525ab57d582b5fb6343676d670c29a2e5265a22";
        String menu = "ajneb97/managers/InventoryManager.class";
        AjnebAdapter.review(codex, pin);
        AjnebAdapter.review(kits, "0".repeat(64));
        assertFalse(AjnebAdapter.applies(kits, "pk/" + menu));
        assertFalse(AjnebAdapter.applies(codex, "cx/" + menu));
        AjnebAdapter.review(kits, pin);
        AjnebAdapter.review(codex, "ebf5dcb73a5af39300f7aa8a31999b822f916174612371793abaa1ac900cf78a");
        assertTrue(AjnebAdapter.applies(kits, "pk/" + menu));
        assertTrue(AjnebAdapter.applies(codex, "cx/" + menu));
        assertFalse(AjnebAdapter.applies(kits, "cx/" + menu));
        assertFalse(AjnebAdapter.applies(codex, "pk/" + menu));
        assertFalse(AjnebAdapter.applies(kits, "pk/ajneb97/database/MySQLConnection.class"));
    }

    @Test
    void onlyExactStockExperienceActionForThisRecipient() {
        String action = "console_command: xp give %player% 50";
        assertTrue(AjnebAdapter.stockReward(action, "xp give FieldTest 50", "FieldTest"));
        assertFalse(AjnebAdapter.stockReward(action, "xp give RidgeTest 50", "FieldTest"));
        assertFalse(AjnebAdapter.stockReward(action, "xp give FieldTest 500", "FieldTest"));
        assertFalse(AjnebAdapter.stockReward(action, "xp give FieldTest 50 levels", "FieldTest"));
        assertFalse(AjnebAdapter.stockReward("console_command: %placeholder%", "xp give FieldTest 50", "FieldTest"));
        assertFalse(AjnebAdapter.stockReward("console_command: xp give FieldTest 50", "xp give FieldTest 50", "FieldTest"));
    }
}

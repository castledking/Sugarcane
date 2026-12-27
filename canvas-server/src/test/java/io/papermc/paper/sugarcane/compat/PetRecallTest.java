package io.papermc.paper.sugarcane.compat;

import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

@Normal
public class PetRecallTest {
    @Test
    void resultMessagesMatchTheStockOutcomes() {
        assertEquals("sendTeleportSuccess", PetRecall.resultMessage(false, true, false));
        assertEquals("sendTeleportNoTarget", PetRecall.resultMessage(false, false, false));
        assertEquals("sendTeleportFailed", PetRecall.resultMessage(false, true, true));
        assertEquals("sendWorldChangeSuccess", PetRecall.resultMessage(true, true, false));
        assertNull(PetRecall.resultMessage(true, false, false));
        assertEquals("sendWorldChangeFailed", PetRecall.resultMessage(true, false, true));
    }
}

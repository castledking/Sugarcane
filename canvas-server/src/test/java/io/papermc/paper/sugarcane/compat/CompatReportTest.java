package io.papermc.paper.sugarcane.compat;

import java.util.List;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Normal
class CompatReportTest {
    @BeforeEach
    @AfterEach
    void clear() {
        CompatReport.clear();
    }

    @Test
    void groupsOneProblemAndSortsByCount() {
        CompatReport.refused("Quiet", "schedule", "missing owner");
        CompatReport.refused("Busy", "spawn target=chunk/1/2", "off its owner in a.B$$Lambda/0x00000000af01");
        CompatReport.refused("Busy", "spawn target=chunk/3/4", "off its owner in a.B$$Lambda/0x00000000af02");
        List<CompatReport.Refusal> rows = CompatReport.refusals();
        assertEquals(2, rows.size());
        assertEquals("Busy", rows.getFirst().plugin());
        assertEquals("spawn target", rows.getFirst().operation());
        assertEquals("off its owner in a.B (lambda)", rows.getFirst().reason());
        assertEquals(2, rows.getFirst().count());
        assertTrue(!rows.getFirst().last().isBefore(rows.getFirst().first()));
    }

    @Test
    void staysSmallWhenEveryRefusalIsDifferent() {
        for (int i = 0; i < CompatReport.LIMIT + 5; i++) CompatReport.refused("Loud", "schedule", "reason " + i);
        assertEquals(CompatReport.LIMIT, CompatReport.refusals().size());
        assertEquals(5, CompatReport.untracked());
        CompatReport.clear();
        assertTrue(CompatReport.refusals().isEmpty());
        assertEquals(0, CompatReport.untracked());
    }
}

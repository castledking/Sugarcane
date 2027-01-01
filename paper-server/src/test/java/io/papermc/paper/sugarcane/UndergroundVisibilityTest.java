package io.papermc.paper.sugarcane;

import java.util.BitSet;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Normal
public class UndergroundVisibilityTest {
    @Test
    public void furnishingAndStorage() {
        for (final String name : new String[] {"crafting_table", "enchanting_table", "dispenser", "chest", "trapped_chest",
            "shulker_box", "blue_shulker_box", "bookshelf", "chiseled_bookshelf", "barrel", "hopper", "smoker",
            "oak_planks", "pale_oak_wood", "stripped_mangrove_log", "spruce_trapdoor", "crimson_hyphae",
            "bamboo_mosaic", "white_bed", "copper_door", "comparator", "redstone_wire", "sticky_piston"}) {
            assertTrue(BuildingBlocks.matches(name), name);
        }
    }

    @Test
    public void dungeonAndTrialChamber() {
        for (final String name : new String[] {"cobblestone", "mossy_cobblestone", "spawner", "trial_spawner", "vault",
            "copper_grate", "waxed_oxidized_copper_bulb", "waxed_cut_copper", "polished_tuff", "tuff_bricks",
            "chiseled_tuff", "chiseled_tuff_bricks", "decorated_pot", "stone_bricks", "iron_bars"}) {
            assertTrue(BuildingBlocks.matches(name), name);
        }
    }

    @Test
    public void selectiveModeLeavesNaturalTerrainAndOresToPaper() {
        for (final String name : new String[] {"stone", "deepslate", "air", "water", "lava", "cave_air", "tuff", "netherrack",
            "end_stone", "copper_ore", "deepslate_copper_ore", "diamond_ore", "dirt", "sand", "gravel"}) {
            assertFalse(BuildingBlocks.matches(name), name);
        }
    }

    @Test
    public void adjacentNibblesAreIndependentAndSourceIsUnchanged() {
        final byte[] source = new byte[2048];
        source[0] = (byte) 0xBA;
        source[2047] = (byte) 0xDC;
        final BitSet seen = new BitSet();
        seen.set(8192);
        seen.set(8192 + 4095);
        final byte[] expected = new byte[2048];
        expected[0] = 0x0A;
        expected[2047] = (byte) 0xD0;
        assertArrayEquals(expected, UndergroundLight.project(source, seen, 8192));
        assertEquals(0xBA, source[0] & 0xFF);
        assertEquals(0xDC, source[2047] & 0xFF);
        assertNull(UndergroundLight.project(source, seen, 4096));
        assertNull(UndergroundLight.project(source, seen, 12288));
    }

    @Test
    public void lightLayerIndicesIncludePadding() {
        final BitSet visible = new BitSet();
        visible.set(4095);
        visible.set(8192);
        assertFalse(UndergroundLight.hasVisibleCell(visible, 0));
        assertTrue(UndergroundLight.hasVisibleCell(visible, 1));
        assertFalse(UndergroundLight.hasVisibleCell(visible, 2));
        assertTrue(UndergroundLight.hasVisibleCell(visible, 3));
        assertFalse(UndergroundLight.hasVisibleCell(visible, 4));
    }

    @Test
    public void visibleDarkCellsDoNotDiscloseAdjacentLight() {
        final byte[] source = new byte[2048];
        source[10] = (byte) 0xF0;
        final BitSet seen = new BitSet();
        seen.set(20);
        assertNull(UndergroundLight.project(source, seen, 0));
    }
}

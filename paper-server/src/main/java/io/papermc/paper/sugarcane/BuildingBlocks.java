package io.papermc.paper.sugarcane;

import java.util.Set;

/** Vanilla construction and structure families. Evaluated once per block at world startup. */
final class BuildingBlocks {
    private static final Set<String> MATERIALS = Set.of(
        "crafting_table", "bookshelf", "chiseled_bookshelf", "enchanting_table", "cartography_table",
        "fletching_table", "smithing_table", "loom", "stonecutter", "grindstone", "anvil", "chipped_anvil",
        "damaged_anvil", "composter", "cauldron", "water_cauldron", "lava_cauldron", "powder_snow_cauldron",
        "scaffolding", "ladder", "chain", "iron_chain", "iron_bars", "iron_block", "gold_block", "diamond_block",
        "emerald_block", "netherite_block", "lapis_block", "redstone_block", "coal_block", "hay_block", "bone_block",
        "dried_kelp_block", "bamboo_block", "stripped_bamboo_block", "bamboo_mosaic", "sponge", "wet_sponge",
        "smooth_stone", "cobblestone", "mossy_cobblestone", "cobbled_deepslate", "bricks", "packed_mud",
        "polished_andesite", "polished_diorite", "polished_granite", "polished_deepslate", "polished_blackstone",
        "gilded_blackstone", "polished_tuff", "chiseled_tuff", "chiseled_deepslate", "chiseled_stone_bricks",
        "obsidian", "crying_obsidian", "nether_portal", "end_portal_frame", "smooth_basalt", "calcite",
        "tinted_glass", "glass", "glass_pane", "terracotta", "quartz_block", "quartz_pillar", "smooth_quartz",
        "chiseled_quartz_block", "purpur_block", "purpur_pillar", "prismarine", "dark_prismarine", "sea_lantern",
        "glowstone", "shroomlight", "lantern", "soul_lantern", "torch", "candle", "light", "tripwire", "tripwire_hook",
        "piston", "sticky_piston", "piston_head", "observer", "target", "lever", "comparator", "repeater", "redstone_wire", "redstone_lamp",
        "slime_block", "honey_block", "rail", "hopper", "barrel", "furnace", "smoker", "dispenser", "dropper",
        "brewing_stand", "crafter", "beacon", "lectern", "shulker_box", "chest", "trapped_chest", "ender_chest",
        "spawner", "trial_spawner", "vault", "heavy_core", "decorated_pot", "flower_pot", "suspicious_sand",
        "suspicious_gravel", "respawn_anchor", "lodestone", "cake", "farmland", "dirt_path", "wheat", "carrots",
        "potatoes", "beetroots", "nether_wart", "sugar_cane", "cocoa", "melon_stem", "pumpkin_stem"
    );

    private static final String[] SUFFIXES = {
        "_log", "_wood", "_stem", "_hyphae", "_planks", "_stairs", "_slab", "_wall", "_fence", "_fence_gate",
        "_door", "_trapdoor", "_button", "_pressure_plate", "_rail", "_bed", "_wool", "_carpet", "_banner",
        "_shulker_box", "_sign", "_shelf", "_bricks", "_tiles", "_concrete", "_concrete_powder", "_glass",
        "_glass_pane", "_terracotta", "_torch", "_lantern", "_froglight", "_candle", "_bars", "_chain", "_anvil"
    };

    private BuildingBlocks() {
    }

    static boolean matches(final String name) {
        if (MATERIALS.contains(name) || name.startsWith("potted_") || name.contains("tuff_brick")
            || (name.contains("copper") && !name.endsWith("_ore"))) {
            return true;
        }
        for (final String suffix : SUFFIXES) {
            if (name.endsWith(suffix)) return true;
        }
        return false;
    }
}

package io.papermc.paper.inventory.recipe;

import java.util.List;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import org.bukkit.support.environment.VanillaFeature;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@VanillaFeature
class SugarcaneShapelessTest {
    private static boolean matches(Ingredient first, Ingredient second, Item left, Item right) {
        var recipe = new ShapelessRecipe(new Recipe.CommonInfo(true),
            new CraftingRecipe.CraftingBookInfo(CraftingBookCategory.MISC, ""),
            new ItemStackTemplate(Items.DIAMOND), List.of(first, second));
        return recipe.matches(CraftingInput.of(2, 1, List.of(new ItemStack(left), new ItemStack(right))), null);
    }

    @Test
    void overlappingChoicesKeepTheNarrowSlotAvailable() {
        Ingredient either = Ingredient.of(Items.STONE, Items.DIRT);
        Ingredient stone = Ingredient.of(Items.STONE);
        assertTrue(matches(either, stone, Items.STONE, Items.DIRT));
        assertTrue(matches(either, stone, Items.DIRT, Items.STONE));
        assertTrue(matches(stone, either, Items.DIRT, Items.STONE));
        assertFalse(matches(either, stone, Items.DIRT, Items.DIRT));
    }

    @Test
    void singletonRecipeStillRequiresBothItems() {
        Ingredient stone = Ingredient.of(Items.STONE);
        assertTrue(matches(stone, stone, Items.STONE, Items.STONE));
        assertFalse(matches(stone, stone, Items.STONE, Items.DIRT));
    }
}

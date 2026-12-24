package io.papermc.paper.inventory.recipe;

import java.util.List;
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

/** "Stone or dirt" next to "stone": stone must not be used up by the first ingredient when only the second one needs it. */
@VanillaFeature
class OverlappingIngredientsTest {

    private static boolean matches(final ItemStack... grid) {
        final ShapelessRecipe recipe = new ShapelessRecipe(
            new Recipe.CommonInfo(true),
            new CraftingRecipe.CraftingBookInfo(CraftingBookCategory.MISC, ""),
            new ItemStackTemplate(Items.DIAMOND),
            List.of(Ingredient.of(Items.STONE, Items.DIRT), Ingredient.of(Items.STONE))
        );
        return recipe.matches(CraftingInput.of(grid.length, 1, List.of(grid)), null);
    }

    @Test
    void matchesInEveryOrder() {
        assertTrue(matches(new ItemStack(Items.DIRT), new ItemStack(Items.STONE)));
        assertTrue(matches(new ItemStack(Items.STONE), new ItemStack(Items.DIRT)));
        assertTrue(matches(new ItemStack(Items.STONE), new ItemStack(Items.STONE)));
    }

    @Test
    void needsTheStone() {
        assertFalse(matches(new ItemStack(Items.DIRT), new ItemStack(Items.DIRT)));
    }
}

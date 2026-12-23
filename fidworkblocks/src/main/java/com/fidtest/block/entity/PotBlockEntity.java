package com.fidtest.block.entity;

import com.fidtest.integration.FdCookingCompat;
import com.fidtest.recipe.ApplianceType;
import com.fidtest.recipe.CookingRecipe;
import com.fidtest.recipe.CookingRecipeInput;
import com.fidtest.recipe.ModRecipeTypes;
import com.fidtest.registration.ModBlockEntities;
import com.fidtest.screen.CookingMenu;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.block.state.BlockState;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

public class PotBlockEntity extends AbstractCookingBlockEntity {

    private static final int INGREDIENT_SLOTS = 6;
    private static final int CONTAINER_INPUT_SLOT = 6;
    private static final int OUTPUT_SLOT = ApplianceType.POT.getOutputSlot();
    private static final int CACHE_SLOT_COUNT = INGREDIENT_SLOTS + 2; // 槽 0-5（食材）+ 槽 6（容器）+ 输出槽

    @Nullable
    private RecipeHolder<CookingRecipe> potCachedRecipe;
    private boolean potRecipeCacheValid = false;
    private int potCachedHeatLevel = -1;
    @Nullable
    private RecipeManager potCachedRecipeManager = null;
    @Nullable
    private ItemStack[] potCachedSlots = null;

    public PotBlockEntity(BlockPos pos, BlockState blockState) {
        super(ModBlockEntities.POT.get(), pos, blockState, ApplianceType.POT);
    }

    @Nullable
    @Override
    public AbstractContainerMenu createMenu(int id, Inventory inv, Player player) {
        return new CookingMenu(id, inv, this);
    }

    @Override
    protected void invalidateRecipeCache() {
        super.invalidateRecipeCache();
        potRecipeCacheValid = false;
        potCachedRecipe = null;
        potCachedHeatLevel = -1;
        potCachedRecipeManager = null;
        potCachedSlots = null;
    }

    private boolean isPotCacheMatching(RecipeManager recipeManager) {
        if (!potRecipeCacheValid || potCachedRecipeManager != recipeManager || potCachedHeatLevel != getHeatLevel()) {
            return false;
        }
        if (potCachedSlots == null || potCachedSlots.length != CACHE_SLOT_COUNT) {
            return false;
        }
        for (int i = 0; i < INGREDIENT_SLOTS; i++) {
            if (!stacksMatch(potCachedSlots[i], getStackInSlot(i))) {
                return false;
            }
        }
        if (!stacksMatch(potCachedSlots[INGREDIENT_SLOTS], getStackInSlot(CONTAINER_INPUT_SLOT))) {
            return false;
        }
        return stacksMatch(potCachedSlots[INGREDIENT_SLOTS + 1], getStackInSlot(OUTPUT_SLOT));
    }

    private void storePotCache(RecipeManager recipeManager, @Nullable RecipeHolder<CookingRecipe> recipe) {
        if (potCachedSlots == null || potCachedSlots.length != CACHE_SLOT_COUNT) {
            potCachedSlots = new ItemStack[CACHE_SLOT_COUNT];
        }
        for (int i = 0; i < INGREDIENT_SLOTS; i++) {
            ItemStack s = getStackInSlot(i);
            potCachedSlots[i] = s.isEmpty() ? ItemStack.EMPTY : s.copy();
        }
        ItemStack container = getStackInSlot(CONTAINER_INPUT_SLOT);
        potCachedSlots[INGREDIENT_SLOTS] = container.isEmpty() ? ItemStack.EMPTY : container.copy();
        ItemStack output = getStackInSlot(OUTPUT_SLOT);
        potCachedSlots[INGREDIENT_SLOTS + 1] = output.isEmpty() ? ItemStack.EMPTY : output.copy();
        potCachedRecipe = recipe;
        potCachedHeatLevel = getHeatLevel();
        potCachedRecipeManager = recipeManager;
        potRecipeCacheValid = true;
    }

    @Nullable
    @Override
    protected RecipeHolder<CookingRecipe> findMatchingRecipe() {
        if (getLevel() == null || getLevel().isClientSide) return null;

        RecipeManager recipeManager = ((ServerLevel) getLevel()).getRecipeManager();
        if (isPotCacheMatching(recipeManager)) {
            return potCachedRecipe;
        }

        List<ItemStack> ingredientItems = new ArrayList<>(INGREDIENT_SLOTS);
        for (int i = 0; i < INGREDIENT_SLOTS; i++) {
            ingredientItems.add(getStackInSlot(i));
        }

        CookingRecipeInput input = new CookingRecipeInput(ingredientItems);
        if (input.isEmpty()) {
            storePotCache(recipeManager, null);
            return null;
        }

// 1. 优先匹配自己的配方（只用槽 0-5）
        List<RecipeHolder<CookingRecipe>> ownRecipes =
                recipeManager.getAllRecipesFor(ModRecipeTypes.COOKING.get());

        for (RecipeHolder<CookingRecipe> holder : ownRecipes) {
            CookingRecipe recipe = holder.value();
            String app = recipe.getAppliance();
            if (!app.isEmpty() && !app.equals("pot")) continue;
            if (recipe.matches(input, getLevel()) && canCook(recipe)) {
                storePotCache(recipeManager, holder);
                return holder;
            }
        }

// 2. 回退匹配 FD 配方
        RecipeHolder<CookingRecipe> fdMatch = findFdRecipe(recipeManager, ingredientItems);
        storePotCache(recipeManager, fdMatch);
        return fdMatch;
    }

    @SuppressWarnings("unchecked")
    @Nullable
    private RecipeHolder<CookingRecipe> findFdRecipe(RecipeManager recipeManager, List<ItemStack> ingredientItems) {
        RecipeType<?> fdType = FdCookingCompat.getCookingType();
        if (fdType == null) return null;

        List<ItemStack> nonEmpty = new ArrayList<>();
        for (ItemStack s : ingredientItems) {
            if (!s.isEmpty()) nonEmpty.add(s.copy());
        }
        if (nonEmpty.isEmpty()) return null;

        List<RecipeHolder<?>> fdRecipes;
        try {
            fdRecipes = recipeManager.getAllRecipesFor((RecipeType) fdType);
        } catch (Exception e) {
            return null;
        }

        for (RecipeHolder<?> holder : fdRecipes) {
            Recipe<?> recipe = holder.value();
            try {
                if (!manualMatchIngredients(recipe, nonEmpty)) {
                    continue;
                }

                ItemStack fdContainer = FdCookingCompat.readOutputContainer(recipe);
                if (!fdContainer.isEmpty()) {
                    ItemStack ourContainer = getStackInSlot(CONTAINER_INPUT_SLOT);
                    if (ourContainer.isEmpty() || !ItemStack.isSameItem(ourContainer, fdContainer)) {
                        continue;
                    }
                }

                ItemStack fdResult = recipe.getResultItem(getLevel().registryAccess());
                int fdCookTime = FdCookingCompat.readCookTime(recipe);
                float fdExp = FdCookingCompat.readExperience(recipe);

                CookingRecipe wrapped = new CookingRecipe(
                        "pot",
                        recipe.getIngredients(),
                        fdResult,
                        fdContainer.isEmpty() ? java.util.Optional.empty() : java.util.Optional.of(fdContainer),
                        fdCookTime,
                        fdExp,
                        1
                );

                return new RecipeHolder<>(holder.id(), wrapped);
            } catch (Exception ignored) {}
        }
        return null;
    }

    private boolean manualMatchIngredients(Recipe<?> recipe, List<ItemStack> inputs) {
        List<Ingredient> ingredients = recipe.getIngredients();
        if (ingredients.isEmpty()) return false;
        if (inputs.size() != ingredients.size()) return false;

        List<Ingredient> remaining = new ArrayList<>(ingredients);
        for (ItemStack stack : inputs) {
            boolean matched = false;
            for (int j = 0; j < remaining.size(); j++) {
                if (remaining.get(j).test(stack)) {
                    remaining.remove(j);
                    matched = true;
                    break;
                }
            }
            if (!matched) return false;
        }
        return remaining.isEmpty();
    }

    @Override
    protected void cookRecipe(CookingRecipe recipe) {
// 先复制一份输入（含 NBT），供产物继承 filling——必须在消耗输入之前
        List<ItemStack> inputItems = new ArrayList<>();
        for (int i = 0; i < INGREDIENT_SLOTS; i++) inputItems.add(getStackInSlot(i).copy());

        List<Ingredient> remaining = new ArrayList<>(recipe.getIngredients());
        for (int i = 0; i < INGREDIENT_SLOTS; i++) {
            ItemStack s = getStackInSlot(i);
            if (s.isEmpty()) continue;
            for (int j = 0; j < remaining.size(); j++) {
                if (remaining.get(j).test(s)) {
                    s.shrink(1);
                    remaining.remove(j);
                    break;
                }
            }
        }

        if (recipe.getContainer().isPresent() && !recipe.getContainer().get().isEmpty()) {
            ItemStack containerSlot = getStackInSlot(CONTAINER_INPUT_SLOT);
            if (!containerSlot.isEmpty()) {
                containerSlot.shrink(1);
            }
        }

        ItemStack result = recipe.getCookedResult(inputItems);
        ItemStack outSlot = getStackInSlot(OUTPUT_SLOT);
        if (outSlot.isEmpty()) {
            setStackInSlot(OUTPUT_SLOT, result);
        } else {
            outSlot.grow(result.getCount());
        }

        if (recipe.getExperience() > 0 && getLevel() != null && !getLevel().isClientSide) {
            ExperienceOrb.award((ServerLevel) getLevel(), getBlockPos().getCenter(), (int) recipe.getExperience());
        }
        invalidateRecipeCache();
    }
}

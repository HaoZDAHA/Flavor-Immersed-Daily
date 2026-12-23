package com.fidtest.integration;

import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

// 农夫乐事烹饪锅（farmersdelight:cooking）配方兼容工具。
// 农夫乐事及其附属模组通过该配方类型注册烹饪锅配方，这里用反射读取，
// 供本模组锅内配方的 JEI/EMI 展示共用（两侧同源，保证同步）。
// 未安装农夫乐事（或配方结构不匹配）时全部安全降级为空。
public final class FdCookingCompat {

// 一条烹饪锅配方。
    public record Cooking(ResourceLocation id, List<Ingredient> ingredients, ItemStack result,
                          ItemStack container, int cookTime, float experience) {}

    private record CachedMethods(@Nullable Method getCookTime,
                                 @Nullable Method getExperience,
                                 @Nullable Method getOutputContainer) {}

    private static final ConcurrentHashMap<Class<?>, CachedMethods> METHOD_CACHE = new ConcurrentHashMap<>();

    private static volatile boolean checked = false;
    @Nullable
    private static volatile RecipeType<?> cookingType = null;

    private FdCookingCompat() {}

    private static CachedMethods getCachedMethods(Class<?> clazz) {
        return METHOD_CACHE.computeIfAbsent(clazz, c -> new CachedMethods(
                findNoArgMethod(c, "getCookTime"),
                findNoArgMethod(c, "getExperience"),
                findNoArgMethod(c, "getOutputContainer")
        ));
    }

    @Nullable
    private static Method findNoArgMethod(Class<?> clazz, String name) {
        try {
            return clazz.getMethod(name);
        } catch (NoSuchMethodException | SecurityException ignored) {
            return null;
        }
    }

// 农夫乐事的烹饪锅配方类型 farmersdelight:cooking；未安装返回 null。
    @Nullable
    public static RecipeType<?> getCookingType() {
        if (!checked) {
            checked = true;
            try {
                var type = BuiltInRegistries.RECIPE_TYPE.get(
                        ResourceLocation.fromNamespaceAndPath("farmersdelight", "cooking"));
                if (type != null) {
                    cookingType = type;
                }
            } catch (Exception ignored) {}
        }
        return cookingType;
    }

// 读取全部农夫乐事烹饪锅配方（含其附属模组）。
    public static List<Cooking> all(RecipeManager recipeManager, @Nullable HolderLookup.Provider registries) {
        List<Cooking> result = new ArrayList<>();
        RecipeType<?> type = getCookingType();
        if (type == null || recipeManager == null || registries == null) return result;
        try {
            @SuppressWarnings("unchecked")
            List<RecipeHolder<?>> holders = recipeManager.getAllRecipesFor((RecipeType) type);
            for (RecipeHolder<?> holder : holders) {
                try {
                    Recipe<?> recipe = holder.value();
                    ItemStack out = recipe.getResultItem(registries);
                    if (out.isEmpty()) continue;

                    result.add(new Cooking(holder.id(), recipe.getIngredients(), out,
                            readOutputContainer(recipe), readCookTime(recipe), readExperience(recipe)));
                } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
        return result;
    }

// 读取配方的烹饪耗时（getCookTime）；无则返回默认 200。
    public static int readCookTime(Recipe<?> recipe) {
        Method m = getCachedMethods(recipe.getClass()).getCookTime();
        if (m == null) return 200;
        try {
            Object value = m.invoke(recipe);
            if (value instanceof Integer i) return i;
            if (value instanceof Number n) return n.intValue();
        } catch (Exception ignored) {}
        return 200;
    }

// 读取配方的经验值（getExperience）；无则返回 0。
    public static float readExperience(Recipe<?> recipe) {
        Method m = getCachedMethods(recipe.getClass()).getExperience();
        if (m == null) return 0.0F;
        try {
            Object value = m.invoke(recipe);
            if (value instanceof Float f) return f;
            if (value instanceof Number n) return n.floatValue();
        } catch (Exception ignored) {}
        return 0.0F;
    }

// 读取配方的容器产物（getOutputContainer）；无则返回空栈。
    public static ItemStack readOutputContainer(Recipe<?> recipe) {
        Method m = getCachedMethods(recipe.getClass()).getOutputContainer();
        if (m == null) return ItemStack.EMPTY;
        try {
            Object value = m.invoke(recipe);
            if (value instanceof ItemStack stack) {
                return stack;
            }
        } catch (Exception ignored) {}
        return ItemStack.EMPTY;
    }
}

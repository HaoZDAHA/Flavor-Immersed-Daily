package com.fidtest.jei;

import com.fidtest.ExampleMod;
import com.fidtest.block.entity.ChoppingboardBlockEntity;
import com.fidtest.choppingboard.ChoppingboardMobDefinition;
import com.fidtest.choppingboard.ChoppingboardMobRegistry;
import com.fidtest.choppingboard.ChoppingboardWrapRecipes;
import com.fidtest.recipe.ApplianceType;
import com.fidtest.recipe.CookingRecipe;
import com.fidtest.recipe.ModRecipeTypes;
import com.fidtest.registration.ModBlocks;
import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.constants.RecipeTypes;
import mezz.jei.api.helpers.IGuiHelper;
import mezz.jei.api.recipe.RecipeType;
import mezz.jei.api.registration.IGuiHandlerRegistration;
import mezz.jei.api.registration.IRecipeCategoryRegistration;
import mezz.jei.api.registration.IRecipeCatalystRegistration;
import mezz.jei.api.registration.IRecipeRegistration;
import mezz.jei.api.registration.IRecipeTransferRegistration;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.block.Block;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

@JeiPlugin
public class JEIPlugin implements IModPlugin {

    private static final ResourceLocation UID =
            ResourceLocation.fromNamespaceAndPath(ExampleMod.MODID, "jei_plugin");

    @Override
    public ResourceLocation getPluginUid() { return UID; }

    @Override
    public void registerCategories(IRecipeCategoryRegistration reg) {
        IGuiHelper helper = reg.getJeiHelpers().getGuiHelper();
        for (ApplianceType app : ApplianceType.values()) {
            if (app == ApplianceType.CHOPPINGBOARD) {
                reg.addRecipeCategories(new ChoppingboardRecipeCategory(
                        helper, getIconBlock(app), choppingboardKnifeIngredient()));
                reg.addRecipeCategories(new ChoppingboardWrapRecipeCategory(helper, getIconBlock(app)));
                reg.addRecipeCategories(new ChoppingboardMobRecipeCategory(helper, getIconBlock(app)));
            } else if (app == ApplianceType.MORTAR) {
                reg.addRecipeCategories(new MortarRecipeCategory(helper, getIconBlock(app)));
            } else if (app == ApplianceType.SQUEEZINGMACHINE) {
                reg.addRecipeCategories(new SqueezingmachineRecipeCategory(helper, getIconBlock(app)));
            } else if (app == ApplianceType.FRYINGPAN) {
                reg.addRecipeCategories(new FryingpanRecipeCategory(helper, getIconBlock(app)));
            } else if (app == ApplianceType.JAR) {
                reg.addRecipeCategories(new JarRecipeCategory(helper, getIconBlock(app)));
            } else if (app == ApplianceType.TEAPOT) {
                reg.addRecipeCategories(new TeapotRecipeCategory(helper, getIconBlock(app)));
            } else if (app == ApplianceType.DRYER) {
// 烘干机拆分为两个类别：烘干模式 + 烤箱模式
                reg.addRecipeCategories(new CookingRecipeCategory(helper, app, getIconBlock(app), "dry"));
                reg.addRecipeCategories(new CookingRecipeCategory(helper, app, getIconBlock(app), "oven"));
            } else {
                reg.addRecipeCategories(new CookingRecipeCategory(helper, app, getIconBlock(app)));
            }
        }
    }

    @Override
    public void registerRecipes(IRecipeRegistration reg) {
        var level = Minecraft.getInstance().level;
        if (level == null) return;
        RecipeManager recipeManager = level.getRecipeManager();
        List<RecipeHolder<CookingRecipe>> allRecipes =
                recipeManager.getAllRecipesFor(ModRecipeTypes.COOKING.get());

        Map<String, List<RecipeHolder<CookingRecipe>>> byAppliance = new HashMap<>();
        List<RecipeHolder<CookingRecipe>> wildcardRecipes = new ArrayList<>();
        for (RecipeHolder<CookingRecipe> holder : allRecipes) {
            String a = holder.value().getAppliance();
            if (a.isEmpty()) {
                wildcardRecipes.add(holder);
            } else {
                byAppliance.computeIfAbsent(a, k -> new ArrayList<>()).add(holder);
            }
        }

        for (ApplianceType app : ApplianceType.values()) {
            List<RecipeHolder<CookingRecipe>> specific =
                    byAppliance.getOrDefault(app.getName(), List.of());

            if (app == ApplianceType.DRYER) {
// 烘干模式：mode 为空或 dry；烤箱模式：mode 为 oven（营火配方改为注册催化剂）
                List<RecipeHolder<CookingRecipe>> dryRecipes = new ArrayList<>();
                List<RecipeHolder<CookingRecipe>> ovenRecipes = new ArrayList<>();
                partitionDryerRecipes(wildcardRecipes, dryRecipes, ovenRecipes);
                partitionDryerRecipes(specific, dryRecipes, ovenRecipes);
                if (!dryRecipes.isEmpty()) {
                    reg.addRecipes(ModJeiRecipeTypes.forDryerMode("dry"), dryRecipes);
                }
                if (!ovenRecipes.isEmpty()) {
                    reg.addRecipes(ModJeiRecipeTypes.forDryerMode("oven"), ovenRecipes);
                }
                continue;
            }

            List<RecipeHolder<CookingRecipe>> filtered;
            if (wildcardRecipes.isEmpty()) {
                filtered = specific;
            } else if (specific.isEmpty()) {
                filtered = wildcardRecipes;
            } else {
                filtered = new ArrayList<>(wildcardRecipes.size() + specific.size());
                filtered.addAll(wildcardRecipes);
                filtered.addAll(specific);
            }

            if (!filtered.isEmpty()) {
                reg.addRecipes(ModJeiRecipeTypes.forAppliance(app), filtered);
            }
        }

// 砧板的包裹/成型工序写在方块逻辑里（不是 JSON 配方），这里合成展示用配方
        List<RecipeHolder<CookingRecipe>> wrapRecipes = collectChoppingboardWrapRecipes();
        if (!wrapRecipes.isEmpty()) {
            reg.addRecipes(ModJeiRecipeTypes.forChoppingboardWrap(), wrapRecipes);
        }

// 砧板小型生物屠宰：来自数据包 data/<任意命名空间>/choppingboard_mob/*.json。
// 注册表通常已由集成服务端的 AddReloadListenerEvent 填充；为空时兜底改用服务端资源管理器
// （不能用客户端资源管理器：那是 CLIENT_RESOURCES，只暴露 assets/ 看不到 data/）。
        if (ChoppingboardMobRegistry.all().isEmpty()) {
            MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
            if (server != null) {
                ChoppingboardMobRegistry.loadFrom(server.getResourceManager());
            }
        }
        List<ChoppingboardMobDefinition> mobRecipes = new ArrayList<>(ChoppingboardMobRegistry.all());
        if (!mobRecipes.isEmpty()) {
            reg.addRecipes(ModJeiRecipeTypes.forChoppingboardMob(), mobRecipes);
        }
    }

// 合成砧板包裹/成型工序的展示配方：
// 皮 + 任意馅料 → 生食；生馅饼 + 月饼模具 → 生月饼；芦苇叶 + 糯米 → 生粽子；
// 面团/面剂子/面皮 + 擀面杖 → 下一步形态。
// 工序类型记录在 CookingRecipe 的 mode 字段里。
// 数据来自 ChoppingboardWrapRecipes（JEI 与 EMI 共用，保证两侧同步）。
    private List<RecipeHolder<CookingRecipe>> collectChoppingboardWrapRecipes() {
        List<RecipeHolder<CookingRecipe>> result = new ArrayList<>();
        for (ChoppingboardWrapRecipes.Entry entry : ChoppingboardWrapRecipes.collect()) {
            CookingRecipe recipe = new CookingRecipe(
                    "choppingboard", List.of(Ingredient.of(entry.input())), entry.output(),
                    Optional.empty(), 0, 0, 0, entry.mode());
            result.add(new RecipeHolder<>(entry.id(), recipe));
        }
        return result;
    }

    private static void partitionDryerRecipes(
            List<RecipeHolder<CookingRecipe>> source,
            List<RecipeHolder<CookingRecipe>> dryRecipes,
            List<RecipeHolder<CookingRecipe>> ovenRecipes) {
        for (RecipeHolder<CookingRecipe> holder : source) {
            String m = holder.value().getMode();
            if (m.isEmpty() || "dry".equals(m)) {
                dryRecipes.add(holder);
            } else if ("oven".equals(m)) {
                ovenRecipes.add(holder);
            }
        }
    }

// 砧板刀具展示：本模组菜刀 + 农夫乐事刀具标签（延迟解析，不在注册阶段展开标签）
    private static Ingredient choppingboardKnifeIngredient() {
        ItemStack kitchenKnife = new ItemStack(BuiltInRegistries.ITEM.get(
                ResourceLocation.fromNamespaceAndPath("flavor_immersed_daily", "kitchenknife")));
        Ingredient.TagValue fdKnives = new Ingredient.TagValue(ChoppingboardBlockEntity.FD_KNIFE_TAG);
        if (!kitchenKnife.isEmpty()) {
            return Ingredient.fromValues(Stream.of(new Ingredient.ItemValue(kitchenKnife), fdKnives));
        }
        return Ingredient.fromValues(Stream.of(fdKnives));
    }

    @Override
    public void registerRecipeCatalysts(IRecipeCatalystRegistration reg) {
        for (ApplianceType app : ApplianceType.values()) {
            RecipeType<RecipeHolder<CookingRecipe>> type = ModJeiRecipeTypes.forAppliance(app);
            reg.addRecipeCatalyst(new ItemStack(getIconBlock(app)), type);
// 烘干机同时是烤箱模式类别的催化剂
            if (app == ApplianceType.DRYER) {
                reg.addRecipeCatalyst(new ItemStack(getIconBlock(app)),
                        ModJeiRecipeTypes.forDryerMode("oven"));
            }
// 砧板也是包裹/成型工序的催化剂
            if (app == ApplianceType.CHOPPINGBOARD) {
                reg.addRecipeCatalyst(new ItemStack(getIconBlock(app)),
                        ModJeiRecipeTypes.forChoppingboardWrap());
// 以及小型生物屠宰的催化剂
                reg.addRecipeCatalyst(new ItemStack(getIconBlock(app)),
                        ModJeiRecipeTypes.forChoppingboardMob());
            }
        }

// 外部配方类别直接挂催化剂，避免复制数千条配方到本模组类别
        reg.addRecipeCatalyst(new ItemStack(ModBlocks.DRYER.get()), RecipeTypes.CAMPFIRE_COOKING);
        var jeiHelpers = reg.getJeiHelpers();
        jeiHelpers.getRecipeType(ResourceLocation.fromNamespaceAndPath("farmersdelight", "cooking"))
                .ifPresent(t -> reg.addRecipeCatalyst(new ItemStack(ModBlocks.POT.get()), t));
        jeiHelpers.getRecipeType(ResourceLocation.fromNamespaceAndPath("farmersdelight", "cutting"))
                .ifPresent(t -> reg.addRecipeCatalyst(new ItemStack(ModBlocks.CHOPPINGBOARD.get()), t));
    }

    @Override
    public void registerRecipeTransferHandlers(IRecipeTransferRegistration reg) {
        for (ApplianceType app : ApplianceType.values()) {
            if (app == ApplianceType.CHOPPINGBOARD) continue;
            if (app == ApplianceType.STEAMBOX) continue;
            if (app == ApplianceType.MORTAR) continue;
            if (app == ApplianceType.SQUEEZINGMACHINE) continue;
            if (app == ApplianceType.FRYINGPAN) continue;
            if (app == ApplianceType.JAR) continue;
            if (app == ApplianceType.TEAPOT) continue;
            if (app == ApplianceType.MEATMINCER) continue;
            RecipeType<RecipeHolder<CookingRecipe>> type = ModJeiRecipeTypes.forAppliance(app);
            int inputSlots = app.getInputSlots();
            int totalApplianceSlots = app.getInventorySize();
            reg.addRecipeTransferHandler(
                    com.fidtest.screen.CookingMenu.class,
                    com.fidtest.registration.ModMenuTypes.COOKING.get(),
                    type,
                    0, inputSlots,
                    totalApplianceSlots, 36);
// 烘干机烤箱模式类别的 transfer handler
            if (app == ApplianceType.DRYER) {
                reg.addRecipeTransferHandler(
                        com.fidtest.screen.CookingMenu.class,
                        com.fidtest.registration.ModMenuTypes.COOKING.get(),
                        ModJeiRecipeTypes.forDryerMode("oven"),
                        0, inputSlots,
                        totalApplianceSlots, 36);
            }
        }
    }

    private static Block getIconBlock(ApplianceType app) {
        return switch (app) {
            case STEAMBOX -> ModBlocks.STEAMBOX.get();
            case WOK -> ModBlocks.WOK.get();
            case PRESSURECOOKER -> ModBlocks.PRESSURECOOKER.get();
            case CHOPPINGBOARD -> ModBlocks.CHOPPINGBOARD.get();
            case FRYINGPAN -> ModBlocks.FRYINGPAN.get();
            case DRYER -> ModBlocks.DRYER.get();
            case SQUEEZINGMACHINE -> ModBlocks.SQUEEZINGMACHINE.get();
            case JAR -> ModBlocks.JAR.get();
            case TEAPOT -> ModBlocks.TEAPOT.get();
            case POT -> ModBlocks.POT.get();
            case MORTAR -> ModBlocks.MORTAR.get();
            case MEATMINCER -> ModBlocks.MEATMINCER.get();
        };
    }
}

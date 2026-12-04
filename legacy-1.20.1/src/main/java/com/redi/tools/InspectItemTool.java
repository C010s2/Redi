package com.redi.tools;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.redi.agent.AgentTool;
import com.redi.agent.ClientExec;
import com.redi.agent.ToolRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.core.NonNullList;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.TieredItem;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.alchemy.PotionUtils;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * inspect_item:深入查看一件物品——注册名、名称、堆叠/耐久、
 * NBT 要点(附魔、食物、工具等级、属性加成、药水、自定义名/lore、防火等)、
 * 悬浮提示、能否合成。
 *
 * <p>1.20.1 说明:1.21 的 DataComponent 体系在 1.20.1 不存在,
 * 本类改用 NBT 标签 + Item/EnchantmentHelper/PotionUtils 的原版读取路径,
 * 输出结构保持不变(组件章节名沿用,便于模型与提示词兼容)。</p>
 */
public final class InspectItemTool implements AgentTool {

    @Override
    public String name() {
        return "inspect_item";
    }

    @Override
    public String description() {
        return "查看一件物品的详细信息:注册名、显示名、翻译键、可否堆叠、耐久,列出 NBT 要点(附魔、食物营养、工具等级、属性加成、药水内容、自定义名/lore、防火等,常见标签给中文释义),悬浮提示文本(附翻译键),以及获得方式与合成(最多 3 条产出配方的材料清单与配方类型)。参数 item 填物品注册名(如 minecraft:iron_sword)或 mainhand / offhand / hotbar:0~8;detail=true 时列出全部原始 NBT 键。";
    }

    @Override
    public JsonObject schema() {
        JsonObject item = new JsonObject();
        item.addProperty("type", "string");
        item.addProperty("description", "物品注册名(minecraft:iron_sword)、mainhand、offhand 或 hotbar:0~8");
        JsonObject detail = new JsonObject();
        detail.addProperty("type", "boolean");
        detail.addProperty("description", "可选;true 时额外列出全部 NBT 标签键(默认只列可解读的)");

        JsonObject props = new JsonObject();
        props.add("item", item);
        props.add("detail", detail);

        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        schema.add("properties", props);
        JsonArray required = new JsonArray();
        required.add("item");
        schema.add("required", required);
        return schema;
    }

    @Override
    public String execute(JsonObject args) {
        String target = ToolRegistry.argStr(args, "item");
        if (target == null || target.isBlank()) return "缺少参数 item。";
        boolean detail = args.has("detail") && args.get("detail").isJsonPrimitive()
                && args.get("detail").getAsBoolean();
        Minecraft mc = Minecraft.getInstance();
        return ClientExec.get(() -> {
            Player p = mc.player;
            if (mc.level == null || p == null) return "客户端未就绪(不在世界里)。";
            try {
                ItemStack stack = resolve(p, target.trim());
                if (stack == null) {
                    return "无法解析物品: " + target + "(可用: 物品注册名 / mainhand / offhand / hotbar:0~8)";
                }
                if (stack.isEmpty()) return "该槽位是空的。";
                return describe(p, stack, mc.level, detail);
            } catch (Throwable t) {
                return "读取失败: " + t;
            }
        }, "客户端未就绪(不在世界里)。");
    }

    /** 把参数解析成 ItemStack;解析不了返回 null。 */
    private ItemStack resolve(Player p, String target) {
        return switch (target) {
            case "mainhand" -> p.getMainHandItem();
            case "offhand" -> p.getOffhandItem();
            default -> {
                if (target.startsWith("hotbar:")) {
                    try {
                        int i = Integer.parseInt(target.substring(7).trim());
                        yield (i >= 0 && i <= 8) ? p.getInventory().getItem(i) : null;
                    } catch (NumberFormatException e) {
                        yield null;
                    }
                }
                String s = target.contains(":") ? target : "minecraft:" + target;
                ResourceLocation id = ResourceLocation.tryParse(s);
                if (id == null) yield null;
                Item item = BuiltInRegistries.ITEM.get(id);
                yield BuiltInRegistries.ITEM.getKey(item).equals(id) ? new ItemStack(item) : null;
            }
        };
    }

    /** 组织物品描述文本。 */
    private String describe(Player player, ItemStack stack, Level lvl, boolean detail) {
        StringBuilder sb = new StringBuilder();
        Item item = stack.getItem();
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(item);
        sb.append("物品: ").append(id).append('\n');
        sb.append("名称: ").append(stack.getHoverName().getString()).append('\n');
        sb.append("翻译键: ").append(item.getDescriptionId()).append('\n');
        sb.append("堆叠: ").append(stack.isStackable() ? "可堆叠,最多 " + stack.getMaxStackSize() : "不可堆叠")
                .append(";耐久: ").append(stack.isDamageableItem() ? stack.getMaxDamage() : "无").append('\n');
        if (stack.isDamageableItem() && stack.getDamageValue() != 0) {
            sb.append("已损耗耐久: ").append(stack.getDamageValue()).append('\n');
        }
        sb.append("稀有度: ").append(item.getRarity(stack).name())
                .append(";防火: ").append(item.isFireResistant() ? "是" : "否").append('\n');

        // NBT 要点(1.20.1 的“组件”等价物)
        sb.append("NBT 要点:\n");
        CompoundTag tag = stack.getTag();
        if (tag == null || tag.isEmpty()) {
            sb.append("- (无自定义 NBT)\n");
        } else {
            appendNbtNotes(sb, stack, tag, player);
            if (detail) {
                sb.append("- 全部标签键: ").append(String.join(", ", tag.getAllKeys())).append('\n');
            }
        }

        // 悬浮提示(附上 lang key,便于后续 read_lang / 翻译类任务)
        try {
            List<Component> tip = stack.getTooltipLines(player, TooltipFlag.Default.NORMAL);
            if (!tip.isEmpty()) {
                sb.append("悬浮提示:\n");
                int n = 0;
                for (Component line : tip) {
                    if (n++ >= 20) {
                        sb.append("…(其余略)\n");
                        break;
                    }
                    sb.append("- ").append(line.getString());
                    if (line.getContents() instanceof TranslatableContents tc) {
                        sb.append(" [").append(tc.getKey()).append(']');
                    }
                    sb.append('\n');
                }
            }
        } catch (Throwable ignored) {
            // 个别模组物品的 tooltip 可能抛异常,不影响其余输出
        }

        // 获得方式与合成:最多 3 条产出配方的材料清单+配方类型(本工具内遍历四类配方)
        try {
            sb.append("获得方式与合成:\n");
            List<String> recipes = FindRecipesTool.summariesFor(lvl, id.toString(), 3);
            if (recipes.isEmpty()) {
                sb.append("- 未找到产出它的配方(可能靠探索、交易或其他方式获得)\n");
            } else {
                for (String line : recipes) sb.append(line).append('\n');
            }
            sb.append("(配方网格见图示)\n");
        } catch (Throwable ignored) {
        }
        return ToolRegistry.trunc(sb.toString(), 6000);
    }

    /** 按 NBT 标签给出中文释义;不认识的标签不输出(除非 detail)。 */
    private void appendNbtNotes(StringBuilder sb, ItemStack stack, CompoundTag tag, Player player) {
        // 自定义名
        if (tag.contains("display", CompoundTag.TAG_COMPOUND)) {
            CompoundTag display = tag.getCompound("display");
            if (display.contains("Name", CompoundTag.TAG_STRING)) {
                sb.append("- custom_name(自定义名): ")
                        .append(Component.Serializer.fromJson(display.getString("Name")) == null
                                ? display.getString("Name")
                                : Component.Serializer.fromJson(display.getString("Name")).getString())
                        .append('\n');
            }
            if (display.contains("Lore", CompoundTag.TAG_LIST)) {
                ListTag lore = display.getList("Lore", CompoundTag.TAG_STRING);
                sb.append("- lore(描述行):\n");
                for (int i = 0; i < lore.size(); i++) {
                    Component line = Component.Serializer.fromJson(lore.getString(i));
                    sb.append("  - ").append(line == null ? lore.getString(i) : line.getString()).append('\n');
                }
            }
        }
        // 附魔(含附魔书 stored_enchantments)
        appendEnchants(sb, stack, "enchantments(已附魔)", "Enchantments");
        appendEnchants(sb, stack, "stored_enchantments(附魔书存储)", "StoredEnchantments");
        // 不可破坏
        if (tag.getBoolean("Unbreakable")) sb.append("- unbreakable(不可破坏)\n");
        // 铁砧修复费用
        if (tag.contains("RepairCost", CompoundTag.TAG_INT)) {
            sb.append("- repair_cost(铁砧修复费用): ").append(tag.getInt("RepairCost")).append('\n');
        }
        // 食物
        FoodProperties food = stack.getItem().getFoodProperties();
        if (food != null) {
            sb.append("- food(食物): 恢复饥饿 ").append(food.getNutrition())
                    .append(",饱和度系数 ").append(food.getSaturationModifier());
            if (!food.getEffects().isEmpty()) {
                sb.append(",附加效果 ").append(food.getEffects().size()).append(" 条");
            }
            sb.append('\n');
        }
        // 工具等级
        if (stack.getItem() instanceof TieredItem tiered) {
            sb.append("- tool(工具): 等级 ").append(tiered.getTier().getLevel())
                    .append(",耐久 ").append(tiered.getTier().getUses())
                    .append(",挖掘速度 ").append(tiered.getTier().getSpeed()).append('\n');
        }
        // 属性加成(主手)
        try {
            var modifiers = stack.getAttributeModifiers(EquipmentSlot.MAINHAND);
            if (!modifiers.isEmpty()) {
                sb.append("- attribute_modifiers(属性加成):\n");
                for (Map.Entry<Attribute, AttributeModifier> e : modifiers.entries()) {
                    String attr = BuiltInRegistries.ATTRIBUTE.getKey(e.getKey()).toString();
                    AttributeModifier m = e.getValue();
                    sb.append("  - ").append(attr).append(' ').append(m.getAmount())
                            .append('(').append(m.getOperation()).append(")\n");
                }
            }
        } catch (Throwable ignored) {
        }
        // 药水
        try {
            var potion = PotionUtils.getPotion(stack);
            var custom = PotionUtils.getCustomEffects(stack);
            boolean isPotion = stack.is(net.minecraft.world.item.Items.POTION)
                    || stack.is(net.minecraft.world.item.Items.SPLASH_POTION)
                    || stack.is(net.minecraft.world.item.Items.LINGERING_POTION)
                    || stack.is(net.minecraft.world.item.Items.TIPPED_ARROW);
            if (isPotion) {
                sb.append("- potion_contents(药水): ")
                        .append(BuiltInRegistries.POTION.getKey(potion)).append('\n');
                for (MobEffectInstance eff : custom) {
                    sb.append("  - ").append(BuiltInRegistries.MOB_EFFECT.getKey(eff.getEffect()))
                            .append(" 等级").append(eff.getAmplifier() + 1)
                            .append(" 持续").append(eff.getDuration() / 20).append("秒\n");
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 附魔表(1.20.1:EnchantmentHelper.getEnchantments 返回 Enchantment→等级;附魔书读 NBT)。 */
    private void appendEnchants(StringBuilder sb, ItemStack stack, String label, String tagKey) {
        try {
            CompoundTag tag = stack.getTag();
            if ("Enchantments".equals(tagKey) && tag != null && tag.contains("Enchantments", CompoundTag.TAG_LIST)) {
                sb.append("- ").append(label).append(":\n");
                ListTag list = tag.getList("Enchantments", CompoundTag.TAG_COMPOUND);
                for (int i = 0; i < list.size(); i++) {
                    CompoundTag e = list.getCompound(i);
                    sb.append("  - ").append(e.getString("id")).append(" 等级 ").append(e.getShort("lvl")).append('\n');
                }
                return;
            }
            if ("StoredEnchantments".equals(tagKey) && tag != null && tag.contains("StoredEnchantments", CompoundTag.TAG_LIST)) {
                sb.append("- ").append(label).append(":\n");
                ListTag list = tag.getList("StoredEnchantments", CompoundTag.TAG_COMPOUND);
                for (int i = 0; i < list.size(); i++) {
                    CompoundTag e = list.getCompound(i);
                    sb.append("  - ").append(e.getString("id")).append(" 等级 ").append(e.getShort("lvl")).append('\n');
                }
                return;
            }
            if (!"Enchantments".equals(tagKey)) return;
            Map<Enchantment, Integer> en = EnchantmentHelper.getEnchantments(stack);
            if (en.isEmpty()) return;
            sb.append("- ").append(label).append(":\n");
            for (Map.Entry<Enchantment, Integer> e : en.entrySet()) {
                sb.append("  - ").append(BuiltInRegistries.ENCHANTMENT.getKey(e.getKey()))
                        .append(" 等级 ").append(e.getValue()).append('\n');
            }
        } catch (Throwable ignored) {
        }
    }
}

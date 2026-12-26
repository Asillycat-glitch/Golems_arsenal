package a_silly_cat.golems_arsenal.base.upgrade;

import dev.xkmc.modulargolems.content.entity.common.AbstractGolemEntity;
import dev.xkmc.modulargolems.content.modifier.base.AttributeGolemModifier;
import dev.xkmc.modulargolems.init.registrate.GolemTypes;
import net.minecraft.ChatFormatting;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.damagesource.DamageType;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * 无尽贪婪（Re-Avaritia）联动：无尽装甲升级（单件，最高 4 级）。
 *
 * <p>每装一件 +1 级：每级 +5 护甲、+1 韧性、+1 击退抗性（4 级合计 20 / 4 / 4，与无尽甲整套的
 * 材质总属性一致）。升到第 4 级后复刻无尽套装的无敌：除了 {@code avaritia:infinity} 伤害类型，
 * 一切伤害都无效。</p>
 *
 * <p>对照 Re-Avaritia 1.4.1 的 {@code ToolUtils.isInfinite(LivingEntity)}（四个护甲槽必须全是
 * {@code InfinityArmorItem}）与 {@code InfinityHandler.onAttacked}（只要是
 * {@code ToolUtils.isInfinite(entity)} 且来源不是 {@code avaritia:infinity}，就把
 * {@code LivingAttackEvent} 取消）。这里不要求傀儡真的穿无尽甲，只认升级等级达到 4。</p>
 */
public class GolemInfinityArmorModifier extends AttributeGolemModifier {

    /** 达到这一级（=装 4 件）触发无尽套装的无敌。 */
    public static final int FULL_SET_LEVEL = 4;

    /** 无尽套装也无能为力的那一种伤害：{@code avaritia:infinity}。 */
    public static final ResourceKey<DamageType> INFINITY_DAMAGE =
            ResourceKey.create(Registries.DAMAGE_TYPE, new ResourceLocation("avaritia", "infinity"));

    private final String langKey;

    public GolemInfinityArmorModifier(String langKey) {
        super(FULL_SET_LEVEL,
                new AttrEntry(GolemTypes.STAT_ARMOR, () -> 5.0D),
                new AttrEntry(GolemTypes.STAT_TOUGH, () -> 1.0D),
                new AttrEntry(GolemTypes.STAT_KBRES, () -> 1.0D));
        this.langKey = langKey;
    }

    @Override
    public Component getTooltip(int level) {
        return Component.translatable(langKey).withStyle(ChatFormatting.RED);
    }

    @Override
    public List<MutableComponent> getDetail(int level) {
        List<MutableComponent> list = new ArrayList<>();
        list.add(Component.translatable(langKey + ".desc").withStyle(ChatFormatting.GREEN));
        list.addAll(super.getDetail(level));
        list.add(Component.translatable("upgrade.golems_arsenal.infinity_armor.level",
                level, FULL_SET_LEVEL).withStyle(ChatFormatting.YELLOW));
        list.add(Component.translatable("upgrade.golems_arsenal.infinity_set.note")
                .withStyle(ChatFormatting.GOLD));
        return list;
    }

    @Override
    public void onAttacked(AbstractGolemEntity<?, ?> golem, LivingAttackEvent event, int level) {
        if (level < FULL_SET_LEVEL) {
            return;
        }
        if (event.getSource().is(INFINITY_DAMAGE)) {
            return;
        }
        event.setCanceled(true);
    }

    /** 兜底：有些伤害路径绕过 LivingAttackEvent 直接进 LivingHurtEvent 时也按满级清空。 */
    @Override
    public void onHurt(AbstractGolemEntity<?, ?> golem, LivingHurtEvent event, int level) {
        if (level < FULL_SET_LEVEL) {
            return;
        }
        if (event.getSource().is(INFINITY_DAMAGE)) {
            return;
        }
        event.setAmount(0.0F);
    }
}

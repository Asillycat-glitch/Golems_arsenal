package a_silly_cat.golems_arsenal.base.event;

import a_silly_cat.golems_arsenal.Golems_arsenal;
import a_silly_cat.golems_arsenal.base.entity.LightPillarEntity;
import a_silly_cat.golems_arsenal.base.entity.PhantomBladeEntity;
import a_silly_cat.golems_arsenal.base.upgrade.GolemETankModifier;
import a_silly_cat.golems_arsenal.base.upgrade.GolemUpgradeLevels;
import a_silly_cat.golems_arsenal.defense.DefenseApi;
import a_silly_cat.golems_arsenal.util.TimeWindow;
import dev.xkmc.modulargolems.content.entity.common.AbstractGolemEntity;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.event.entity.living.LivingDamageEvent;
import net.minecraftforge.event.entity.living.LivingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * "Omega 套装"联动（不是升级物品，而是四件套齐了才生效的机制）：
 * <pre>
 *   减震 II + 节约能源 II + E 罐 + W 罐（E 罐附属，负责把材料换成 FE）
 * </pre>
 * 齐套后获得：
 * <ol>
 *   <li>E 罐每 60 秒自动恢复 1 份修复材料；</li>
 *   <li>受击时四道光柱环绕自身 2 秒（冷却 5 秒），期间免疫伤害，光柱本身也会造成伤害；</li>
 *   <li>每 30 秒可以使用一次幻梦零（Z 光剑蓄力命中时甩出 6 道剑气）。</li>
 * </ol>
 */
@Mod.EventBusSubscriber(modid = Golems_arsenal.MODID)
public final class GolemsArsenalSetHandler {
    /** 套装要求：减震与节约能源都要 2 级。 */
    private static final int REQUIRED_SPECIALIST_LEVEL = 2;
    private static final String SHOCK_BUFFER_ID = "golems_arsenal:shock_buffer";
    private static final String ENERGY_SAVER_ID = "golems_arsenal:energy_saver";
    private static final String E_TANK_ID = "golems_arsenal:e_tank";
    private static final String W_TANK_ID = "golems_arsenal:w_tank";

    /** E 罐自动补材料的间隔（tick）：60 秒。 */
    private static final int REFILL_TICKS = 1200;
    /** 光柱：持续 2 秒、冷却 5 秒。 */
    /** 光柱无敌窗口改为"铺开全程"：长度由 {@code LightPillarEntity.bloomDurationTicks()} 现算。 */
    private static final int PILLAR_CD_TICKS = 600;
    private static final int PILLAR_COUNT = 4;
    private static final double PILLAR_RING_RADIUS = 1.3;
    private static final double PILLAR_HIT_RADIUS = 1.6;
    /** 单次命中伤害 = 攻击力 × 此值。三轮铺开 ⇒ 同一敌人全程最多 3 次（每轮 1 次）。 */
    private static final double PILLAR_DAMAGE_RATIO = 0.35;
    /** 幻梦零使用冷却（tick）：30 秒。 */
    private static final int GENMU_CD_TICKS = 600;
    /** 幻梦零分两波：第一波三角阵，隔这么多 tick 之后第二波平铺。 */
    private static final int GENMU_VOLLEY_GAP_TICKS = 6;

    private static final String REFILL_KEY = "GolemsArsenalSetRefill";
    public static final String PILLAR_CD_KEY = "GolemsArsenalSetPillarCd";
    public static final String PILLAR_UNTIL_KEY = "GolemsArsenalSetPillarUntil";
    private static final String GENMU_CD_KEY = "GolemsArsenalSetGenmuCd";
    /** 第二波（平铺）的预定发射时刻；0 = 没有待发的。 */
    private static final String GENMU_VOLLEY2_KEY = "GolemsArsenalSetGenmuVolley2";
    /** 四件套是否齐了。 */
    public static boolean isActive(AbstractGolemEntity<?, ?> golem) {
        return GolemUpgradeLevels.levelOf(golem, SHOCK_BUFFER_ID) >= REQUIRED_SPECIALIST_LEVEL
                && GolemUpgradeLevels.levelOf(golem, ENERGY_SAVER_ID) >= REQUIRED_SPECIALIST_LEVEL
                && GolemUpgradeLevels.levelOf(golem, E_TANK_ID) >= 1
                && GolemUpgradeLevels.levelOf(golem, W_TANK_ID) >= 1;
    }

    /** 每 60 秒给 E 罐补一份材料。 */
    @SubscribeEvent
    public static void onGolemTick(LivingEvent.LivingTickEvent event) {
        if (event.getEntity().level().isClientSide
                || !(event.getEntity() instanceof AbstractGolemEntity<?, ?> golem)) {
            return;
        }
        // 第二波剑气：这个检查必须每 tick 做，不能等下面 20 tick 的节拍，不然两波会隔太开。
        long now = golem.level().getGameTime();
        TimeWindow volley2 = TimeWindow.read(golem.getPersistentData(), GENMU_VOLLEY2_KEY,
                GENMU_VOLLEY_GAP_TICKS).clamp(now);
        if (volley2.scheduled() && volley2.due(now)) {
            new TimeWindow(0L, GENMU_VOLLEY_GAP_TICKS).write(golem.getPersistentData(), GENMU_VOLLEY2_KEY);
            if (golem.isAlive() && isActive(golem)) {
                PhantomBladeEntity.fire(golem, golem.getMainHandItem(),
                        PhantomBladeEntity.Formation.FLAT);
            }
        }
        if (golem.tickCount % 20 != 0 || !isActive(golem)) {
            return;
        }
        CompoundTag tag = golem.getPersistentData();
        int tankLevel = GolemETankModifier.levelOf(golem);
        TimeWindow refill = TimeWindow.read(tag, REFILL_KEY, REFILL_TICKS).clamp(now);
        if (!refill.scheduled()) {
            refill.after(now).write(tag, REFILL_KEY);
            return;
        }
        if (refill.due(now)) {
            refill.after(now).write(tag, REFILL_KEY);
            GolemETankModifier.storeOne(golem, tankLevel);
        }
        // 幻梦零：套装生效时每 30 秒必定触发一次（不依赖蓄力命中，方便测试）。
        // 分两波：三角阵立刻发，平铺隔 GENMU_VOLLEY_GAP_TICKS 再发。
        TimeWindow genmu = TimeWindow.read(tag, GENMU_CD_KEY, GENMU_CD_TICKS).clamp(now);
        if (!genmu.scheduled() || genmu.due(now)) {
            genmu.after(now).write(tag, GENMU_CD_KEY);
            PhantomBladeEntity.fire(golem, golem.getMainHandItem(),
                    PhantomBladeEntity.Formation.TRIANGLE);
            new TimeWindow(0L, GENMU_VOLLEY_GAP_TICKS).after(now).write(tag, GENMU_VOLLEY2_KEY);
        }
    }

    /**
     * 受击触发光柱（冷却 5 秒）。
     * <p>
     * 伤害 = 傀儡 {@code ATTACK_DAMAGE} × {@link #PILLAR_DAMAGE_RATIO}，<b>每根光柱对每个敌人只结算一次</b>
     * （去重名单在 {@code LightPillarEntity} 里），所以 4 根全中是攻击力的 3 倍。
     * 用的伤害类型与幻梦零共用（{@code golems_arsenal:genmu_zero}），且是普通伤害、不吃魔法标签 ——
     * 原因与改动注意事项见 {@code LightPillarEntity} 中该常量的注释。
     */
    @SubscribeEvent
    public static void onGolemDamaged(LivingDamageEvent event) {
        if (event.getEntity().level().isClientSide
                || !(event.getEntity() instanceof AbstractGolemEntity<?, ?> golem)
                || !golem.isAlive()
                || !isActive(golem)) {
            return;
        }
        long now = golem.level().getGameTime();
        CompoundTag tag = golem.getPersistentData();
        TimeWindow pillarCd = TimeWindow.read(tag, PILLAR_CD_KEY, PILLAR_CD_TICKS).clamp(now);
        if (pillarCd.active(now)) {
            return;
        }
        long lastTrigger = DefenseApi.windowLastTrigger(golem.getUUID());
        if (DefenseApi.windowEnabled() && lastTrigger > 0L && now - lastTrigger < PILLAR_CD_TICKS) {
            long restored = lastTrigger + PILLAR_CD_TICKS;
            tag.putLong(PILLAR_CD_KEY, restored);
            DefenseApi.windowReject(golem, "PillarCd reset inside cooldown; restored to " + restored);
            return;
        }
        pillarCd.after(now).write(tag, PILLAR_CD_KEY);
        TimeWindow pillarUntil = TimeWindow.read(tag, PILLAR_UNTIL_KEY,
                LightPillarEntity.bloomDurationTicks()).clamp(now);
        pillarUntil.after(now).write(tag, PILLAR_UNTIL_KEY);
        DefenseApi.noteTimerWrite(golem);
        DefenseApi.windowRecordTrigger(golem.getUUID(), now);
        double damage = golem.getAttributeValue(Attributes.ATTACK_DAMAGE) * PILLAR_DAMAGE_RATIO;
        // 三轮螺旋铺开（顺 → 逆 → 顺，每轮 8 根，同轮共享命中名单 ⇒ 每敌人每轮 1 次）。
        LightPillarEntity.spawnBloom(golem, (float) damage);
        if (golem.level() instanceof ServerLevel server) {
            server.playSound(null, golem.getX(), golem.getY(), golem.getZ(),
                    SoundEvents.BEACON_ACTIVATE, SoundSource.HOSTILE, 1.0F, 0.7F);
            server.sendParticles(ParticleTypes.END_ROD, golem.getX(), golem.getY() + 0.4,
                    golem.getZ(), 24, PILLAR_RING_RADIUS, 0.4, PILLAR_RING_RADIUS, 0.02);
        }
    }

    /** 光柱期间无敌（不拦 bypass 类伤害）。 */
    @SubscribeEvent
    public static void onGolemAttacked(LivingAttackEvent event) {
        if (event.getEntity().level().isClientSide
                || !(event.getEntity() instanceof AbstractGolemEntity<?, ?> golem)) {
            return;
        }
        long now = golem.level().getGameTime();
        long rawUntil = golem.getPersistentData().getLong(PILLAR_UNTIL_KEY);
        long maxUntil = now + LightPillarEntity.bloomDurationTicks() + 2L;
        if (DefenseApi.windowEnabled() && rawUntil > maxUntil) {
            golem.getPersistentData().putLong(PILLAR_UNTIL_KEY, 0L);
            DefenseApi.windowReject(golem, "PillarUntil beyond bloom window: " + rawUntil);
            return;
        }
        TimeWindow pillarUntil = TimeWindow.read(golem.getPersistentData(), PILLAR_UNTIL_KEY,
                LightPillarEntity.bloomDurationTicks()).clamp(now);
        if (pillarUntil.active(now)
                && !event.getSource().is(DamageTypeTags.BYPASSES_INVULNERABILITY)) {
            // 2026-12-09：追踪"傀儡被光柱无敌吞掉伤害"。
            DefenseApi.trace("cancel-by-pillar uuid=" + golem.getUUID()
                    + " until=" + pillarUntil + " now=" + now);
            event.setCanceled(true);
        }
    }

    /** 幻梦零的 30 秒闸门：就绪则记下冷却并返回 true。 */
    public static boolean tryUseGenmuZero(AbstractGolemEntity<?, ?> golem) {
        if (!isActive(golem)) {
            return false;
        }
        long now = golem.level().getGameTime();
        CompoundTag tag = golem.getPersistentData();
        TimeWindow genmu = TimeWindow.read(tag, GENMU_CD_KEY, GENMU_CD_TICKS).clamp(now);
        if (genmu.active(now)) {
            return false;
        }
        genmu.after(now).write(tag, GENMU_CD_KEY);
        return true;
    }

    private GolemsArsenalSetHandler() {
    }

}

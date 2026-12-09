package a_silly_cat.golems_arsenal.guard.sanctuary;

import a_silly_cat.golems_arsenal.Golems_arsenal;
import dev.xkmc.modulargolems.content.entity.common.AbstractGolemEntity;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * R7：受保护实体的运动状态复位。
 *
 * <p>规则（不认 mod 名）：如果一只受保护傀儡在"它自己正在导航（{@code navigation.isInProgress()}）"
 * 的情况下，连续 {@link #ZERO_TICKS} tick 的 {@code deltaMovement} 精确为 0，就把它拉回**我们自己记的**
 * 最后一个非零速度，并记一次 {@code MOTION-RESTORED}。</p>
 *
 * <p>为什么需要它：有一类手法根本不写血量、不移除实体，只每 tick 把 {@code deltaMovement} 归零
 * （外加 {@code navigation.stop()}）。它不触发任何伤害/移除事件，我们的整套门都不会响，
 * 但傀儡会被钉在原地。这条只认"值"，不认"谁写的"。</p>
 *
 * <p>不介入的情况：载具上的实体、正在被拴绳/方块卡住（本身速度就该是 0）、我们刚写过速度的那一 tick。</p>
 */
@Mod.EventBusSubscriber(modid = Golems_arsenal.MODID)
public final class MotionGuard {

    private static final int ZERO_TICKS = 3;
    private static final double MOVING = 4.0E-4D;      // 0.02 格/tick 的平方

    private static final Map<UUID, State> STATE = new ConcurrentHashMap<>();
    private static final boolean ENABLED =
            !"false".equalsIgnoreCase(System.getProperty("sanctuary.motion", "true"));
    private static long restored;

    private MotionGuard() {
    }

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (!ENABLED || event.phase != TickEvent.Phase.END) {
            return;
        }
        if (!Anchor.hasLive()) {
            return;
        }
        for (AbstractGolemEntity<?, ?> golem : Anchor.liveSnapshot()) {
            try {
                tick(golem);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void tick(AbstractGolemEntity<?, ?> golem) {
        Vec3 motion = golem.getDeltaMovement();
        double speed = motion.lengthSqr();
        State state = STATE.computeIfAbsent(golem.getUUID(), k -> new State());

        if (speed > MOVING) {
            state.lastGood = motion;
            state.zeroTicks = 0;
            return;
        }
        if (state.lastGood == null || golem.isPassenger()) {
            return;
        }
        if (!golem.getNavigation().isInProgress()) {
            state.zeroTicks = 0;
            return;
        }
        if (++state.zeroTicks >= ZERO_TICKS) {
            golem.setDeltaMovement(state.lastGood);
            state.zeroTicks = 0;
            restored++;
            Golems_arsenal.LOGGER.warn("[Sanctuary] MOTION-RESTORED uuid={} v=({},{},{}) total={}",
                    golem.getUUID(), state.lastGood.x, state.lastGood.y, state.lastGood.z, restored);
        }
    }

    public static void forget(UUID id) {
        STATE.remove(id);
    }

    public static long restoredCount() {
        return restored;
    }

    public static String statusLine() {
        return "motionguard{tracked=" + STATE.size() + " restored=" + restored + "}";
    }

    private static final class State {
        Vec3 lastGood;
        int zeroTicks;
    }
}

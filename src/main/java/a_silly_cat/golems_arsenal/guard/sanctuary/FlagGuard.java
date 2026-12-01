package a_silly_cat.golems_arsenal.guard.sanctuary;

import a_silly_cat.golems_arsenal.Golems_arsenal;
import dev.xkmc.modulargolems.content.entity.common.AbstractGolemEntity;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * R2：受保护实体上的"外部标记"每 N tick 归零。
 *
 * <p>规则（不认 mod 名）：受保护实体身上，**声明类不在白名单命名空间**、类型为 {@code boolean}、
 * 名字匹配 {@code (erased|terminated|sealed|dead|removed|cleared|tomb)} 的字段，只要为 true 就置 false。</p>
 *
 * <p>为什么需要它：对手把"这只已经被抹除"记在**实体自己的混入字段**里，换 UUID、重进世界都带不走它；
 * 我们的移除/血量门全在方法层，读不到这种状态。这里直接从字段层把它按回 false。</p>
 *
 * <p>白名单：原版 / Forge / Mojang / 宿主 / 本模组 / JDK。只碰"别人的"布尔标记。</p>
 */
@Mod.EventBusSubscriber(modid = Golems_arsenal.MODID)
public final class FlagGuard {

    private static final Pattern NAME = Pattern.compile(
            "(?i).*(erased|terminated|sealed|dead|removed|cleared|tomb|purged).*");

    private static final String[] SKIP_PREFIXES = {
            "net.minecraft.", "net.minecraftforge.", "com.mojang.", "java.", "javax.", "jdk.",
            "sun.", "com.sun.", "org.spongepowered.", "org.objectweb.asm.",
            "dev.xkmc.", "a_silly_cat."
    };

    private static final Map<Class<?>, List<Field>> CACHE = new ConcurrentHashMap<>();
    private static final Map<Class<?>, Long> LAST_LOG = new ConcurrentHashMap<>();
    private static final boolean ENABLED =
            !"false".equalsIgnoreCase(System.getProperty("sanctuary.flags", "true"));
    private static long restored;

    private FlagGuard() {
    }

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (!ENABLED || event.phase != TickEvent.Phase.END) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now % 5 != 0 && (now & 3) != 0) {
            return;   // 约每 4~5 tick 一次，避免每 tick 反射
        }
        for (AbstractGolemEntity<?, ?> golem : Anchor.liveSnapshot()) {
            try {
                reset(golem);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void reset(AbstractGolemEntity<?, ?> golem) {
        for (Field field : fieldsOf(golem.getClass())) {
            try {
                if (field.getBoolean(golem)) {
                    field.setBoolean(golem, false);
                    restored++;
                    note(golem, field);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static List<Field> fieldsOf(Class<?> type) {
        return CACHE.computeIfAbsent(type, t -> {
            List<Field> out = new ArrayList<>();
            for (Class<?> c = t; c != null && c != Object.class; c = c.getSuperclass()) {
                if (skip(c.getName())) {
                    continue;
                }
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers()) || f.getType() != boolean.class) {
                        continue;
                    }
                    if (!NAME.matcher(f.getName()).matches()) {
                        continue;
                    }
                    try {
                        f.setAccessible(true);
                        out.add(f);
                    } catch (Throwable ignored) {
                    }
                }
            }
            return out;
        });
    }

    private static boolean skip(String name) {
        for (String p : SKIP_PREFIXES) {
            if (name.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    private static void note(AbstractGolemEntity<?, ?> golem, Field field) {
        UUID id = golem.getUUID();
        long now = System.currentTimeMillis();
        Long last = LAST_LOG.get(golem.getClass());
        if (last != null && now - last < 5000L) {
            return;
        }
        LAST_LOG.put(golem.getClass(), now);
        Golems_arsenal.LOGGER.warn("[Sanctuary] FLAG-RESET uuid={} field={}#{} total={}",
                id, field.getDeclaringClass().getSimpleName(), field.getName(), restored);
    }

    public static long restoredCount() {
        return restored;
    }

    public static String statusLine() {
        return "flagguard{classes=" + CACHE.size() + " restored=" + restored + "}";
    }
}

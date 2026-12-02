package a_silly_cat.golems_arsenal.guard.sanctuary;

import a_silly_cat.golems_arsenal.Golems_arsenal;
import dev.xkmc.modulargolems.content.entity.common.AbstractGolemEntity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * R3：存档级身份清洗（SavedData）。
 *
 * <p>规则（不认 mod 名）：任何 {@link SavedData} 里，只要容器（{@code Set}/{@code Map}/{@code List}）
 * 的键或值命中了"受保护实体的 UUID"，就把这一项删掉并标脏。</p>
 *
 * <p>为什么必须单独做一层：对手把"哪些实体已经被抹除"写在 {@code SavedData} 里，重启世界也还在；
 * 而且它常用 {@code NbtUtils} 把 UUID 写成 {@code int[4]}，{@code CompoundTag.putUUID} 上挂的门看不见。
 * 这里不按方法拦，直接按"数据形态"清。</p>
 *
 * <p>安全边界：只删**能识别成 UUID 容器**的项；未知结构只记日志不动，避免误删别人的存档。</p>
 */
@Mod.EventBusSubscriber(modid = Golems_arsenal.MODID)
public final class SavedDataGuard {

    private static final int INTERVAL = 200;

    private static final Set<UUID> PROTECTED = ConcurrentHashMap.newKeySet();
    private static final Map<Class<?>, List<Field>> CACHE = new ConcurrentHashMap<>();

    /** 2026-12-02：默认关。它会从**所有** SavedData 的集合里删条目并 setDirty()，落盘后不可恢复。 */
    private static boolean enabled() {
        String prop = System.getProperty("sanctuary.saveddata");
        if (prop != null) {
            return "true".equalsIgnoreCase(prop);
        }
        try {
            return a_silly_cat.golems_arsenal.Config.SANCTUARY_SAVEDDATA_SCRUB.get();
        } catch (Throwable ignored) {
            return false;
        }
    }
    private static long scrubbed;
    private static long lastRun = -INTERVAL;

    private SavedDataGuard() {
    }

    @SubscribeEvent
    public static void onServerStarted(ServerStartedEvent event) {
        run(event.getServer());
    }

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        MinecraftServer server = event.getServer();
        long now = server.getTickCount();
        if (now - lastRun < INTERVAL) {
            return;
        }
        lastRun = now;
        run(server);
    }

    /** 立即跑一次；返回删掉的条目数。 */
    public static int run(MinecraftServer server) {
        if (!enabled() || server == null) {
            return 0;
        }
        PROTECTED.clear();
        for (AbstractGolemEntity<?, ?> golem : Anchor.liveSnapshot()) {
            try {
                PROTECTED.add(golem.getUUID());
            } catch (Throwable ignored) {
            }
        }
        if (PROTECTED.isEmpty()) {
            return 0;
        }
        int removed = 0;
        for (ServerLevel level : server.getAllLevels()) {
            try {
                removed += scrubStorage(level);
            } catch (Throwable ignored) {
            }
        }
        if (removed > 0) {
            scrubbed += removed;
            Golems_arsenal.LOGGER.warn("[Sanctuary] SAVEDDATA-SCRUB removed={} total={} protected={}",
                    removed, scrubbed, PROTECTED.size());
        }
        return removed;
    }

    private static int scrubStorage(ServerLevel level) {
        Object storage = level.getDataStorage();
        Object cache = read(storage, "cache", "f_164859_");
        if (!(cache instanceof Map<?, ?> map)) {
            return 0;
        }
        int removed = 0;
        for (Object value : new ArrayList<>(map.values())) {
            Object data = value instanceof Optional<?> opt ? opt.orElse(null) : value;
            if (!(data instanceof SavedData)) {
                continue;
            }
            removed += scrubData((SavedData) data);
        }
        return removed;
    }

    private static int scrubData(SavedData data) {
        // 2026-12-02：别扫我们自己的锚点/账本——扫掉等于自毁保护状态。
        if (data instanceof Anchor || data instanceof a_silly_cat.golems_arsenal.guard.HealthLedgerData) {
            return 0;
        }
        int removed = 0;
        for (Field field : fieldsOf(data.getClass())) {
            try {
                Object value = field.get(data);
                if (value instanceof Set<?> set) {
                    removed += removeIf(set, SavedDataGuard::isProtected);
                } else if (value instanceof Map<?, ?> map) {
                    removed += removeMapEntries(map);
                } else if (value instanceof List<?> list) {
                    removed += removeIf(list, SavedDataGuard::isProtected);
                }
            } catch (Throwable ignored) {
            }
        }
        if (removed > 0) {
            try {
                data.setDirty();
            } catch (Throwable ignored) {
            }
        }
        return removed;
    }

    @SuppressWarnings("unchecked")
    private static int removeIf(java.util.Collection<?> collection, java.util.function.Predicate<Object> test) {
        int before = collection.size();
        ((java.util.Collection<Object>) collection).removeIf(test);
        return before - collection.size();
    }

    private static int removeMapEntries(Map<?, ?> map) {
        int before = map.size();
        java.util.Iterator<? extends Map.Entry<?, ?>> it = map.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<?, ?> entry = it.next();
            if (isProtected(entry.getKey()) || isProtected(entry.getValue())) {
                it.remove();
            }
        }
        return before - map.size();
    }

    private static boolean isProtected(Object value) {
        if (value instanceof UUID id) {
            return PROTECTED.contains(id);
        }
        if (value instanceof int[] arr && arr.length == 4) {
            try {
                return PROTECTED.contains(new UUID(
                        ((long) arr[0] << 32) | (arr[1] & 0xFFFFFFFFL),
                        ((long) arr[2] << 32) | (arr[3] & 0xFFFFFFFFL)));
            } catch (Throwable ignored) {
                return false;
            }
        }
        if (value instanceof String s) {
            try {
                return PROTECTED.contains(UUID.fromString(s));
            } catch (Throwable ignored) {
                return false;
            }
        }
        return false;
    }

    private static List<Field> fieldsOf(Class<?> type) {
        return CACHE.computeIfAbsent(type, t -> {
            List<Field> out = new ArrayList<>();
            for (Class<?> c = t; c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    Class<?> ft = f.getType();
                    if (!Set.class.isAssignableFrom(ft) && !Map.class.isAssignableFrom(ft)
                            && !List.class.isAssignableFrom(ft)) {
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

    private static Object read(Object target, String... names) {
        if (target == null) {
            return null;
        }
        for (Class<?> c = target.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (String name : names) {
                try {
                    Field f = c.getDeclaredField(name);
                    f.setAccessible(true);
                    return f.get(target);
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    public static String statusLine() {
        return "saveddata{totalscrubbed=" + scrubbed + " protected=" + PROTECTED.size() + "}";
    }
}

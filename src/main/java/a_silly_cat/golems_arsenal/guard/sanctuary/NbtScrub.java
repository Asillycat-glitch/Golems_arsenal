package a_silly_cat.golems_arsenal.guard.sanctuary;

import dev.xkmc.modulargolems.content.entity.common.AbstractGolemEntity;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.entity.Entity;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * R1：受保护实体的 persistentData 身份清洗。
 *
 * <p>规则（不认任何 mod 名）：受保护实体身上**非本模组命名空间**的 UUID 型 NBT 键，一律剥掉。
 * UUID 的四种编码都要认：{@code IntArrayTag[4]}（{@code NbtUtils} 的写法）、{@code UUID} 标签、
 * {@code String}、以及 {@code {M:long, L:long}} 的复合结构。</p>
 *
 * <p>为什么要按"编码"而不是按"方法"拦：对手把 UUID 写成 int[4] 时，{@code CompoundTag.putUUID}
 * 上挂的门完全看不到（这是实测出来的绕过）。</p>
 *
 * <p>白名单只放两类：主人/归属（宿主自己要用）与本模组前缀。</p>
 */
public final class NbtScrub {

    /** 宿主与本模组自己要用的键，不动。 */
    private static final Set<String> KEEP = Set.of(
            "Owner", "OwnerUUID", "owner", "UUIDMost", "UUIDLeast",
            "GolemsArsenalProjectionSealed");

    private static final String[] OUR_PREFIXES = {"ga$", "GolemsArsenal", "golems_arsenal"};

    /** 熔断开关：-Dsanctuary.nbtscrub=false。 */
    /** 2026-12-02：默认关。它会删除实体 NBT，卸载 mod 后无法恢复。 */
    private static boolean enabled() {
        String prop = System.getProperty("sanctuary.nbtscrub");
        if (prop != null) {
            return "true".equalsIgnoreCase(prop);
        }
        try {
            return a_silly_cat.golems_arsenal.Config.SANCTUARY_NBT_SCRUB.get();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private NbtScrub() {
    }

    /** 清洗一只实体的 persistentData；返回剥掉的键数。 */
    public static int scrub(Entity entity) {
        if (!enabled() || entity == null || entity.level().isClientSide()) {
            return 0;
        }
        CompoundTag tag = entity.getPersistentData();
        if (tag == null || tag.isEmpty()) {
            return 0;
        }
        List<String> drop = new ArrayList<>();
        for (String key : tag.getAllKeys()) {
            if (keep(key)) {
                continue;
            }
            if (uuidLike(tag.get(key))) {
                drop.add(key);
            }
        }
        for (String key : drop) {
            tag.remove(key);
        }
        return drop.size();
    }

    private static boolean keep(String key) {
        if (KEEP.contains(key)) {
            return true;
        }
        for (String p : OUR_PREFIXES) {
            if (key.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    /** 这个 tag 是否在表达一个 UUID（四种编码）。 */
    private static boolean uuidLike(Tag tag) {
        if (tag == null) {
            return false;
        }
        if (tag instanceof IntArrayTag ints) {
            return ints.getAsIntArray().length == 4;
        }
        if (tag instanceof StringTag str) {
            return parseUuid(str.getAsString()) != null;
        }
        if (tag instanceof CompoundTag compound) {
            if (compound.contains("M") && compound.contains("L")) {
                return true;
            }
            // {origin:uuid, owner:uuid} 这类"别名 → 主人"结构
            for (String key : compound.getAllKeys()) {
                Tag inner = compound.get(key);
                if (inner instanceof IntArrayTag arr && arr.getAsIntArray().length == 4) {
                    return true;
                }
            }
            return false;
        }
        if (tag instanceof ListTag list) {
            for (Tag element : list) {
                if (uuidLike(element)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static UUID parseUuid(String raw) {
        try {
            return UUID.fromString(raw);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 给外部（SavedData 侧）复用的判定：这个对象是不是一个"UUID 型"的值。 */
    public static boolean looksLikeUuid(Object value) {
        if (value instanceof UUID) {
            return true;
        }
        if (value instanceof int[] arr) {
            return arr.length == 4;
        }
        if (value instanceof String s) {
            return parseUuid(s) != null;
        }
        if (value instanceof AbstractGolemEntity<?, ?>) {
            return true;
        }
        return value instanceof Entity;
    }
}

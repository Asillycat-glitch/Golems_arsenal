package a_silly_cat.golems_arsenal.network;

import a_silly_cat.golems_arsenal.guard.client.ClientAuthority;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 服务端 → 客户端的"受保护名单"。
 *
 * <p>为什么需要它：toaru 的 {@code toaru:gungnir_death(removed=true)} 是在<b>客户端</b>
 * 直接调 {@code ClientLevel.removeEntity(id, KILLED)}，服务端的门一个都不经过。
 * 客户端要判断"这次移除该不该拦"，只靠"有主"不够（真死也有主），必须知道
 * <b>服务端此刻还认为它活着</b>。</p>
 *
 * <p>名单只包含 liveSnapshot 里、有主、非客户端的傀儡 UUID；每 40 tick 全量重发一次
 * （幂等，丢包也能在下一轮恢复）。</p>
 */
public class ClientboundProtectRosterPacket {

    private static final int MAX_ENTRIES = 4096;

    private final List<UUID> ids;

    public ClientboundProtectRosterPacket(List<UUID> ids) {
        this.ids = ids;
    }

    public static void encode(ClientboundProtectRosterPacket msg, FriendlyByteBuf buf) {
        int n = Math.min(msg.ids.size(), MAX_ENTRIES);
        buf.writeVarInt(n);
        for (int i = 0; i < n; i++) {
            buf.writeUUID(msg.ids.get(i));
        }
    }

    public static ClientboundProtectRosterPacket decode(FriendlyByteBuf buf) {
        int n = buf.readVarInt();
        List<UUID> ids = new ArrayList<>(Math.max(0, Math.min(n, MAX_ENTRIES)));
        for (int i = 0; i < n; i++) {
            ids.add(buf.readUUID());
        }
        return new ClientboundProtectRosterPacket(ids);
    }

    public static void handle(ClientboundProtectRosterPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> ClientAuthority.accept(msg.ids));
        ctx.get().setPacketHandled(true);
    }
}

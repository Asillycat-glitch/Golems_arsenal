package a_silly_cat.golems_arsenal.guard.client;

import a_silly_cat.golems_arsenal.Golems_arsenal;
import a_silly_cat.golems_arsenal.guard.sanctuary.Anchor;
import a_silly_cat.golems_arsenal.init.ModNetwork;
import a_silly_cat.golems_arsenal.network.ClientboundProtectRosterPacket;
import dev.xkmc.modulargolems.content.entity.common.AbstractGolemEntity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 服务端 → 客户端的"受保护名单"发布器。
 *
 * <p>只发 UUID：客户端用它来判断"这次移除是不是该拦"。名单来源是 {@link Anchor#liveSnapshot()}
 * （服务端活体快照），过滤掉客户端实体、无主实体。</p>
 *
 * <p>为什么是每 40 tick 全量而不是增量：全量幂等，丢包/重连都能在下一轮自愈；
 * 名单规模是"玩家的傀儡数量"，几十个 UUID，成本可以忽略。</p>
 */
@Mod.EventBusSubscriber(modid = Golems_arsenal.MODID)
public final class ProtectRosterPublisher {

    private static final int INTERVAL_TICKS = 40;
    private static int ticks;

    private ProtectRosterPublisher() {
    }

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        // 2026-12-01：卡死取证心跳（agent 侧超过 10 秒收不到就 dump 全部线程栈）。
        try {
            a_silly_cat.golems_arsenal.guard.sanctuary.AgentBridge.heartbeat();
        } catch (Throwable ignored) {
        }
        if (++ticks % INTERVAL_TICKS != 0) {
            return;
        }
        push(event.getServer());
    }

    @SubscribeEvent
    public static void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            send(player, roster());
        }
    }

    private static void push(MinecraftServer server) {
        if (server == null) {
            return;
        }
        List<UUID> ids = roster();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            send(player, ids);
        }
    }

    private static void send(ServerPlayer player, List<UUID> ids) {
        try {
            ModNetwork.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                    new ClientboundProtectRosterPacket(ids));
        } catch (Throwable ignored) {
        }
    }

    /** 服务端活体快照里有主、非客户端的那批 UUID。 */
    private static List<UUID> roster() {
        List<UUID> ids = new ArrayList<>();
        try {
            for (AbstractGolemEntity<?, ?> golem : Anchor.liveSnapshot()) {
                if (golem == null || golem.level().isClientSide || golem.getOwnerUUID() == null) {
                    continue;
                }
                ids.add(golem.getUUID());
            }
        } catch (Throwable ignored) {
        }
        return ids;
    }
}

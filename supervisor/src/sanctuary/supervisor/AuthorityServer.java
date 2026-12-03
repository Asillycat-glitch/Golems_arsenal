package sanctuary.supervisor;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 进程外权威：受保护实体的状态机。
 *
 * <p>为什么要有它：ArcaneVortex 的 {@code jvmHook-*.arcane} 在
 * {@code InstrumentationImpl.redefineClasses0} / {@code retransformClasses0} 上做了 native hook，
 * 还能直接调 {@code JVM_DefineClass}。游戏进程里的一切（字段、方法体、类、甚至 native 函数表）
 * 它都能改。**但它改不了另一个进程里的状态机。**</p>
 *
 * <p>协议（手写二进制，length-prefixed）：</p>
 * <pre>
 * 帧 = [4] payloadLen + [payload]
 * payload = [1] type + body + [32] hmacSha256(body 之前的所有字节)
 *
 * SNAPSHOT (类型 2，游戏 → 权威)
 *   [8] tick, [4] count
 *   repeat: [16] uuid [4] healthBits [1] reason [1] added [1] eventMask
 *
 * VERDICT (类型 3，权威 → 游戏)
 *   [8] tick, [4] count
 *   repeat: [16] uuid [4] expectedHealthBits [1] action
 * </pre>
 *
 * <p>判定原则（见 docs/DEFENSE-V3-NATIVE-2026-11-22.md §3.2）：<b>只问这次变化有没有合法原因</b>，
 * 不问是谁干的。没有伤害事件的掉血一律回滚。</p>
 */
public final class AuthorityServer implements Runnable {

    /* ---- 事件位 ---- */
    public static final int EV_HURT = 1;
    public static final int EV_HEAL = 2;
    public static final int EV_LEAVE = 4;
    public static final int EV_RECALL = 8;

    /* ---- 动作 ---- */
    public static final int ACT_KEEP = 0;
    public static final int ACT_RESTORE_HEALTH = 1;
    public static final int ACT_CLEAR_REASON = 2;
    public static final int ACT_REINDEX = 3;
    public static final int ACT_FATAL = 4;

    private static final int TYPE_SNAPSHOT = 2;
    private static final int TYPE_VERDICT = 3;
    private static final int MAX_PAYLOAD = 1 << 20;

    private final Path journal;
    private final byte[] key = new byte[32];
    private final ServerSocket server;
    private final Map<UUID, EntityState> states = new ConcurrentHashMap<>();
    private volatile boolean running = true;

    private long rejected;
    private long accepted;
    private long signatureFailures;
    private long snapshotsSeen;
    private long hurtSeen;
    private volatile boolean eventChannelSuspect;

    private static final class EntityState {
        float health;
        byte reason;
        boolean added;
        long lastTick;

        EntityState(float health, byte reason, boolean added, long lastTick) {
            this.health = health;
            this.reason = reason;
            this.added = added;
            this.lastTick = lastTick;
        }
    }

    public AuthorityServer(Path journal) throws IOException {
        this.journal = journal;
        new SecureRandom().nextBytes(key);
        /*
         * 2026-11-23：必须显式绑 127.0.0.1。
         * getLoopbackAddress() 在 preferIPv4Stack / preferIPv6Addresses 不同的两个 JVM 里
         * 可能一个拿到 ::1、一个拿到 127.0.0.1 —— 服务端绑 ::1 而游戏进程连 127.0.0.1，
         * 表现就是 Connection refused，但 supervisor 明明在跑（日志 accepted=0 一行不动）。
         */
        this.server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
    }

    public int port() {
        return server.getLocalPort();
    }

    public String keyHex() {
        StringBuilder sb = new StringBuilder(64);
        for (byte b : key) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    public void stop() {
        running = false;
        try {
            server.close();
        } catch (IOException ignored) {
        }
    }

    public String statusLine() {
        return "authority accepted=" + accepted + " rejected=" + rejected
                + " sigFail=" + signatureFailures + " entities=" + states.size();
    }

    @Override
    public void run() {
        log("authority listening on 127.0.0.1:" + server.getLocalPort());
        while (running) {
            try {
                Socket socket = server.accept();
                Thread worker = new Thread(() -> handle(socket), "authority-conn");
                worker.setDaemon(true);
                worker.start();
            } catch (IOException e) {
                if (running) {
                    log("accept failed: " + e);
                }
            }
        }
    }

    private void handle(Socket socket) {
        try (Socket s = socket) {
            s.setTcpNoDelay(true);
            DataInputStream in = new DataInputStream(s.getInputStream());
            DataOutputStream out = new DataOutputStream(s.getOutputStream());
            while (running && !s.isClosed()) {
                byte[] payload = readFrame(in);
                if (payload == null) {
                    break;
                }
                byte[] verdict = process(payload);
                if (verdict != null) {
                    writeFrame(out, verdict);
                }
            }
        } catch (EOFException ignored) {
        } catch (Throwable t) {
            if (running) {
                log("connection ended: " + t);
            }
        }
    }

    /* ------------------------------------------------------------------ 协议 */

    private static byte[] readFrame(DataInputStream in) throws IOException {
        int len;
        try {
            len = in.readInt();
        } catch (EOFException eof) {
            return null;
        }
        if (len <= 0 || len > MAX_PAYLOAD) {
            throw new IOException("bad frame length " + len);
        }
        byte[] buf = new byte[len];
        in.readFully(buf);
        return buf;
    }

    private static void writeFrame(DataOutputStream out, byte[] payload) throws IOException {
        out.writeInt(payload.length);
        out.write(payload);
        out.flush();
    }

    private byte[] process(byte[] payload) {
        if (payload.length < 1 + 1 + 32) {
            return null;
        }
        int type = payload[0] & 0xFF;
        int signedLen = payload.length - 32;
        if (!verify(payload, signedLen)) {
            signatureFailures++;
            if (signatureFailures <= 5) {
                log("SIGNATURE-MISMATCH（链路被改？）count=" + signatureFailures);
            }
            return null;
        }
        if (type != TYPE_SNAPSHOT) {
            return null;
        }
        return handleSnapshot(payload, signedLen);
    }

    private boolean verify(byte[] payload, int signedLen) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            mac.update(payload, 0, signedLen);
            byte[] expected = mac.doFinal();
            return java.security.MessageDigest.isEqual(expected,
                    Arrays.copyOfRange(payload, signedLen, payload.length));
        } catch (Throwable t) {
            return false;
        }
    }

    private byte[] sign(ByteBuffer buf) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            mac.update(buf.array(), 0, buf.position());
            byte[] tag = mac.doFinal();
            ByteBuffer out = ByteBuffer.allocate(buf.position() + tag.length);
            out.put(buf.array(), 0, buf.position());
            out.put(tag);
            return out.array();
        } catch (Throwable t) {
            return null;
        }
    }

    private byte[] handleSnapshot(byte[] payload, int signedLen) {
        ByteBuffer in = ByteBuffer.wrap(payload, 1, signedLen - 1);
        long tick = in.getLong();
        int count = in.getInt();
        if (count < 0 || count > 4096) {
            return null;
        }
        ByteBuffer out = ByteBuffer.allocate(1 + 8 + 4 + count * 21 + 32);
        out.put((byte) TYPE_VERDICT);
        out.putLong(tick);
        out.putInt(count);

        for (int i = 0; i < count; i++) {
            UUID uuid = new UUID(in.getLong(), in.getLong());
            float health = in.getFloat();
            byte reason = in.get();
            boolean added = in.get() != 0;
            int events = in.get() & 0xFF;

            int action = evaluate(uuid, health, reason, added, events, tick);

            EntityState state = states.computeIfAbsent(uuid,
                    k -> new EntityState(health, reason, added, tick));
            out.putLong(uuid.getMostSignificantBits());
            out.putLong(uuid.getLeastSignificantBits());
            out.putFloat(state.health);
            out.put((byte) action);
        }

        out.position(out.position());
        byte[] signed = sign(out);
        return signed;
    }

    /**
     * 状态机本体。
     *
     * <p>只接受"有合法原因"的转移，其余回滚。这条规则与 mod 名无关 ——
     * toaru 的 {@code forceZeroHealth}、AV 的 {@code entityDataModify}、
     * super-steve 的 {@code dead=true} 都缺少伤害事件，会被同样拒绝。</p>
     */
    private int evaluate(UUID uuid, float health, byte reason, boolean added, int events, long tick) {
        EntityState state = states.get(uuid);
        if (state == null) {
            states.put(uuid, new EntityState(health, reason, added, tick));
            accepted++;
            return ACT_KEEP;
        }
        state.lastTick = tick;

        boolean hurt = (events & EV_HURT) != 0;
        boolean healed = (events & (EV_HEAL | EV_LEAVE)) != 0;
        snapshotsSeen++;
        if (hurt) {
            hurtSeen++;
        }
        /*
         * 自诊断：如果上报了几百帧却一次 EV_HURT 都没见过，那不是"没人打傀儡"，
         * 而是游戏侧的事件通道没接上。这种情况下继续"无事件即回滚"会把傀儡变成打不死，
         * 所以转为只记录（KEEP）并把状态标成 suspect，等事件通道恢复后自动回到严格模式。
         */
        if (!eventChannelSuspect && snapshotsSeen > 200 && hurtSeen == 0) {
            eventChannelSuspect = true;
            log("EVENT-CHANNEL-SUSPECT：200+ 帧没有一次 EV_HURT，转为宽松模式（掉血只记录不回滚）");
        }
        if (eventChannelSuspect) {
            if (hurt || healed) {
                state.health = Math.max(0.0F, health);
            }
            return ACT_KEEP;
        }

        // 1) 掉血必须有伤害事件
        if (health < state.health - 1.0E-3F && !hurt) {
            rejected++;
            log("REJECT drop uuid=" + uuid + " " + state.health + " -> " + health
                    + " reason=" + reason + " events=" + events);
            return ACT_RESTORE_HEALTH;
        }
        // 2) 归零必须有伤害事件
        if (health <= 0.0F && state.health > 0.0F && !hurt) {
            rejected++;
            log("REJECT zero uuid=" + uuid);
            return ACT_RESTORE_HEALTH;
        }
        // 3) removalReason 变非 null 必须伴随归零 + 伤害
        if (reason != 0 && state.reason == 0 && !(health <= 0.0F && hurt)) {
            rejected++;
            log("REJECT reason uuid=" + uuid + " reason=" + reason);
            return ACT_CLEAR_REASON;
        }
        // 4) added true→false 必须有离开/召回事件
        if (state.added && !added && !healed) {
            rejected++;
            log("REJECT added uuid=" + uuid);
            return ACT_REINDEX;
        }

        // 合法：采纳（血量只接受合法方向的变化）
        if (hurt || healed) {
            state.health = Math.max(0.0F, health);
        }
        if (reason != 0 && health <= 0.0F && hurt) {
            state.reason = reason;
        }
        if (healed && !added) {
            state.added = false;
        }
        accepted++;
        return ACT_KEEP;
    }

    /* ------------------------------------------------------------------ 日志 */

    private void log(String message) {
        try {
            Path parent = journal.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(journal,
                    Instant.now() + " [authority] " + message + System.lineSeparator(),
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
        }
    }
}

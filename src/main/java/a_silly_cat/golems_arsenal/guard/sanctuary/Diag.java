package a_silly_cat.golems_arsenal.guard.sanctuary;

import a_silly_cat.golems_arsenal.compat.artifact.DamageAdmission;
import a_silly_cat.golems_arsenal.guard.HealthLedger;
import a_silly_cat.golems_arsenal.guard.combat.CombatAdmission;

/**
 * 诊断汇总（{@code /ga guard diag}）。
 *
 * <p>2026-12-01：旧 jar 里的 {@code /ga guard diag} 只存在于线上构建（回收码），
 * {@code src/} 一直没有；这里按**本 build 实际拥有的组件**重建一份，
 * 缺失的（native / worldIndex）明确标 {@code n/a}，不要假装有。</p>
 *
 * <p>一行一个 section，便于直接贴到日志/对话里排查。</p>
 */
public final class Diag {

    private Diag() {
    }

    public static String text() {
        StringBuilder sb = new StringBuilder("[diag]");
        row(sb, "mode", String.valueOf(Sanctuary.mode()));
        row(sb, "agent", AgentBootstrap.isInstalled() ? "attached" : "off");
        row(sb, "agentRuntime", AgentBridge.agentStatusLine());
        row(sb, "sanctuary", Sanctuary.statusLine());
        row(sb, "removal", RemovalGuard.statusLine());
        row(sb, "index", IndexGuard.statusLine());
        row(sb, "identity", IdentityGuard.statusLine());
        row(sb, "watchdog", Watchdog.statusLine());
        row(sb, "health", HealthLedger.statusLine());
        row(sb, "projection", Projection.statusLine());
        row(sb, "damage", CombatAdmission.status() + " " + DamageAdmission.strictStatus());
        row(sb, "attributes", AttributeGuard.statusLine());
        row(sb, "disk", DiskShield.statusLine());
        row(sb, "canary", GuardCanary.statusLine());
        row(sb, "flagguard", FlagGuard.statusLine());
        row(sb, "motionguard", MotionGuard.statusLine());
        row(sb, "saveddata", SavedDataGuard.statusLine());
        row(sb, "dataitem", AgentBridge.dataItemCount() + " denied=" + AgentBridge.dataItemDenied());
        row(sb, "fieldGate", fieldGate());
        row(sb, "native", AgentBridge.nativeStatusLine());
        row(sb, "jvmtiDenied", jvmtiDenied());
        row(sb, "jvmtiSites", jvmtiSites());
        row(sb, "selfGuard", selfGuardStatus());
        row(sb, "uuidVault", uuidVault());
        row(sb, "clientRoster", a_silly_cat.golems_arsenal.guard.client.ClientAuthority.statusLine());
        row(sb, "worldIndex", "n/a (WorldIndexGuard 未回填)");
        return sb.toString();
    }

    private static void row(StringBuilder sb, String key, String value) {
        sb.append('\n').append(key).append('=').append(value == null ? "?" : value);
    }

    /** JVMTI 表门拒绝次数（bootstrap 层 GuardRuntime.jvmtiDenied）。 */
    private static String jvmtiDenied() {
        try {
            Class<?> runtime = Class.forName("sanctuary.agent.GuardRuntime");
            Object value = runtime.getMethod("jvmtiDenied").invoke(null);
            return value instanceof Number n ? String.valueOf(n.longValue()) : "?";
        } catch (Throwable ignored) {
            return "agent=off";
        }
    }

    /** 被拒的 op@调用方（回答"是谁在 retransform"）。 */
    private static String jvmtiSites() {
        try {
            Class<?> runtime = Class.forName("sanctuary.agent.GuardRuntime");
            Object value = runtime.getMethod("jvmtiSites").invoke(null);
            return value == null ? "?" : String.valueOf(value);
        } catch (Throwable ignored) {
            return "agent=off";
        }
    }

    /** C3：类字节钉住状态（pin/dirty/restored）。 */
    private static String selfGuardStatus() {
        try {
            Class<?> runtime = Class.forName("sanctuary.agent.GuardRuntime");
            Object value = runtime.getMethod("selfGuardStatus").invoke(null);
            return value == null ? "?" : String.valueOf(value);
        } catch (Throwable ignored) {
            return "agent=off";
        }
    }

    /** C4：native UUID 金库（uuids / recovered）。 */
    private static String uuidVault() {
        try {
            Class<?> runtime = Class.forName("sanctuary.agent.GuardRuntime");
            Object value = runtime.getMethod("vaultStatusLine").invoke(null);
            return value == null ? "?" : String.valueOf(value);
        } catch (Throwable ignored) {
            return "agent=off";
        }
    }

    /** 字段门计数：applied / still / reapplied（只记技术事实）。 */
    private static String fieldGate() {
        try {
            Class<?> runtime = Class.forName("sanctuary.agent.GuardRuntime");
            Object value = runtime.getMethod("gateLine").invoke(null);
            return value == null ? "?" : String.valueOf(value);
        } catch (Throwable ignored) {
            return "agent=off";
        }
    }
}

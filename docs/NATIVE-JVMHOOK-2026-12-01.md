# JNI 表门（`sanctuary-win-x86_64.arcane`）：构建 / 测试 / 诊断（2026-12-01）

> 对象：`native/sanctuary_jvmhook.c` + `native/sanctuary_vault.c` → `sanctuary-win-x86_64.arcane`
> → `sanctuary-agent.jar` → `src/main/resources/sanctuary-agent.jar`
> 分支：`experiment/background-refraction`（agent / native 源码只在这条线；`main` 不含）

---

## 0. 结论（先看这五条）

1. **一直是"有产物、没构建文件"。**
   `native/` 下只有 `.c` 和预编译的 `.arcane / .lib / .pdb`，**没有任何构建脚本**。
   generic 分支的 `native/build.ps1` 编的是另一个 DLL（`probe.c`/`selfguard.c` 的完整性探针），**不编这个文件**。
   → 这个 DLL 只能靠某次手工 `cl.exe` 的产物，重建不了。

2. **从来没法测。**
   `install()` 里 `bind_java()` 要 `FindClass("sanctuary/agent/GuardRuntime")`，
   所以只有"MC + agent 已挂"的进程才能跑；失败只返回负数，没有原因、没有断言、没有入口。

3. **没有 diag。**
   `NativeLoader.blockedCount()` 与 `GuardRuntime.jvmtiDenied()` **没有任何调用点**
   （`git grep -n 'blockedCount\|jvmtiDenied'` → 只有定义处）；
   `/ga guard diag` 在 experiment 线里直接写 `native=n/a`（`Diag.java`）。
   → DLL 里的计数存在，但没有任何界面能读到。

4. **真 bug：JVMTI 表门恒不安装。**
   `install_jvmti_gate()` 需要 `g_vm`，而 `g_vm` 只在 `Agent_OnAttach` 里赋值。
   实际使用的是 `System.load` + `Java_..._install()` 这条路径 → `g_vm == NULL` → 恒返回 `-31`；
   并且 `install_hook()` **把返回值丢掉了**，日志里完全看不出来。
   → 2026-11-30 加的"JVMTI 表门"从来没有生效过。

5. **部署脚本本身也是坏的。**
   `dev/ship.ps1` 是无 BOM 的 UTF-8（含中文与 emoji），Windows PowerShell 5.1 按 GBK 解码后
   **语法解析失败**（`缺少右"}"`）。已修为 UTF-8 with BOM，`Parser::ParseFile` 通过。

---

## 1. 它到底拦什么

| 层 | 被替换的入口 | 回调 | 判据在哪 |
|---|---|---|---|
| JNI 字段写 | `SetObjectField` / `SetFloatField` / `SetDoubleField`（全局共享 `JNINativeInterface_` 表，原地 `VirtualProtect` 改写） | `GuardRuntime.nativeFieldWrite(Object, String)` | `GuardRuntime.java:519-535`：`trusted() \|\| !isExempt(target)` → 放行 |
| JVMTI 表 | `RedefineClasses` / `RetransformClasses` / `AddCapabilities`（`jvmtiInterface_1` 表） | `GuardRuntime.nativeJvmtiAllowed(String)` | `GuardRuntime.java:1541-1553`：只有 `trusted()` 放行 |

**只覆盖"表"这一层**：

- ✅ 任何线程、任何 mod 通过 JNI 表写字段；
- ✅ 任何走 `jvmtiEnv` 表的 redefine / retransform / addCapabilities；
- ❌ Java `PUTFIELD`（那是 agent `FieldWriteVisitor` 的活）；
- ❌ `Unsafe` / `VarHandle` / 直接内存写；
- ❌ 自带函数指针、或直接调 `jvm.dll` 导出的 native 代码（见 §5 的 AV 通道）。

---

## 2. 本轮改了什么（逐文件）

### `native/sanctuary_jvmhook.c`

| 改动 | 位置 | 作用 |
|---|---|---|
| `install()` 里 `(*env)->GetJavaVM(env, &g_vm)` | `Java_sanctuary_agent_NativeLoader_install` | 修掉 §0-4：表门现在真的能装（实测 `gate=1`） |
| `g_gate_status` + 每个失败分支写码 | `install_jvmti_gate` | `-31` 拿不到 VM / `-32` 拿不到 env / `-33` 拿不到回调 / `-34/35` 表或保护失败 |
| `g_allowed` / `g_blocked` / `g_last_site` / `g_jvmtiBlocked` | `java_allows` / `java_jvmti_allows` | 计数从桩里搬出来，避免"拒绝时两边各加一次" |
| 新导出 `allowed` / `gate` / `lastSite` / `diag` | 文件尾部 | 给 Java 侧 statusLine 与 `/ga guard diag` 用 |
| 新导出 `Java_sanctuary_jvmhook_HookTest_writeFloat/writeDouble/writeObject/read*` | 文件尾部 | **离线测试入口**：直接调 `(*env)->SetXxxField`，走已打补丁的表 |

### `native/build.ps1`（新）

- 自动找 JDK（`JAVA_HOME` → `D:\Java\zulu17*` → `~/.gradle/jdks/*`）与 zig（`pip ziglang` → `PATH`）；
- `zig cc -shared` 编 `sanctuary_jvmhook.c + sanctuary_vault.c`；
- **解析 PE 导出表**，断言 12 个 JNI 符号齐全（少一个 → `System.load` 成功、调用时 `UnsatisfiedLinkError`，这个坑以前踩过）；
- 落盘 `native/sanctuary-win-x86_64.arcane`，打印 size / sha256。

### `native/test.ps1` + `native/test/src/**`（新）

- `sanctuary/agent/{NativeLoader,GuardRuntime}.java`：JNI **只按"类名+方法名+签名"绑定**，所以这两个桩就能在没有 MC、没有 agent 的普通 JVM 里把整条链跑起来；
- `sanctuary/jvmhook/HookTest.java`：18 条断言（见 §3）。

### `sanctuary-agent/build.ps1`

- JDK / ASM 自动查找（原来写死 `C:\Users\24404\...`，且会把 `asm-*-sources.jar` 当成 ASM 打进去）；
- 默认先跑 `native/build.ps1`（`-SkipNative` 可跳过），并核对打进 jar 的 DLL sha256；
- `$ErrorActionPreference` 从 `Stop` 改为 `Continue` + 显式检查退出码（javac 的 note 走 stderr，Stop 下会被当成终止错误）；
- 文件改为 UTF-8 with BOM。

### `sanctuary-agent/src/sanctuary/agent/{NativeLoader,GuardRuntime}.java`

- `NativeLoader`：新增 `allowed/gate/lastSite/diag` 四个 native + `statusLine()/diagLine()/publishDiag()`；
  install 日志从 `native install code=…` 变成 `… code=… gate=installed`。
- `GuardRuntime`：新增 `setNativeDiag/nativeDiag`（bootstrap 层）。
  **为什么绕这一圈**：`NativeLoader` 在 agent jar 里，mod 的 classloader 看不到；
  `GuardRuntime` 在 bootstrap 层，mod 用反射就能读到（`AgentBridge` 早就是这么拿 `protectedIds` 的）。

### mod 侧（experiment）

- `AgentBridge.nativeStatusLine()`：先尝试 `sanctuary.agent.NativeLoader.publishDiag()` 刷新，再读 `GuardRuntime.nativeDiag()`；
- `Diag.text()`：`native=n/a` → 真实状态；新增 `jvmtiDenied=` 一行。

---

## 3. 怎么跑（可复制）

```powershell
# 1) 构建（自动找 JDK/zig，断言导出）
powershell -ExecutionPolicy Bypass -File .\native\build.ps1
#   built ...\native\build\sanctuary-jvmhook.dll (231936 bytes, 23 exports)
#   sha256: 1667E326C284C6904017A6006E0E16D98FA974566CD74D63F9FF3A61C383420E
#   BUILD OK

# 2) 离线验收（普通 JVM，无 MC / 无 agent）
powershell -ExecutionPolicy Bypass -File .\native\test.ps1 -SkipBuild
#   18 条 PASS + TEST_OK

# 3) 重建 agent 并把新 DLL 打进 agent jar（默认会先重编 native）
powershell -ExecutionPolicy Bypass -File .\sanctuary-agent\build.ps1
#   embedded native sha256 1667E3…（必须与第 1 步一致）

# 4) 把新的 agent jar 铺进 mod 资源（否则打包进去的还是旧 agent）
Copy-Item .\sanctuary-agent\sanctuary-agent.jar     .\src\main\resources\sanctuary-agent.jar -Force
Copy-Item .\sanctuary-agent\sanctuary-bootstrap.jar .\src\main\resources\sanctuary-bootstrap.jar -Force
```

实测输出（2026-12-01）：

```
  PASS pre-install: 表未被替换（写直接生效）
  PASS install()==1
  PASS gate()==1 (JVMTI 表门已装)
  PASS vault init/selftest
  PASS jvmtiProbe 可调用
  PASS deny: float 未被改写 / double / object
  PASS deny: blocked 计数 +3
  PASS deny: lastSite=jni.SetObjectField
  PASS deny: 回调确实进了 Java
  PASS allow: float 已改写 / double / object
  PASS allow: blocked 不再增长
  PASS diag 非空 / 含 installed=1 / 含 gate=1
[test] diag: loaded=1 installed=1 code=1 jnitable{allow=3 deny=3 last=jni.SetObjectField} jvmti{gate=1 deny=0 last=none} vm=yes
TEST_OK
```

**"pre-install" 那条是阴性对照**：它证明补丁前写是通的、补丁后才被拦——
否则"写没变"也可能只是测试方法本身没生效。

---

## 4. `/ga guard diag` 现在会多出两行

```
native=native=on installed=true blocked=0 allowed=12 gate=installed last=jni.SetFloatField | loaded=1 installed=1 code=1 jnitable{allow=12 deny=0 last=jni.SetFloatField} jvmti{gate=1 deny=3 last=RetransformClasses} vm=yes
jvmtiDenied=3
```

判读：

| 现象 | 含义 |
|---|---|
| `gate=-31` | 还是没拿到 JavaVM（不该再出现；出现说明 DLL 是旧的） |
| `gate=1` 且 `jvmtiDenied` 增长 | 有第三方在调 `Redefine/Retransform/AddCapabilities`，已被拒 |
| `blocked>0` 且 `last=jni.SetFloatField` | 有 native 代码在写我们受保护实体的字段，已被拒 |
| `installed=false` | `bind_java` 失败（GuardRuntime 不在、或方法签名变了） |

---

## 5. 现在能看到什么 / 看不到什么

**能看到**

- 所有经 JNI 表的字段写（含第三方 mod 的 native 组件）；
- 所有经 `jvmtiEnv` 表的 redefine / retransform / addCapabilities。

**看不到（写清楚，省得下一轮误判）**

1. Java 层 `PUTFIELD` —— 那是 agent `FieldWriteVisitor` 的覆盖范围；
2. `Unsafe` / `VarHandle` —— 需要改调用点（agent 已有 `unsafePutX/varHandleSet`）；
3. **ArcaneVortex 的 `NativeAgentBridge` 通道**：
   toaru 正是通过它注册 `IClassTransformer` 并 retransform
   `Entity / LivingEntity / Player / ServerPlayer / LocalPlayer`
   （`_toaru_full/dev/othinus/toaru/GungnirArcaneRuntimeBridge.java:215-229`），
   然后在这些原版方法里塞入 `health/alive/dying/removed/reason` 的读侧包装（`:251-389`）。
   AV 的 retransform 是否经过**共享的** `jvmtiInterface_1` 表、还是自己缓存的函数指针，
   决定我们这次修好的表门能不能拦到它 —— **必须进游戏实测**（看 `jvmtiDenied` 有没有涨）。
4. 手动映射的 PE / 直接 `mov [addr], xmm0` —— 同进程 native 写内存，表门管不到；
   `vault` 的 VEH 只能"发现并计数"，不能阻止。

---

## 6. 风险与二分开关

| 风险 | 说明 | 开关 |
|---|---|---|
| 表门现在**只拒守卫类**（C1） | 非守卫类的 retransform 一律转发；守卫类（`a_silly_cat/golems_arsenal/**`、`sanctuary/agent/**`）的 retransform/redefine 被**静默**拒绝（C2） | `-Dsanctuary.jnitable=false` 关整个 DLL；`-Dsanctuary.jvmtitable=false` 让守卫类也放行 |
| JNI 静态字段写被拦（C1） | `SetStatic*Field` 命中我们自己的类时拒绝；实例字段仍按 `isExempt` 判 | 同上 |
| 离线测试 ≠ MC 内行为 | 只证明"表被替换 + 回调可达 + 拒绝生效 + 不抛异常" | — |

**建议的验证顺序**

1. 直接用 `-Dsanctuary.jnitable=false` 跑一局做基线（确认没回归）；
2. 打开表门再跑一局，看 `native=` 行 `gate=1`、`blocked/allowed` 是否随战斗增长；
3. 用 toaru 的枪打傀儡：`jvmtiDenied` 若增长，说明它的 AV retransform 走的是共享表 → 已被我们拦；
4. 若出现 `NoClassDefFoundError` / toaru 功能异常，先关表门复测，再决定是否要"只拒我们认识的类"。

---

## 6b. 策略变更：C1 / C2 / C3（2026-12-01 晚）

> 起因：实测"一律拒绝"会让第三方 mod 吃到 `java.lang.InternalError`（见 §8 的 agent 测试），
> 这是"误伤"而不是"防御"。改成按目标类过滤。

| 项 | 改动 | 位置 |
|---|---|---|
| **C1** | 只拒 `a_silly_cat/golems_arsenal/**` 与 `sanctuary/agent/**` 的 retransform/redefine；其它一律转发。类名用 JVMTI `GetClassSignature` 取（JNI 没有 `GetClassName`） | `native/sanctuary_jvmhook.c` |
| **C1b** | JNI 侧补挂 `SetStaticObjectField/Int/Long/Float/Double`；Java 侧 `nativeFieldWrite` 增加"目标是 Class 且属于我们自己"的拒绝分支（判据状态都是 static） | `sanctuary_jvmhook.c` + `GuardRuntime.nativeFieldWrite` |
| **C1c** | `AddCapabilities` 不再拦截（后 attach 的 agent/JFR 需要它；真正的门在 redefine/retransform） | `hook_AddCapabilities` |
| **C2** | 拒绝时返回 `JVMTI_ERROR_NONE`（静默），不再让调用方抛 `InternalError` | 同 C1 |
| **C3** | `SelfGuard` 钉住范围加 `compat/artifact/`（`DamageAdmission`）与 `mixin/`；状态推进 `GuardRuntime`，`/ga guard diag` 新增 `selfGuard=` | `SelfGuard.java`、`GuardRuntime.java`、`Diag.java` |

**离线验收**（`native/test.ps1` 第二阶段，真实 `-javaagent`）：

```
[agent] retransform(normal-class) OK (silent)      ← C1：普通类照常放行
PASS normal retransform 未被拦
[agent] retransform(guard-class) OK (silent)       ← C2：守卫类静默拒绝（不抛 InternalError）
PASS guard retransform 被静默拒绝
[agent] redefine(guard-class) OK (silent)          ← C1：Redefine 同样按类过滤
PASS guard redefine 被静默拒绝
[agent] retransform(guard-allowed) OK (silent)     ← trusted 作用域仍可改（SelfGuard 自愈）
PASS guard retransform 在 trusted 下放行
AGENT_TEST_OK
```

**C 的边界**（下一轮如果又被突破，按这个分型）：

| 形态 | 观测 | 下一步 |
|---|---|---|
| 守卫类字节变了 | `selfGuard` 的 `restored/rewrites` 涨；`jvmtiSites` 指向别人 | C1 生效中；若仍被改，说明对方绕过表（自持函数指针/Unsafe）→ 上 C4/C5 |
| 守卫类没变但判定错 | `jvmtiSites=none`，`PROTECTED`/`SEALED_HEALTH` 异常 | 改的是状态不是代码 → C4（状态搬 native 金库） |
| 表门失效 | `native=… gate≠1` | C5（表项巡检）+ C6（进程外权威） |

---

## 7. 复现证据（命令）

```powershell
# 打包进 agent jar 的 DLL 与刚构建的是否同一份
Add-Type -AssemblyName System.IO.Compression.FileSystem
$z=[System.IO.Compression.ZipFile]::OpenRead('.\src\main\resources\sanctuary-agent.jar')
($z.Entries | ? FullName -eq 'sanctuary-win-x86_64.arcane').Length
$z.Dispose()
(Get-FileHash .\native\sanctuary-win-x86_64.arcane -Algorithm SHA256).Hash
# → 231936 / 1667E326C284C6904017A6006E0E16D98FA974566CD74D63F9FF3A61C383420E
```

```powershell
# 所有 .ps1 的语法体检（本次就是靠它发现 dev/ship.ps1 根本解析不了）
Get-ChildItem -Recurse -Filter *.ps1 | ? FullName -notmatch '\\build\\|\\out\\' | % {
  $t=$null;$e=$null; [void][System.Management.Automation.Language.Parser]::ParseFile($_.FullName,[ref]$t,[ref]$e)
  if($e.Count){ "FAIL $($_.FullName): $($e[0].Message)" } else { "ok   $($_.Name)" }
}
```

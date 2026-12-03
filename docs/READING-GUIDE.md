# 怎么读这个仓库（给下一个会话）

> 目标：**15 分钟内搞清楚"我在哪、要读哪条线、这条线里谁负责什么"**，不重复走"读错 worktree → 得出错误结论"的老路。
> 本文件只讲读法，不改任何结构。

---

## 0. 三十秒定位（每条命令都可直接跑）

```powershell
pwd
git rev-parse --abbrev-ref HEAD      # 当前在哪个分支
git worktree list                    # 同一仓库挂了哪些工作目录（关键！）
git branch -vv                       # 每个分支指向哪个提交 / 是否 ahead
```

判定规则：

| 当前分支 | 你读到的是哪条线 | 该不该在这里下"防御有没有实现"的结论 |
|---|---|---|
| `experiment/background-refraction` | 武器 / 光影 / VFX 实验线，**只带旧版防御子集** | ❌ 不能 |
| `defense/generic-t1` | **防御主线**（Sanctuary / agent / 客户端守卫 / 索引自愈） | ✅ 只有这里能 |
| `testbench` | 私有测试台 | ❌ 不能 |
| `main` | 发布线，**不含 agent / native** | 只能用来读"干净版玩法" |

> 2026-12-01 的教训：只在 `experiment` 里读，就会得出"仓库没有 `WorldIndexGuard` / `DataWriteGuard` / `/ga guard diag`"——全部是错的。

---

## 1. 我要读的是哪条线？（先问自己）

1. **玩法/武器/VFX** → 本目录（`golems_arsenal`，experiment）。
2. **防御/守护/agent** → `..\golems_arsenal-generic`（`defense/generic-t1`）。
3. **测试台/刺激命令** → `..\golems_arsenal-testbench`（`testbench`）。
4. **干净发布基线** → `main` 分支（`git show main:src/...` 或临时 worktree）。

`git worktree list` 会直接告诉你这三个目录的真实路径，不要凭记忆拼路径。

---

## 2. 防御线的阅读顺序（按依赖，不按目录字母）

```
Config                      # 开关与默认值（先看这个，后面所有"默认行为"都有答案）
guard/sanctuary/Sanctuary   # 事件入口：攻击 / 死亡 / 掉落 / 进世界 / 服务端启动
  ├ RemovalGuard            # setRemoved / onRemovedFromWorld 门
  ├ IndexGuard              # 索引 / tickList / levelCallback
  ├ IdentityGuard           # UUID 轮换
  ├ AttributeGuard          # MAX_HEALTH 修饰符与地板
  └ Projection / SanctuaryScopes
guard/HealthLedger          # 账本 expected（唯一权威）
guard/HealthLedgerData      # 账本落盘（SavedData，名字：golems_arsenal_health_ledger）
guard/sanctuary/Anchor      # 快照 / 重建 / liveSnapshot()
guard/SoulRegistry          # SOULS / PROJECTIONS / TOKENS（身份与血量的封装）
guard/field/BlindFieldShadow# 每 tick 字段恢复（isAddedToWorld / dead / deathTime / removalReason）
guard/sanctuary/RawHealthSync# 每 tick raw→客户端同步（resyncs/failures 计数）
guard/index/WorldIndexGuard # 索引/tick/section 自愈（54KB，最后读）
guard/client|index 下的 Client*  # 客户端权威与拆包
mixin/（43 条）              # 与上面类一一对照，看"哪条路被 hook 住"
sanctuary-agent/（仅本目录有源码） # agent 层：GuardRuntime / SanctuaryTransformer / Quarantine / SelfGuard / Scrubber
native/ + supervisor/        # JNI 表桩、金库、进程外权威（读不读取决于问题）
```

读每一层只问三件事：**谁调它 / 它判什么 / 它失败时谁兜底**。

---

## 3. 判定"某个功能到底有没有"的三步法

```powershell
# ① 全仓（不含 .git/build）找符号
git grep -n "WorldIndexGuard" -- '*.java' | Select-Object -First 5
# ② 在所有分支/历史里找（判断"是不是在别的线"）
git log --all --oneline -S"WorldIndexGuard" -- '*.java'
# ③ 确认它在哪个分支的树里
git ls-tree -r --name-only defense/generic-t1 | Select-String 'WorldIndexGuard'
```

**规则**：任何"没有实现 / 是死代码 / 只在 jar 里"的结论，必须附 `分支 + 文件:行号`；
只给"我看了 src 没有"，一律视为无效结论（这就是上一轮翻车的原因）。

---

## 4. 判定"两套实现是否重复"的三步法

1. **同职责类**：搜关键词（`resync` / `deathTime` / `persistentData` / `SavedData` / `isAlliedTo`），看是否已有同名/同职责类；
2. **注册面**：看 `golems_arsenal.mixins.json` 的 `mixins` / `client` 是否已经有人 hook 了同一目标方法；
3. **节奏面**：重复实现通常表现为**两条每 tick 循环**（`liveSnapshot()` 被几个类各遍历一次）——
   `git grep -n "liveSnapshot()"` 数一下调用点，就知道有没有叠加。

---

## 5. 产物识别（jar 家族）

| 家族 | 命名 | 判别方法 |
|---|---|---|
| 正式 | `golems_arsenal-0.3.jar` | `gradlew build`；已 reobf 成 SRG（类里是 `m_xxxxx_`） |
| 测试台 | `*-testbench-<bytes>-<时间>.jar` | 含 `testbench/` 包与 `*.testbench.mixins.json` |
| 防御快照 | `*-c2c3-<feature>-before-*.jar` | 手工"改动前"备份 |
| 线上产线 | `*-c2c3-forceregister.jar.bak-<时间>` | 含 `guard/index/WorldIndexGuard`、`guard/ProtectedEntityPolicy`、`guard/sanctuary/DataWriteGuard` |

快速指纹（不用解压看代码）：

```powershell
Add-Type -AssemblyName System.IO.Compression.FileSystem
$z=[System.IO.Compression.ZipFile]::OpenRead($jar); $n=$z.Entries.FullName; $z.Dispose()
$n -match 'WorldIndexGuard|DataWriteGuard|ProtectedEntityPolicy|testbench/'
```

---

## 6. 已知的坑（都踩过）

1. **只在 experiment worktree 读 → 误判"没实现"**（本次最大教训）。
2. **SRG vs official**：反编译码是 `m_/f_` 命名，**不能直接扔进 `src/` 编译**；要先用 `tools/srg_to_official.py` 重映射，且仍会有反编译伪影（构造器 resugar、泛型）。
3. **mixin 注入点必须在"声明该方法的类"上**；refmap 的 owner 只能是 mixin 的 target（否则 `InvalidInjectionException` / `could not find any targets`）。
4. **`CONFIG_LOAD` 阶段不要 retransform 已加载类**：会 parking 在 ForkJoinPool 上卡死（jstack 实证）；改成 tick 预算队列。
5. **文档会过期**：以 `docs/REPO-MAP.md` + `docs/HANDOFF-…-SANCTUARY.md` **§0** 为准；正文有冲突时看文首"2026-12-01 更正"横幅。
6. **jar 级合并 ≠ 源码合并**：`tools/merge_into_c2c3.py` 只能验证"类能不能共存"，不能证明语义正确（例如会删掉账本 SavedData）。
7. **`.ps1` 必须存成 UTF-8 with BOM**：Windows PowerShell 5.1 按 GBK 读无 BOM 的 UTF-8，
   中文注释/emoji 会把引号或括号吃掉。`dev/ship.ps1` 就这么坏过（`Parser::ParseFile` 报"缺少右 `}`"）。
   体检：

   ```powershell
   Get-ChildItem -Recurse -Filter *.ps1 | % {
     $t=$null;$e=$null; [void][System.Management.Automation.Language.Parser]::ParseFile($_.FullName,[ref]$t,[ref]$e)
     if($e.Count){ "FAIL $($_.FullName): $($e[0].Message)" }
   }
   ```
8. **native 层现在是可重建、可离线验收的**：`native\build.ps1`（编 + 解析 PE 导出表断言符号）
   → `native\test.ps1`（普通 JVM，18 条断言）。细节见 `docs/NATIVE-JVMHOOK-2026-12-01.md`。

---

## 7. 读完自检（答不上就还没读明白）

1. 我能说出**三类判定**的入口吗？（记录 `shouldBlock` / 目标 `canTarget` / 抹除 `executeInternal`）
2. 我能指出**哪些类不在本目录、而在 defense 分支**吗？
3. 我能列出**两处重复实现**（例如 `RawHealthSync` vs raw 重同步、`BlindFieldShadow` vs 字段复位）吗？
4. 我能复现**构建 + 部署**命令吗？（`gradlew build` / `release/install-to-testpack.ps1` / agent 的 `build.ps1`
   / native 的 `build.ps1` + `test.ps1`）
5. 我能给出**下一步的唯一一个动作**吗？（而不是五条并行计划）

> 五问全过，再动手改代码。


## 2026-12-03 收尾状态（本目录）

- **防御已在本目录完成**：agent（JVMTI/JNI 门 + C4 金库 + C5 巡检 + StallWatch/线程栈取证）、DataItemFieldGate（血格 PUTFIELD 门，带自愈计数）、PersistentSectionRemovalGuardMixin（section 终态门）、客户端名单与移除门。
- **字段门只剩一套**：VANILLA_FIELD_CLASSES 已清空，DataItem 由 DataItemFieldGate 统一接管（旧的 FieldOnlyVisitor 只服务 mod 类里的 PUTFIELD 改写）。
- **存档安全**：projection_mode 默认 NORMAL；
bt_scrub / saveddata_scrub 改为默认关闭；卸载自愈见 [SAVE-SAFETY.md](SAVE-SAFETY.md)。
- **测试结果**：纯净包方案 A（允许拦截）通过 —— 见 [TEST-2026-12-02-PLAN-A.md](TEST-2026-12-02-PLAN-A.md)。
- **仍未闭环**：Entity.f_146795_（removalReason）直接字段门、worldIndex diag 回填、两条 tag 警告。

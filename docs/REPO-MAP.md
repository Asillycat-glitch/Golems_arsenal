# 仓库地图（2026-12-03）

> 目的：交接的人**先读这一页**，就不用再猜"源码在哪、jar 从哪来"。
> 本页只写可核对的事实（分支、路径、命令、产物），不写结论。
>
> 配套：[`READING-GUIDE.md`](READING-GUIDE.md) —— 读仓库的顺序、判定"某功能有没有"的三步法、已知的坑、读完自检。

## 1. 同一仓库 = 三个 worktree（不是三份代码）

| 目录 | 分支 | 干什么 | 产物 |
|---|---|---|---|
| `D:\...\golems_arsenal`（本目录） | `experiment/background-refraction` | 武器 / 光影 / VFX 实验线；**2026-12-01 起也带上完整防御**（agent + native + 字段门 + section 门 + 客户端名单） | `build/libs/golems_arsenal-0.3.jar`；部署 `dev/ship.ps1`（游戏在跑时拒绝） |
| **`D:\...\golems_arsenal-generic`** | **`defense/generic-t1`**（880d91d） | **防御主线**（Sanctuary / agent / 客户端守卫 / 索引自愈） | `build/libs/golems_arsenal-0.3.jar`；部署 `release/install-to-testpack.ps1`（备份成 `mods-backup\*.bak-<yyyyMMdd-HHmmss>`）；`release/` 里还有预置的 `sanctuary-agent.jar`、`sanctuary-supervisor.jar` |
| `D:\...\golems_arsenal-testbench` | `testbench` | 私有测试台（默认不进构建） | `golems_arsenal-0.3-testbench.jar`，需 `-Ptestbench` |

**看防御代码 = 去 `golems_arsenal-generic`。** 在本目录看不到 `WorldIndexGuard`/`DataWriteGuard`/`ProtectedEntityPolicy`/`BlindFieldShadow`/`SoulRegistry`，不代表仓库没有。

> 2026-12-03 更新：本目录现在也带全防御。新增的几处入口——
> `sanctuary/agent/DataItemFieldGate`（血格 PUTFIELD 门）、
> `mixin/PersistentSectionRemovalGuardMixin`（section 终态门）、
> `guard/client/ClientAuthority` + `ClientboundProtectRosterPacket`（客户端名单）、
> `Projection.repairLegacySeal`（卸载自愈）、
> `IndexGuard` 的 `LOOKUP-DENIED`（活着的傀儡不许被摘 lookup）。
> 存档相关的三条见 [`SAVE-SAFETY.md`](SAVE-SAFETY.md)。

## 2. 三套构建命令

```powershell
# 正式（任一 worktree）
gradlew --offline build                      # → build/libs/golems_arsenal-0.3.jar（已 reobf 成 SRG）

# 测试台（只在 testbench / 带 testbench 源集的分支）
gradlew --offline build -Ptestbench          # → golems_arsenal-0.3-testbench.jar

# agent（源码只有本目录的 sanctuary-agent/ 一份）
powershell -ExecutionPolicy Bypass -File sanctuary-agent\build.ps1
#   → sanctuary-agent.jar + sanctuary-bootstrap.jar；用前复制到目标 worktree 的
#     src/main/resources/sanctuary-agent.jar（+ 需要时 release/）
#   2026-12-01 起：自动找 JDK/ASM，默认先重建 native，并打印打进 jar 的 DLL sha256

# native（JNI 表门 / 金库）—— 2026-12-01 起才有构建脚本
powershell -ExecutionPolicy Bypass -File native\build.ps1   # → native\sanctuary-win-x86_64.arcane
powershell -ExecutionPolicy Bypass -File native\test.ps1    # 普通 JVM 离线验收（18 条断言）
#   文档：docs/NATIVE-JVMHOOK-2026-12-01.md
```

部署（防御线）：`release\install-to-testpack.ps1`（会校验 jar 里的 mixin 配置是否齐全，失败会拒绝安装）。

## 3. 产物家族对照（`mods-backup` 里 252 个 jar）

| 家族 | 命名 | 数量 / 时间 | 特征 |
|---|---|---|---|
| 正式 | `golems_arsenal-0.3.jar` | — | 由 `gradlew build` 产出，reobf 后是 SRG |
| 测试台 | `golems_arsenal-0.3-testbench-<bytes>-<时间>.jar` | 66 / 11-05..11-11 | 含 testbench 源集 |
| 防御快照 | `golems_arsenal-c2c3-<feature>-before-<feature>.jar` | 24 / 11-15 | 手工"改动前"备份 |
| **线上产线** | `golems_arsenal-c2c3-forceregister.jar.bak-<时间>` | 160 / 11-17..11-30 | 含 `Policy`/`WorldIndexGuard`/`DataWriteGuard` 等全量防御类 |

## 4. 参考源码（不参与编译）

| 路径 | 内容 |
|---|---|
| `build/recover-1130/src` | 线上 `c2c3-forceregister` 的反编译（SRG 名，322 个类） |
| `.tmp-golem/deployed-src` | 另一份线上源码副本（含 `SoulRegistry`/`ProtectedEntityPolicy`） |
| `_toaru_full`、`_toaru_mxsrc*`、`_toaru_rest` | 对手 mod 的反编译（注入面分析用） |
| `tools/srg_to_official.py` | SRG→official 源码级重映射（回填时用） |

## 5. 文档权威顺序

1. `docs/HANDOFF-2026-11-30-SANCTUARY.md`（§0 为 2026-12-01 修订版，**优先**）
2. `docs/AUDIT-2026-12-01-DEFENSE-VS-TOARU.md`（防御清点 + toaru 通读 + 覆盖矩阵）
   、`docs/NATIVE-JVMHOOK-2026-12-01.md`（native 构建/测试/diag）
3. `docs/MOD-LAYER-ROUND-2026-11-12.md`、`docs/DAMAGE-ADMISSION-2026-11-13.md`、`docs/COMBAT-RELEASE-2026-11-13.md`
4. 其余 `docs/*.md`（含 `TOARU-*` 分析）；顶部有"2026-12-01 更正"横幅的，以横幅为准

## 6. 交接第一步（照做即可）

1. `cd ..\golems_arsenal-generic`；`git status` 看未提交改动（那里常年有在改的文件与 `release/*.jar`）。
2. 读 6 个模块：`RawHealthSync`、`BlindFieldShadow`、`HealthLedgerData`、`SoulRegistry`、`GolemFriendlyFire`、`GuardCommand`（内联 `diag`）。
3. 再决定要改哪里——不要在本目录改防御逻辑。

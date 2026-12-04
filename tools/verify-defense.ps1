#requires -Version 5.1
<#
.SYNOPSIS
  合并 main / 重建之后的自检：确认"防御还在"，而不是只看编译过没过。

.DESCRIPTION
  这套防御最容易坏的方式是**静默**的：
    - mixins.json 里有类，refmap 里没有条目 → mixin 不报错但不生效；
    - 打进 jar 的 agent / DLL 是旧的 → native=off、字段门没有目标；
    - 配置默认值被合并回 SEALED / scrub=true → 存档被改。

  本脚本检查四组东西，任何 ERROR 都会以退出码 1 结束：
    A. mixins.json ↔ refmap.json 条目对应（漏条目 / 陈旧条目）
    B. build/libs 的 jar ↔ sanctuary-agent/sanctuary-agent.jar ↔ native/*.arcane 哈希一致
    C. 打进 jar 的 bootstrap stub 是否含 GuardRuntime 嵌套类；agent 清单是否有 Agent-Class
    D. Config.java 的关键默认值（projection / 两个 scrub / agent / deny_operation）

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File tools\verify-defense.ps1
  powershell -ExecutionPolicy Bypass -File tools\verify-defense.ps1 -Jar build\libs\golems_arsenal-0.3.jar
#>
[CmdletBinding()]
param(
    [string]$Jar
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem | Out-Null

$root = Split-Path -Parent $PSScriptRoot
$errors = New-Object System.Collections.Generic.List[string]
$warns = New-Object System.Collections.Generic.List[string]
$lines = New-Object System.Collections.Generic.List[string]

function Add-Info([string]$text) { $script:lines.Add($text) }
function Add-Warn([string]$text) { $script:warns.Add($text); $script:lines.Add("WARN  $text") }
function Add-Error([string]$text) { $script:errors.Add($text); $script:lines.Add("ERROR $text") }

function Get-Sha256([string]$path) {
    (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant()
}

# ---------------------------------------------------------------- A. mixins ↔ refmap
$mixinsPath = Join-Path $root 'src\main\resources\golems_arsenal.mixins.json'
$refmapPath = Join-Path $root 'src\main\resources\golems_arsenal.refmap.json'

Add-Info '== A. mixins.json <-> refmap.json =='
$mixins = Get-Content -LiteralPath $mixinsPath -Raw -Encoding UTF8 | ConvertFrom-Json
$refmap = Get-Content -LiteralPath $refmapPath -Raw -Encoding UTF8 | ConvertFrom-Json

$mixinNames = New-Object System.Collections.Generic.List[string]
foreach ($group in @('mixins', 'client', 'server')) {
    $prop = $mixins.PSObject.Properties[$group]
    if ($null -ne $prop -and $null -ne $prop.Value) {
        foreach ($n in $prop.Value) { if ($n) { $mixinNames.Add([string]$n) } }
    }
}

$refKeys = @()
if ($null -ne $refmap.mappings) {
    $refKeys = @($refmap.mappings.PSObject.Properties.Name)
}

# 只认"官方名"（不含 m_/f_ 前缀）的注解引用：那些必须靠 refmap 重映射
$officialNamePattern = '@(Inject|Redirect|ModifyVariable|ModifyArg|ModifyConstant|Accessor|Invoker|WrapMethod|WrapOperation)\s*\(\s*(method|value|target)?\s*=?\s*"(?!(?:m_|f_))[A-Za-z][A-Za-z0-9_]*"'

foreach ($name in $mixinNames) {
    $key = "a_silly_cat/golems_arsenal/mixin/$name"
    $source = Join-Path $root ("src\main\java\a_silly_cat\golems_arsenal\mixin\$name.java")
    $hasEntry = $refKeys -contains $key

    if (-not (Test-Path -LiteralPath $source)) {
        Add-Warn "mixin $name 在 mixins.json 里，但源文件不存在（可能是外部/测试台 mixin）"
        continue
    }

    $text = Get-Content -LiteralPath $source -Raw -Encoding UTF8

    # 只有目标是原版类时，官方名才需要 refmap；目标是宿主/本模组类时，名字运行时不变。
    $targetIsVanilla = $false
    $mixinDecl = [regex]::Match($text, '@Mixin\s*\(([^)]*)\)')
    if ($mixinDecl.Success) {
        foreach ($imp in [regex]::Matches($text, 'import\s+(net\.minecraft\.[\w.]+)\.(\w+);')) {
            $simple = $imp.Groups[2].Value
            if ($mixinDecl.Groups[1].Value -match ('\b' + [regex]::Escape($simple) + '\b')) {
                $targetIsVanilla = $true
            }
        }
    }
    $needsRefmap = $targetIsVanilla -and [regex]::IsMatch($text, $officialNamePattern)

    if ($needsRefmap -and -not $hasEntry) {
        Add-Error "mixin $name 引用了官方名成员，但 refmap 里没有条目（会静默不生效）"
    }
    elseif ($targetIsVanilla -and $hasEntry -and -not $needsRefmap) {
        Add-Warn "mixin $name 有 refmap 条目，但源码里没有官方名注解（条目可能陈旧）"
    }
}

foreach ($key in $refKeys) {
    if ($key -notmatch '^a_silly_cat/golems_arsenal/mixin/(.+)$') { continue }
    $short = $Matches[1]
    if ($mixinNames -notcontains $short) {
        Add-Error "refmap 里有 $short，但 mixins.json 里没有（陈旧条目）"
    }
}
# 源码里存在、但 mixins.json 没列出的类 = 没被应用（死代码或漏加）
$mixinDir = Join-Path $root 'src\main\java\a_silly_cat\golems_arsenal\mixin'
foreach ($file in Get-ChildItem -LiteralPath $mixinDir -Filter '*.java') {
    if ($file.Name -like '*MixinPlugin.java') { continue }
    $short = [System.IO.Path]::GetFileNameWithoutExtension($file.Name)
    if ($mixinNames -notcontains $short) {
        Add-Warn "mixin $short 有源码，但 mixins.json 没列出（不会被应用）"
    }
}
Add-Info ("mixins={0} refmap_entries={1}" -f $mixinNames.Count, $refKeys.Count)

# ---------------------------------------------------------------- B. jar / agent / DLL
Add-Info ''
Add-Info '== B. jar <-> agent <-> DLL =='
if (-not $Jar) {
    foreach ($candidate in @('build\libs\golems_arsenal-0.3-testbench.jar', 'build\libs\golems_arsenal-0.3.jar')) {
        $p = Join-Path $root $candidate
        if (Test-Path -LiteralPath $p) { $Jar = $p; break }
    }
}

$agentJar = Join-Path $root 'sanctuary-agent\sanctuary-agent.jar'
$bootstrapJar = Join-Path $root 'sanctuary-agent\sanctuary-bootstrap.jar'
$dll = Join-Path $root 'native\sanctuary-win-x86_64.arcane'

if (-not $Jar -or -not (Test-Path -LiteralPath $Jar)) {
    Add-Error '找不到构建产物（build\libs\golems_arsenal-0.3*.jar），先跑 gradlew build'
} else {
    Add-Info ("jar = {0}" -f $Jar)
    $zip = [System.IO.Compression.ZipFile]::OpenRead($Jar)
    try {
        $tmp = Join-Path $env:TEMP ('verify-' + [guid]::NewGuid().ToString('N'))
        New-Item -ItemType Directory -Force -Path $tmp | Out-Null

        $nested = $zip.Entries | Where-Object { $_.FullName -eq 'sanctuary-agent.jar' }
        if (-not $nested) {
            Add-Error 'jar 里没有 sanctuary-agent.jar（mod 不会带 agent）'
        } else {
            $nestedPath = Join-Path $tmp 'sanctuary-agent.jar'
            [System.IO.Compression.ZipFileExtensions]::ExtractToFile($nested, $nestedPath, $true)
            $jarAgentHash = Get-Sha256 $nestedPath
            if (Test-Path -LiteralPath $agentJar) {
                $builtHash = Get-Sha256 $agentJar
                if ($jarAgentHash -eq $builtHash) {
                    Add-Info ("agent jar 一致 ({0})" -f $jarAgentHash.Substring(0, 12))
                } else {
                    Add-Error ("jar 里的 agent 和 sanctuary-agent\sanctuary-agent.jar 不一致：{0} vs {1}（先重建 agent 再复制到 resources）" -f $jarAgentHash.Substring(0, 12), $builtHash.Substring(0, 12))
                }
            } else {
                Add-Warn '没有 sanctuary-agent\sanctuary-agent.jar，无法比对'
            }

            # agent manifest
            $inner = [System.IO.Compression.ZipFile]::OpenRead($nestedPath)
            try {
                $mf = $inner.Entries | Where-Object { $_.FullName -eq 'META-INF/MANIFEST.MF' }
                if ($mf) {
                    $reader = New-Object System.IO.StreamReader($mf.Open())
                    $manifest = $reader.ReadToEnd()
                    $reader.Close()
                    if ($manifest -match 'Agent-Class:\s*sanctuary\.agent\.SanctuaryAgent') {
                        Add-Info 'agent 清单含 Agent-Class'
                    } else {
                        Add-Error 'agent 清单缺 Agent-Class: sanctuary.agent.SanctuaryAgent'
                    }
                } else {
                    Add-Error 'agent jar 没有 META-INF/MANIFEST.MF'
                }

                # DLL inside agent
                $dllEntry = $inner.Entries | Where-Object { $_.FullName -eq 'sanctuary-win-x86_64.arcane' }
                if (-not $dllEntry) {
                    Add-Error 'agent jar 里没有内嵌 DLL（native 层不会生效）'
                } elseif (Test-Path -LiteralPath $dll) {
                    $dllPath = Join-Path $tmp 'embedded.arcane'
                    [System.IO.Compression.ZipFileExtensions]::ExtractToFile($dllEntry, $dllPath, $true)
                    $embeddedHash = Get-Sha256 $dllPath
                    $nativeHash = Get-Sha256 $dll
                    if ($embeddedHash -eq $nativeHash) {
                        Add-Info ("内嵌 DLL 一致 ({0})" -f $embeddedHash.Substring(0, 12))
                    } else {
                        Add-Error ("内嵌 DLL 和 native\sanctuary-win-x86_64.arcane 不一致：{0} vs {1}（先跑 native\build.ps1，再重建 agent）" -f $embeddedHash.Substring(0, 12), $nativeHash.Substring(0, 12))
                    }
                } else {
                    Add-Warn '没有 native\sanctuary-win-x86_64.arcane，无法比对内嵌 DLL'
                }
            } finally { $inner.Dispose() }
        }

        $boot = $zip.Entries | Where-Object { $_.FullName -eq 'sanctuary-bootstrap.jar' }
        if (-not $boot) {
            Add-Error 'jar 里没有 sanctuary-bootstrap.jar'
        } else {
            $bootPath = Join-Path $tmp 'sanctuary-bootstrap.jar'
            [System.IO.Compression.ZipFileExtensions]::ExtractToFile($boot, $bootPath, $true)
            $bootZip = [System.IO.Compression.ZipFile]::OpenRead($bootPath)
            try {
                $hasNested = $bootZip.Entries | Where-Object { $_.FullName -eq 'sanctuary/agent/GuardRuntime$UuidVault.class' }
                if ($hasNested) { Add-Info 'bootstrap stub 含 GuardRuntime$UuidVault' }
                else { Add-Error 'bootstrap stub 缺 GuardRuntime$UuidVault.class（会出现 NoClassDefFoundError）' }
            } finally { $bootZip.Dispose() }
            Remove-Item -LiteralPath $bootPath -Force -ErrorAction SilentlyContinue
        }

        Remove-Item -LiteralPath $tmp -Recurse -Force -ErrorAction SilentlyContinue
    } finally { $zip.Dispose() }
}

# ---------------------------------------------------------------- C. 配置默认值
Add-Info ''
Add-Info '== C. Config.java 关键默认值 =='
$configPath = Join-Path $root 'src\main\java\a_silly_cat\golems_arsenal\Config.java'
if (-not (Test-Path -LiteralPath $configPath)) {
    Add-Error '找不到 Config.java'
} else {
    $configText = Get-Content -LiteralPath $configPath -Raw -Encoding UTF8

    if ($configText -match 'defineEnum\("projection_mode",\s*a_silly_cat\.golems_arsenal\.guard\.sanctuary\.ProjectionMode\.([A-Z]+)\)') {
        $mode = $Matches[1]
        if ($mode -eq 'SEALED') { Add-Error 'projection_mode 默认是 SEALED（会写 NoAI/Invulnerable 进存档）' }
        else { Add-Info "projection_mode 默认 $mode" }
    } else { Add-Warn '没找到 projection_mode 的 defineEnum' }

    foreach ($pair in @(@('nbt_scrub', 'nbt_scrub'), @('saveddata_scrub', 'saveddata_scrub'))) {
        $key = $pair[0]
        if ($configText -match ("define\(""" + [regex]::Escape($key) + """,\s*(true|false)\)")) {
            $value = $Matches[1]
            if ($value -eq 'true') { Add-Error "$key 默认是 true（会改存档）" }
            else { Add-Info "$key 默认 $value" }
        } else { Add-Warn "没找到 $key 的 define" }
    }

    if ($configText -match 'define\("agent_enabled",\s*(true|false)\)') {
        Add-Info ("agent_enabled 默认 {0}（测试/主包需在配置里显式设为 true）" -f $Matches[1])
    }
    if ($configText -match 'define\("deny_operation",\s*(true|false)\)') {
        Add-Info ("deny_operation 默认 {0}" -f $Matches[1])
    }
}

# ---------------------------------------------------------------- 输出
$lines | ForEach-Object { Write-Host $_ }

Write-Host ''
if ($errors.Count -gt 0) {
    Write-Host ("RESULT: {0} ERROR / {1} WARN" -f $errors.Count, $warns.Count) -ForegroundColor Red
    exit 1
}
Write-Host ("RESULT: OK ({0} WARN)" -f $warns.Count) -ForegroundColor Green

Write-Host ''
Write-Host '运行时自检（进世界后 /ga guard diag 应看到）：'
Write-Host '  agent=ATTACHED'
Write-Host '  native=native=on installed=true gate=installed'
Write-Host '  dataitem=1 denied=…'
Write-Host '  fieldGate=gate{applied=… still=…}'
Write-Host '  projection=projection=NORMAL(config) … frozen=0'
Write-Host '  /ga guard toaru  ->  status=REJECTED（方案 A）'

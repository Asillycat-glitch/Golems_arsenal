# native/test.ps1 —— 离线验收 sanctuary-win-x86_64.arcane
#
# 不需要 Minecraft、不需要 agent、不需要改任何配置：
#   powershell -ExecutionPolicy Bypass -File .\native\test.ps1
#
# 步骤：
#   1) 找 JDK（同 build.ps1）
#   2) 编译 native/test/src 下的测试桩（sanctuary.agent.GuardRuntime / NativeLoader + HookTest）
#   3) 用普通 java 跑 sanctuary.jvmhook.HookTest <dll>
#   4) 断言输出含 TEST_OK；否则以非零退出
#
# 这个脚本就是"根本没法测试"的解法：把 DLL 的行为变成一条可重跑的命令。

param(
    [string]$JdkHome = $env:JAVA_HOME,
    [string]$DllPath,
    [switch]$SkipBuild
)

$ErrorActionPreference = 'Stop'
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$root = Split-Path -Parent $here

if (-not $DllPath) { $DllPath = Join-Path $here 'build\sanctuary-jvmhook.dll' }

function Find-Jdk([string]$explicit) {
    $candidates = @()
    if ($explicit) { $candidates += $explicit }
    if ($env:JAVA_HOME) { $candidates += $env:JAVA_HOME }
    $candidates += @(
        'D:\Java\zulu17.58.21-ca-jdk17.0.15-win_x64',
        'D:\Java\zulu21.42.19-ca-jdk21.0.7-win_x64'
    )
    $gradleJdks = Join-Path $env:USERPROFILE '.gradle\jdks'
    if (Test-Path -LiteralPath $gradleJdks) {
        $candidates += (Get-ChildItem -LiteralPath $gradleJdks -Directory -ErrorAction SilentlyContinue |
                ForEach-Object { Get-ChildItem -LiteralPath $_.FullName -Directory -ErrorAction SilentlyContinue } |
                ForEach-Object { $_.FullName })
    }
    foreach ($c in $candidates) {
        if (-not $c) { continue }
        foreach ($p in (Resolve-Path -Path $c -ErrorAction SilentlyContinue)) {
            if (Test-Path -LiteralPath (Join-Path $p 'bin\javac.exe')) { return $p.Path }
        }
    }
    return $null
}

$jdk = Find-Jdk $JdkHome
if (-not $jdk) { throw 'JDK not found. Pass -JdkHome <path> or set JAVA_HOME.' }
$javac = Join-Path $jdk 'bin\javac.exe'
$java = Join-Path $jdk 'bin\java.exe'
$jarexe = Join-Path $jdk 'bin\jar.exe'
Write-Host "jdk: $jdk"

# 控制台是 GBK 时，Java 打印的中文会变乱码；这里两边都钉成 UTF-8。
try { [Console]::OutputEncoding = [System.Text.Encoding]::UTF8 } catch { }

if (-not $SkipBuild) {
    & powershell -ExecutionPolicy Bypass -File (Join-Path $here 'build.ps1') -JdkHome $jdk | Out-Host
    if ($LASTEXITCODE -ne 0) { throw "native build failed ($LASTEXITCODE)" }
}

if (-not (Test-Path -LiteralPath $DllPath)) { throw "dll not found: $DllPath" }

$outDir = Join-Path $here 'test\out\classes'
if (Test-Path -LiteralPath $outDir) { Remove-Item -LiteralPath $outDir -Recurse -Force }
New-Item -ItemType Directory -Force -Path $outDir | Out-Null

$src = Get-ChildItem -Path (Join-Path $here 'test\src') -Recurse -Filter *.java | ForEach-Object { $_.FullName }
& $javac -encoding UTF-8 -source 17 -target 17 -d $outDir @src
if ($LASTEXITCODE -ne 0) { throw "javac failed ($LASTEXITCODE)" }

Write-Host "--- run: JNI/JVMTI 表门 ---"
$jargs = @(
    '-Dfile.encoding=UTF-8',
    '-Dstdout.encoding=UTF-8',
    '-Dstderr.encoding=UTF-8',
    '-cp', $outDir,
    'sanctuary.jvmhook.HookTest',
    $DllPath
)
$output = & $java @jargs 2>&1
$code = $LASTEXITCODE
$output | ForEach-Object { Write-Host $_ }
if ($code -ne 0 -or -not ($output -match 'TEST_OK')) {
    throw "native self-test FAILED (exit=$code)"
}

# ---- 第二阶段：真正的 javaagent 调 retransform，被表门拒了会怎样 ----
Write-Host "--- run: agent retransform（拒 / 放）---"
$agentJar = Join-Path $here 'test\out\sanctuary-jvmhook-testagent.jar'
$manifestPath = Join-Path $here 'test\out\agent-MANIFEST.MF'
@(
    'Manifest-Version: 1.0'
    'Premain-Class: sanctuary.jvmhook.RetransformAgent'
    'Can-Retransform-Classes: true'
    'Can-Redefine-Classes: true'
) | Set-Content -LiteralPath $manifestPath -Encoding ascii
if (Test-Path -LiteralPath $agentJar) { Remove-Item -LiteralPath $agentJar -Force }
& $jarexe --create --file $agentJar --manifest $manifestPath -C $outDir .
if ($LASTEXITCODE -ne 0) { throw "agent jar failed ($LASTEXITCODE)" }

$aargs = @(
    '-Dfile.encoding=UTF-8',
    '-Dstdout.encoding=UTF-8',
    '-Dstderr.encoding=UTF-8',
    "-Dsanctuary.test.dll=$DllPath",
    "-javaagent:$agentJar",
    '-cp', $outDir,
    'sanctuary.jvmhook.AgentTest'
)
$agentOut = & $java @aargs 2>&1
$agentOut | ForEach-Object { Write-Host $_ }
if (-not ($agentOut -match 'retransform\(normal-class\) OK')) {
    throw 'agent test: 普通类的 retransform 没有成功（C1 应该放行）'
}
if (-not ($agentOut -match 'retransform\(guard-class\) OK \(silent\)')) {
    throw 'agent test: 守卫类的 retransform 没有静默返回（C2 应该返回 JVMTI_ERROR_NONE）'
}
if (-not ($agentOut -match 'AGENT_TEST_OK')) {
    throw 'agent test: 断言失败（见上面的 FAIL 行）'
}
Write-Host 'TEST OK'

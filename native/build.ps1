# native/build.ps1 —— 构建 sanctuary-win-x86_64.arcane（JNI 表门 + 金库）
#
# 为什么单独有这个脚本：
#   2026-12-01 之前，native/ 下只有 .c 和预编译的 .arcane/.lib/.pdb，**没有任何构建脚本**。
#   generic 分支的 native/build.ps1 编的是另一个 DLL（probe/selfguard），不编这个文件。
#   结果就是这个 DLL "没法重建、没法测试"：只能靠某次手工 cl.exe 的产物。
#
# 本脚本做的事（全部可重复）：
#   1) 自己找 JDK（JAVA_HOME → D:\Java\zulu17* → ~/.gradle/jdks/*）与 zig（pip ziglang → PATH）
#   2) zig cc 编译 sanctuary_jvmhook.c + sanctuary_vault.c → build\sanctuary-jvmhook.dll
#   3) 解析 PE 导出表，断言 JNI 符号齐全（名字错一个，System.load 成功但调用抛 UnsatisfiedLinkError）
#   4) 复制成 native\sanctuary-win-x86_64.arcane（agent 打包时按这个名字取）
#   5) 打印 sha256 / 大小 / 导出数，便于和 jar 里那份对比
#
# 用法：
#   powershell -ExecutionPolicy Bypass -File .\native\build.ps1
#   powershell -ExecutionPolicy Bypass -File .\native\build.ps1 -JdkHome 'D:\Java\zulu17...'
#   powershell -ExecutionPolicy Bypass -File .\native\build.ps1 -SkipCopy     # 只构建不落盘

param(
    [string]$JdkHome = $env:JAVA_HOME,
    [switch]$SkipCopy
)

$ErrorActionPreference = 'Stop'
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$out = Join-Path $here 'build'
$dll = Join-Path $out 'sanctuary-jvmhook.dll'
$artifact = Join-Path $here 'sanctuary-win-x86_64.arcane'
$sources = @(
    (Join-Path $here 'sanctuary_jvmhook.c'),
    (Join-Path $here 'sanctuary_vault.c')
)

# ---------------------------------------------------------------- JDK
function Find-Jdk([string]$explicit) {
    $candidates = @()
    if ($explicit) { $candidates += $explicit }
    if ($env:JAVA_HOME) { $candidates += $env:JAVA_HOME }
    $candidates += @(
        'D:\Java\zulu17.58.21-ca-jdk17.0.15-win_x64',
        'D:\Java\zulu21.42.19-ca-jdk21.0.7-win_x64',
        'C:\Program Files\Eclipse Adoptium\jdk-17*'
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
            $inc = Join-Path $p 'include\jni.h'
            if (Test-Path -LiteralPath $inc) { return $p.Path }
        }
    }
    return $null
}

$jdk = Find-Jdk $JdkHome
if (-not $jdk) {
    throw 'JDK not found. Pass -JdkHome <path> or set JAVA_HOME.'
}
$inc1 = Join-Path $jdk 'include'
$inc2 = Join-Path $jdk 'include\win32'
Write-Host "jdk:  $jdk"

# ---------------------------------------------------------------- zig
$zig = $null
try {
    $zigPy = python -c "import ziglang,os;print(os.path.join(os.path.dirname(ziglang.__file__),'zig.exe'))" 2>$null
    if ($zigPy) {
        $candidate = ($zigPy -join '').Trim()
        if (Test-Path -LiteralPath $candidate) { $zig = $candidate }
    }
} catch { }
if (-not $zig) {
    $cmd = Get-Command zig.exe -ErrorAction SilentlyContinue
    if ($cmd) { $zig = $cmd.Source }
}
if (-not $zig) {
    throw 'zig not found. Install with: python -m pip install ziglang'
}
Write-Host "zig:  $zig"

# ---------------------------------------------------------------- compile
New-Item -ItemType Directory -Force -Path $out | Out-Null
if (Test-Path -LiteralPath $dll) { Remove-Item -LiteralPath $dll -Force }

& $zig cc -shared -O2 -D_CRT_SECURE_NO_WARNINGS `
    -I $inc1 -I $inc2 `
    -o $dll @sources
if ($LASTEXITCODE -ne 0) { throw "zig cc failed ($LASTEXITCODE)" }
if (-not (Test-Path -LiteralPath $dll)) { throw 'dll not produced' }

# ---------------------------------------------------------------- PE exports
function Get-PeExports([string]$Path) {
    $b = [System.IO.File]::ReadAllBytes($Path)
    if ($b.Length -lt 0x40) { throw 'not a PE file' }
    $pe = [BitConverter]::ToInt32($b, 0x3C)
    if ([BitConverter]::ToUInt16($b, $pe) -ne 0x5A4D -and ([BitConverter]::ToUInt16($b, $pe) -ne 0x4550)) {
        # 0x5A4D 只是保险；真正判据是下面的 PE\0\0
    }
    if ($b[$pe] -ne 0x50 -or $b[$pe + 1] -ne 0x45) { throw 'PE signature missing' }
    $numSec = [BitConverter]::ToUInt16($b, $pe + 6)
    $optSize = [BitConverter]::ToUInt16($b, $pe + 20)
    $opt = $pe + 24
    $magic = [BitConverter]::ToUInt16($b, $opt)
    $ddOff = if ($magic -eq 0x20B) { $opt + 112 } else { $opt + 96 }
    $expRva = [BitConverter]::ToUInt32($b, $ddOff)
    if ($expRva -eq 0) { return @() }

    $secOff = $opt + $optSize
    $sections = @()
    for ($i = 0; $i -lt $numSec; $i++) {
        $s = $secOff + $i * 40
        $sections += [pscustomobject]@{
            VA      = [BitConverter]::ToUInt32($b, $s + 12)
            VSize   = [BitConverter]::ToUInt32($b, $s + 8)
            RawSize = [BitConverter]::ToUInt32($b, $s + 16)
            RawPtr  = [BitConverter]::ToUInt32($b, $s + 20)
        }
    }

    $script:peBytes = $b
    $script:peSections = $sections
    function Convert-Rva([uint32]$rva) {
        foreach ($sec in $script:peSections) {
            $size = [Math]::Max($sec.VSize, $sec.RawSize)
            if ($rva -ge $sec.VA -and $rva -lt ($sec.VA + $size)) {
                return [int]($rva - $sec.VA + $sec.RawPtr)
            }
        }
        return -1
    }

    $expOff = Convert-Rva $expRva
    if ($expOff -lt 0) { throw 'export directory not mapped' }
    $numNames = [BitConverter]::ToUInt32($b, $expOff + 24)
    $namesRva = [BitConverter]::ToUInt32($b, $expOff + 32)
    $namesOff = Convert-Rva $namesRva
    $names = New-Object System.Collections.Generic.List[string]
    for ($i = 0; $i -lt $numNames; $i++) {
        $nameRva = [BitConverter]::ToUInt32($b, $namesOff + $i * 4)
        $o = Convert-Rva $nameRva
        if ($o -lt 0) { continue }
        $sb = New-Object System.Text.StringBuilder
        while ($o -lt $b.Length -and $b[$o] -ne 0) {
            [void]$sb.Append([char]$b[$o]); $o++
        }
        $names.Add($sb.ToString())
    }
    return $names.ToArray()
}

$exports = Get-PeExports $dll
$required = @(
    'Java_sanctuary_agent_NativeLoader_install',
    'Java_sanctuary_agent_NativeLoader_blocked',
    'Java_sanctuary_agent_NativeLoader_allowed',
    'Java_sanctuary_agent_NativeLoader_gate',
    'Java_sanctuary_agent_NativeLoader_lastSite',
    'Java_sanctuary_agent_NativeLoader_diag',
    'Java_sanctuary_agent_NativeLoader_vaultInit',
    'Java_sanctuary_agent_NativeLoader_vaultSelfTest',
    'Java_sanctuary_agent_NativeLoader_jvmtiProbe',
    'Java_sanctuary_jvmhook_HookTest_writeFloat',
    'Java_sanctuary_jvmhook_HookTest_writeDouble',
    'Java_sanctuary_jvmhook_HookTest_writeObject'
)
$missing = $required | Where-Object { $exports -notcontains $_ }
if ($missing) {
    Write-Host 'exports:' ($exports | Sort-Object) -Separator "`n  "
    throw ("missing exports: " + ($missing -join ', '))
}

$size = (Get-Item -LiteralPath $dll).Length
$sha = (Get-FileHash -LiteralPath $dll -Algorithm SHA256).Hash
Write-Host ("built {0} ({1} bytes, {2} exports)" -f $dll, $size, $exports.Count)
Write-Host "sha256: $sha"

if (-not $SkipCopy) {
    Copy-Item -LiteralPath $dll -Destination $artifact -Force
    Write-Host ("copied to " + $artifact)
    Write-Host ("artifact sha256: " + (Get-FileHash -LiteralPath $artifact -Algorithm SHA256).Hash)
}
Write-Host 'BUILD OK'

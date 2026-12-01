param(
    [string]$JdkHome = $env:JAVA_HOME,
    [string]$AsmJar,
    [switch]$SkipNative
)

# Builds:
#   sanctuary-bootstrap.jar : GuardRuntime + Quarantine (bootstrap classpath)
#   sanctuary-agent.jar     : everything else + shaded ASM + the bootstrap stub as a resource
#
# GuardRuntime calls Quarantine directly, so both must live in the bootstrap layer.
# Bootstrap class loaders cannot see classes inside the agent jar.
#
# 2026-12-01 修正：原来 JDK 只认 $env:JAVA_HOME、ASM 只认一个写死的 Gradle 缓存路径
# （C:\Users\24404\...），换机器/换缓存就必然失败。现在两者都自动查找，找不到才报错。
# 另外默认先跑 native/build.ps1，保证打进去的 DLL 不是几个月前的残留。

$ErrorActionPreference = 'Continue'
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$out = Join-Path $here 'out'
$classes = Join-Path $out 'classes'
$stage = Join-Path $out 'stage'
$shade = Join-Path $out 'shade'
$stubStage = Join-Path $out 'stub'
$agentJar = Join-Path $here 'sanctuary-agent.jar'
$stubJar = Join-Path $here 'sanctuary-bootstrap.jar'
$nativeDll = [System.IO.Path]::GetFullPath((Join-Path $here '..\native\sanctuary-win-x86_64.arcane'))

# ---------------------------------------------------------------- JDK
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
$jar = Join-Path $jdk 'bin\jar.exe'
Write-Host "jdk: $jdk"

# ---------------------------------------------------------------- ASM
function Find-AsmJar([string]$explicit) {
    $candidates = @()
    if ($explicit) { $candidates += $explicit }
    $cache = Join-Path $env:USERPROFILE '.gradle\caches\modules-2\files-2.1\org.ow2.asm\asm'
    if (Test-Path -LiteralPath $cache) {
        $candidates += (Get-ChildItem -LiteralPath $cache -Recurse -Filter 'asm-*.jar' -ErrorAction SilentlyContinue |
                Where-Object { $_.Name -notmatch '-sources\.jar$|-javadoc\.jar$' } |
                Sort-Object LastWriteTime -Descending | ForEach-Object { $_.FullName })
    }
    $candidates += (Get-ChildItem -Path (Join-Path $here '..\libs') -Filter 'asm-*.jar' -ErrorAction SilentlyContinue |
            Where-Object { $_.Name -notmatch '-sources\.jar$|-javadoc\.jar$' } |
            ForEach-Object { $_.FullName })
    foreach ($c in $candidates) {
        if ($c -and (Test-Path -LiteralPath $c)) { return $c }
    }
    return $null
}

$asm = Find-AsmJar $AsmJar
if (-not $asm) {
    throw 'ASM jar not found. Pass -AsmJar <path> (org.ow2.asm:asm:9.x) or put asm-*.jar under libs/.'
}
Write-Host "asm: $asm"

# ---------------------------------------------------------------- native
if (-not $SkipNative) {
    Write-Host '--- native ---'
    & powershell -ExecutionPolicy Bypass -File (Join-Path $here '..\native\build.ps1') -JdkHome $jdk | Out-Host
    if ($LASTEXITCODE -ne 0) { throw "native build failed ($LASTEXITCODE)" }
}
if (-not (Test-Path -LiteralPath $nativeDll)) {
    throw "native payload missing: $nativeDll (run native\build.ps1)"
}
$dllSha = (Get-FileHash -LiteralPath $nativeDll -Algorithm SHA256).Hash
Write-Host ("native: " + $nativeDll + " (" + (Get-Item -LiteralPath $nativeDll).Length + " bytes, sha256 " + $dllSha + ")")

if (Test-Path $out) { Remove-Item -LiteralPath $out -Recurse -Force }
New-Item -ItemType Directory -Force -Path $classes, $stage, $shade, $stubStage | Out-Null

$src = Get-ChildItem -Path (Join-Path $here 'src') -Recurse -Filter *.java | ForEach-Object { $_.FullName }
# javac 的 note/warning 走 stderr。PS 5.1 在 $ErrorActionPreference=Stop 下会把 native stderr
# 当成终止错误（哪怕重定向到文件），所以本脚本用 Continue + 显式检查 $LASTEXITCODE。
$javacOut = & $javac -encoding UTF-8 -source 17 -target 17 -cp $asm -d $classes @src 2>&1
$javacCode = $LASTEXITCODE
$javacOut | Select-Object -First 40 | ForEach-Object { Write-Host $_ }
if ($javacCode -ne 0) { throw "javac failed ($javacCode)" }

# 1) bootstrap stub: GuardRuntime 的全部嵌套类 + Quarantine（nested classes included）。
New-Item -ItemType Directory -Force -Path (Join-Path $stubStage 'sanctuary\agent') | Out-Null
Copy-Item -Path (Join-Path $classes 'sanctuary\agent\GuardRuntime*.class') -Destination (Join-Path $stubStage 'sanctuary\agent') -Force
Copy-Item -Path (Join-Path $classes 'sanctuary\agent\Quarantine*.class') -Destination (Join-Path $stubStage 'sanctuary\agent') -Force
if (Test-Path $stubJar) { Remove-Item -LiteralPath $stubJar -Force }
& $jar --create --file $stubJar -C $stubStage .
if ($LASTEXITCODE -ne 0) { throw "stub jar failed ($LASTEXITCODE)" }

# 2) stage everything except the bootstrap-only classes.
Get-ChildItem -Path $classes -Recurse -File | ForEach-Object {
    $rel = $_.FullName.Substring($classes.Length).TrimStart('\')
    if ($rel -like 'sanctuary\agent\GuardRuntime*' -or $rel -like 'sanctuary\agent\Quarantine*') { return }
    $target = Join-Path $stage $rel
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $target) | Out-Null
    Copy-Item -LiteralPath $_.FullName -Destination $target -Force
}
Copy-Item -LiteralPath $stubJar -Destination (Join-Path $stage 'sanctuary-bootstrap.jar') -Force
Copy-Item -LiteralPath $nativeDll -Destination (Join-Path $stage 'sanctuary-win-x86_64.arcane') -Force
Copy-Item -LiteralPath $nativeDll -Destination (Join-Path $here 'sanctuary-win-x86_64.arcane') -Force

# 3) shade ASM.
Push-Location $shade
& $jar xf $asm
Pop-Location
Remove-Item -LiteralPath (Join-Path $shade 'META-INF') -Recurse -Force -ErrorAction SilentlyContinue
Copy-Item -Path (Join-Path $shade '*') -Destination $stage -Recurse -Force -ErrorAction SilentlyContinue

$manifest = Join-Path $out 'MANIFEST.MF'
@(
    'Manifest-Version: 1.0'
    'Premain-Class: sanctuary.agent.SanctuaryAgent'
    'Agent-Class: sanctuary.agent.SanctuaryAgent'
    'Can-Retransform-Classes: true'
    'Can-Redefine-Classes: true'
) | Set-Content -LiteralPath $manifest -Encoding ascii

if (Test-Path $agentJar) { Remove-Item -LiteralPath $agentJar -Force }
& $jar --create --file $agentJar --manifest $manifest -C $stage .
if ($LASTEXITCODE -ne 0) { throw "agent jar failed ($LASTEXITCODE)" }

Write-Host ("built " + $agentJar + " (" + (Get-Item $agentJar).Length + " bytes, sha256 " + (Get-FileHash $agentJar -Algorithm SHA256).Hash + ")")
Write-Host ("built " + $stubJar + " (" + (Get-Item $stubJar).Length + " bytes)")
Write-Host ("embedded native sha256 " + $dllSha)

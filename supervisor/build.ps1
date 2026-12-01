# 构建 sanctuary-supervisor.jar（进程外权威）
#
# 纯 JDK，无第三方依赖。
# 产物：sanctuary-supervisor.jar（复制到 mod 的 resources 与 release）

param(
    [string]$JdkHome = $env:JAVA_HOME
)

$ErrorActionPreference = 'Stop'
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$out = Join-Path $here 'out'
$classes = Join-Path $out 'classes'
$jar = Join-Path $here 'sanctuary-supervisor.jar'

if (-not $JdkHome) {
    $JdkHome = 'C:\Users\24404\.gradle\jdks\eclipse_adoptium-17-amd64-windows\jdk-17.0.19+10'
}
$javac = Join-Path $JdkHome 'bin\javac.exe'
$jarExe = Join-Path $JdkHome 'bin\jar.exe'
if (-not (Test-Path $javac)) { throw "javac not found: $javac" }

if (Test-Path $out) { Remove-Item -LiteralPath $out -Recurse -Force }
New-Item -ItemType Directory -Force -Path $classes | Out-Null

$src = Get-ChildItem -LiteralPath (Join-Path $here 'src') -Recurse -Filter *.java |
    ForEach-Object { $_.FullName }
Write-Host ("sources: " + $src.Count)
& $javac -encoding UTF-8 -source 17 -target 17 -d $classes @src
if ($LASTEXITCODE -ne 0) { throw "javac failed ($LASTEXITCODE)" }

if (Test-Path $jar) { Remove-Item -LiteralPath $jar -Force }
& $jarExe --create --file $jar --main-class sanctuary.supervisor.SanctuarySupervisor -C $classes .
if ($LASTEXITCODE -ne 0) { throw "jar failed ($LASTEXITCODE)" }

Write-Host ("built " + $jar + " (" + (Get-Item $jar).Length + " bytes)")

# 复制进 mod 资源 + release
$res = Join-Path $here '..\..\golems_arsenal-generic\src\main\resources'
if (Test-Path $res) {
    Copy-Item -LiteralPath $jar -Destination (Join-Path $res 'sanctuary-supervisor.jar') -Force
    Write-Host "copied to mod resources"
}
$rel = Join-Path $here '..\..\golems_arsenal-generic\release'
if (Test-Path $rel) {
    Copy-Item -LiteralPath $jar -Destination (Join-Path $rel 'sanctuary-supervisor.jar') -Force
    Write-Host "copied to release"
}

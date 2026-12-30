#Requires -Version 7.4
param(
    [string]$MySqlBin,
    [string]$RedisBin,
    [string]$JdkHome,
    [int]$DbPort = 13890,
    [int]$RedisPort = 16890,
    [int]$AppPort = 18890,
    [switch]$Rebuild
)

$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot

if (!$MySqlBin) {
    $mysql = Get-Command mysqld.exe -ErrorAction SilentlyContinue
    if ($mysql) { $MySqlBin = Split-Path $mysql.Source }
}
if (!$RedisBin) {
    $redis = Get-Command redis-server.exe -ErrorAction SilentlyContinue
    if ($redis) {
        $RedisBin = Split-Path $redis.Source
    } else {
        $service = Get-ItemPropertyValue -LiteralPath 'HKLM:\SYSTEM\CurrentControlSet\Services\Redis' -Name ImagePath -ErrorAction SilentlyContinue
        if ($service -match '^\s*(?:"(?<exe>[^"]+)"|(?<exe>\S+))') { $RedisBin = Split-Path $Matches.exe }
    }
}
if (!$JdkHome) {
    $JdkHome = Get-ChildItem -LiteralPath (Join-Path $env:ProgramFiles 'Java') -Directory -Filter 'jdk-17*' -ErrorAction SilentlyContinue |
        Select-Object -First 1 -ExpandProperty FullName
    if (!$JdkHome) { $JdkHome = $env:JAVA_HOME }
}

$requirements = @(
    @{Directory=$MySqlBin; File='mysqld.exe'; Parameter='MySqlBin'},
    @{Directory=$RedisBin; File='redis-server.exe'; Parameter='RedisBin'},
    @{Directory=$JdkHome; File='bin/java.exe'; Parameter='JdkHome'}
)
foreach ($requirement in $requirements) {
    if (!$requirement.Directory -or !(Test-Path -LiteralPath (Join-Path $requirement.Directory $requirement.File) -PathType Leaf)) {
        throw "未找到 $($requirement.File)，请使用 -$($requirement.Parameter) 指定安装目录。"
    }
}

$oldJavaHome = $env:JAVA_HOME
try {
    $env:JAVA_HOME = $JdkHome
    $jar = Join-Path $root 'petnest-server/petnest-admin/target/petnest-admin-0.1.0-SNAPSHOT.jar'
    if ($Rebuild -or !(Test-Path -LiteralPath $jar)) {
        & mvn.cmd -s (Join-Path $root 'petnest-server/.mvn/settings.xml') -B -ntp -f (Join-Path $root 'petnest-server/pom.xml') '-DskipTests' package
        if ($LASTEXITCODE) { throw '后端构建失败。' }
    }
    $webTargets = @(
        @{Directory='petnest-admin'; Entry='dist/index.html'; Task='build'},
        @{Directory='petnest-mini'; Entry='dist/build/h5/index.html'; Task='build:h5'}
    )
    foreach ($target in $webTargets) {
        $directory = Join-Path $root $target.Directory
        if (!$Rebuild -and (Test-Path -LiteralPath (Join-Path $directory $target.Entry))) { continue }
        if (!(Test-Path -LiteralPath (Join-Path $directory 'node_modules'))) {
            & npm.cmd --prefix $directory ci
            if ($LASTEXITCODE) { throw "$($target.Directory) 依赖安装失败。" }
        }
        & npm.cmd --prefix $directory run $target.Task
        if ($LASTEXITCODE) { throw "$($target.Directory) 构建失败。" }
    }
    & (Join-Path $PSScriptRoot 'Test-P1Local.ps1') -InteractiveDemo -MySqlBin $MySqlBin -RedisBin $RedisBin -DbPort $DbPort -RedisPort $RedisPort -AppPort $AppPort
} finally {
    $env:JAVA_HOME = $oldJavaHome
}

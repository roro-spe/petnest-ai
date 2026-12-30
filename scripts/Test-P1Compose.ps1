#requires -Version 7.0
[CmdletBinding()]
param(
    [ValidateRange(1024, 65535)][int]$AdminPort = 28083,
    [ValidateRange(1024, 65535)][int]$OwnerPort = 28084
)

$ErrorActionPreference = 'Stop'
$docker = Get-Command docker -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
if (!$docker) { throw '当前环境没有 Docker CLI，未执行任何容器操作。' }
if ($AdminPort -eq $OwnerPort) { throw '管理端与主人端需要使用不同的端口。' }

function Invoke-Docker {
    & $docker.Source @args
    if ($LASTEXITCODE -ne 0) { throw "Docker 命令失败，退出码 $LASTEXITCODE。" }
}

Invoke-Docker compose version
$engineOs = Invoke-Docker info --format '{{.OSType}}'
if ($engineOs -ne 'linux') { throw '此项目的镜像需要可用的 Docker Linux 容器引擎。' }

$root = Split-Path $PSScriptRoot
$project = 'petnest-v02-' + [guid]::NewGuid().ToString('N').Substring(0, 12)
$compose = @('compose', '--project-name', $project, '--project-directory', $root, '--env-file', (Join-Path $root '.env.example'), '-f', (Join-Path $root 'docker-compose.yml'))
$previous = @{}
$settings = @{
    DEMO_DB_PASSWORD = [guid]::NewGuid().ToString('N')
    DEMO_ADMIN_PORT = [string]$AdminPort
    DEMO_OWNER_PORT = [string]$OwnerPort
}
$admin = "http://127.0.0.1:$AdminPort"
$owner = "http://127.0.0.1:$OwnerPort"


try {
    foreach ($key in $settings.Keys) {
        $previous[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
        [Environment]::SetEnvironmentVariable($key, $settings[$key], 'Process')
    }
    Write-Output "隔离验收项目 $project"
    Invoke-Docker @compose config --quiet
    Invoke-Docker @compose build --pull
    Invoke-Docker @compose pull mysql redis
    Invoke-Docker @compose up -d --no-build --pull never
    $network = Invoke-Docker network inspect "${project}_backend" --format '{{.Internal}}'
    if ($network -ne 'true') { throw '演示后端未接入内部容器网络。' }
    foreach ($service in @('mysql', 'redis', 'server')) {
        $container = Invoke-Docker @compose ps -q $service
        $connectedNetworks = Invoke-Docker inspect $container --format '{{json .NetworkSettings.Networks}}'
        $names = @((ConvertFrom-Json -InputObject $connectedNetworks -AsHashtable).Keys)
        if ($names -notcontains "${project}_backend" -or ($service -ne 'server' -and $names.Count -ne 1)) {
            throw "$service 未单独接入演示内部网络。"
        }
    }
    & (Join-Path $PSScriptRoot 'Check-Deployment.ps1') $admin $owner
    Invoke-Docker @compose ps
    Write-Output 'V02 容器检查通过。两个镜像已构建，空库已启动，两个前端入口及 API 代理已通过验证。'
} finally {
    try {
        Invoke-Docker @compose down
    } finally {
        foreach ($key in $previous.Keys) {
            [Environment]::SetEnvironmentVariable($key, $previous[$key], 'Process')
        }
    }
}

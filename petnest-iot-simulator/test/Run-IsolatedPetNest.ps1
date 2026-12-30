param(
    [Parameter(Mandatory)][string]$PetNestRoot,
    [Parameter(Mandatory)][string]$PetNestJar,
    [Parameter(Mandatory)][string]$MySqlBin,
    [Parameter(Mandatory)][string]$RedisBin,
    [int]$PortBase = 23560
)
$ErrorActionPreference = 'Stop'
$repository = Split-Path $PSScriptRoot
$source = Get-Content -LiteralPath (Join-Path $PetNestRoot 'scripts/Test-P1Local.ps1') -Raw
$resolvedJar = (Resolve-Path -LiteralPath $PetNestJar).Path
$artifacts = Join-Path $repository 'artifacts'
$null = New-Item -ItemType Directory -Path $artifacts -Force
$runtime = New-Item -ItemType Directory -Path (Join-Path $artifacts ('petnest-' + [guid]::NewGuid().ToString('N')))
foreach ($item in Get-ChildItem Env:) {
    if ($item.Name -match '^(AI_|DEEPSEEK_|OSS_|IOT_|WX_|WECHAT_|KNOWLEDGE_|SPRING_|DB_|REDIS_|PETNEST_)') {
        [Environment]::SetEnvironmentVariable($item.Name, $null, 'Process')
    }
}
$env:TEMP = $runtime.FullName
$env:TMP = $runtime.FullName
$env:PETNEST_WECHAT_SUBSCRIBE_ENABLED = 'false'
$env:ROOM_SIM_JAR = $resolvedJar
$env:ROOM_SIM_INTEGRATION_TEST = Join-Path $PSScriptRoot 'petnest-demo.mjs'
$before = "    if (`$CheckBilling) { . (Join-Path `$PSScriptRoot 'Test-BillingCases.ps1') }"
if (!$source.Contains($before)) { throw '未找到 PetNest 测试启动脚本的联调入口。' }
$fixture = @'
    $list = Assert-Status 200 '/staff/devices' Get $staff
    $room = @($list.rooms)[0]
    if (!$room.id -or $list.mode -ne 'demo') { throw '测试环境未准备好演示房间' }
    $externalId = 'room-simulator-fixture'
    $device = Assert-Status 201 '/staff/devices' Post $staff @{externalId=$externalId;name='Room Simulator fixture';source='SIMULATED'}
    $null = Assert-Status 200 '/staff/demo/scenarios' Post $staff @{deviceId=[string]$device.id;scenario='stopReporting'}
    $from = [datetime]::UtcNow.AddHours(-1).ToString('o')
    $null = Assert-Status 201 "/staff/devices/$($device.id)/bindings" Post $staff @{targetType='ROOM';targetId=[string]$room.id;validFrom=$from}
    $env:PETNEST_DEMO_URL = "http://127.0.0.1:$AppPort"
    $env:PETNEST_DEMO_TOKEN = $staff
    $env:ROOM_SIM_TEST_EXTERNAL_ID = $externalId
    try {
        node.exe $env:ROOM_SIM_INTEGRATION_TEST
        if ($LASTEXITCODE -ne 0) { throw 'Room Simulator 跨系统验收失败。' }
        $rows = & $mysql --no-defaults -h 127.0.0.1 -P $DbPort -u root -N -e "SELECT COUNT(*) FROM petnest_demo.pn_telemetry WHERE device_id=$($device.id) AND source='SIMULATED';"
        if ($LASTEXITCODE -ne 0 -or [int]$rows -lt 8) { throw '隔离 MySQL 未查到预期的两类样本。' }
        foreach ($metric in @('temperature','humidity')) {
            $latest = & $redisCli -p $RedisPort GET "petnest:demo:iot:latest:$($device.id):$metric"
            if ($LASTEXITCODE -ne 0 -or !$latest -or ($latest | ConvertFrom-Json).source -ne 'SIMULATED') { throw "隔离 Redis 未查到 $metric 的模拟来源。" }
        }
        Write-Output 'PASS: isolated MySQL persistence and Redis latest values for both metrics.'
    } finally {
        $null = Assert-Status 204 '/auth/logout' Post $staff
        $null = Assert-Status 204 '/auth/logout' Post $owner
        Remove-Item Env:PETNEST_DEMO_TOKEN -ErrorAction SilentlyContinue
    }
    return
'@
$source = $source.Replace($before, $fixture)
$source = $source.Replace("Join-Path `$root 'petnest-server/petnest-admin/target/petnest-admin-0.1.0-SNAPSHOT.jar'", '$env:ROOM_SIM_JAR')
$source = $source.Replace("'--mysqlx=OFF', '--console'", "'--mysqlx=OFF', '--default-time-zone=+00:00', '--console'")
$runner = Join-Path $runtime.FullName 'petnest-runner.ps1'
[IO.File]::WriteAllText($runner, $source)
& $runner -MySqlBin $MySqlBin -RedisBin $RedisBin -DbPort $PortBase -RedisPort ($PortBase + 1) -AppPort ($PortBase + 2) -CheckIot *>&1 |
    Tee-Object -LiteralPath (Join-Path $runtime.FullName 'checks.log')

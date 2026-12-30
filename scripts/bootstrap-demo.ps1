<#
.SYNOPSIS
  PetNest AIoT Docker Compose 一键演示初始化脚本（Windows PowerShell）。
.DESCRIPTION
  在 `docker compose up --build -d` 启动完成后执行：
  1. 等待后端与管理端健康就绪；
  2. （可选，默认开启）向隔离的 Compose petnest_demo 库导入当日故事线种子数据；
  3. 使用演示员工账号登录获取会话令牌，将内置模拟设备 room-a 设为停报；
  4. 将会话注入 simulator 容器并自动校验连接、启用 room-a 实时上报与采样。
  仅用于隔离的本地演示环境，切勿对正式业务库运行。
#>
param(
  [string]$AdminUrl = 'http://127.0.0.1:8081',
  [string]$SimulatorUrl = 'http://127.0.0.1:4317',
  [string]$Username = 'admin',
  [string]$Password = 'admin123',
  [string[]]$DeviceIds = @('room-a'),
  [switch]$SkipSeed,
  [switch]$SkipSimulatorLink
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot

function Wait-Endpoint([string]$Url, [int]$MaxSeconds = 90) {
  for ($i = 1; $i -le $MaxSeconds; $i++) {
    try {
      $resp = Invoke-RestMethod -Uri $Url -TimeoutSec 3
      if ($resp) { return $resp }
    } catch { }
    Start-Sleep -Seconds 1
  }
  throw "等待服务就绪超时：$Url"
}

Write-Host "[1/4] 检查后端演示服务健康状态 ($AdminUrl/api/v1/health)..."
$health = Wait-Endpoint "$AdminUrl/api/v1/health" 90
if (-not $health.demo) {
  throw "目标后端未处于 demo 模式（demo=$($health.demo)），中止演示初始化以保护业务数据。"
}
Write-Host "      后端已就绪（service=$($health.service), demo=true）。"

if (-not $SkipSeed) {
  Write-Host "[2/4] 导入当日业务故事线与健康演示数据（隔离 Compose MySQL）..."
  $pyCmd = Get-Command python -ErrorAction SilentlyContinue
  if (-not $pyCmd) { $pyCmd = Get-Command python3 -ErrorAction SilentlyContinue }
  if (-not $pyCmd) {
    Write-Warning "未检测到 Python，跳过故事线种子导入（可用 -SkipSeed 静默跳过）。"
  } else {
    $tmpDir = Join-Path ([System.IO.Path]::GetTempPath()) ("petnest-seed-" + [guid]::NewGuid().ToString('N').Substring(0, 8))
    New-Item -ItemType Directory -Path $tmpDir -Force | Out-Null
    try {
      $bizSql = Join-Path $tmpDir 'business-data.sql'
      $healthSql = Join-Path $tmpDir 'health-data.sql'
      $repairSql = Join-Path $tmpDir 'repair-demo-data.sql'
      & $pyCmd.Source (Join-Path $root 'scripts\demo-data\seed_business_data.py') --out $bizSql
      if ($LASTEXITCODE -ne 0) { throw "seed_business_data.py 执行失败" }
      & $pyCmd.Source (Join-Path $root 'scripts\demo-data\seed_health_data.py') --out $healthSql
      if ($LASTEXITCODE -ne 0) { throw "seed_health_data.py 执行失败" }
      & $pyCmd.Source (Join-Path $root 'scripts\demo-data\repair_demo_data.py') --out $repairSql
      if ($LASTEXITCODE -ne 0) { throw "repair_demo_data.py 执行失败" }

      foreach ($sqlFile in @($bizSql, $healthSql, $repairSql)) {
        Write-Host ("      导入 " + (Split-Path -Leaf $sqlFile) + " ...")
        $sqlText = Get-Content -LiteralPath $sqlFile -Raw -Encoding UTF8
        $sqlText | docker compose exec -T mysql sh -lc 'MYSQL_PWD="$MYSQL_PASSWORD" mysql --default-character-set=utf8mb4 -u "$MYSQL_USER" "$MYSQL_DATABASE"'
        if ($LASTEXITCODE -ne 0) { throw "MySQL 导入失败：$sqlFile" }
      }
      Write-Host "      演示故事线导入完成。"
    } finally {
      Remove-Item -LiteralPath $tmpDir -Recurse -Force -ErrorAction SilentlyContinue
    }
  }
} else {
  Write-Host "[2/4] 已按参数跳过种子导入。"
}

Write-Host "[3/4] 登录演示员工账号并准备模拟器专用设备 ($($DeviceIds -join ', '))..."
$loginBody = @{ username = $Username; password = $Password } | ConvertTo-Json -Compress
$login = Invoke-RestMethod -Method Post -Uri "$AdminUrl/api/v1/auth/staff/login" -ContentType 'application/json' -Body $loginBody
$token = $login.token
if (-not $token) { throw "演示员工登录未返回 token。" }
$authHeaders = @{ Authorization = "Bearer $token" }

if (-not $SkipSimulatorLink) {
  $devResp = Invoke-RestMethod -Uri "$AdminUrl/api/v1/staff/devices" -Headers $authHeaders
  foreach ($extId in $DeviceIds) {
    $dev = $devResp.devices | Where-Object { $_.externalId -eq $extId } | Select-Object -First 1
    if (-not $dev) { throw "后端未找到外部编号为 '$extId' 的模拟设备。" }
    $scenBody = @{ scenario = 'stopReporting'; deviceId = "$($dev.id)" } | ConvertTo-Json -Compress
    Invoke-RestMethod -Method Post -Uri "$AdminUrl/api/v1/staff/demo/scenarios" -Headers $authHeaders -ContentType 'application/json' -Body $scenBody | Out-Null
    Write-Host "      已将内置设备 $extId (#$($dev.id)) 设为停报，避免数据混入。"
  }

  Write-Host "[4/4] 注入会话并自动连通房间设备模拟器 ($SimulatorUrl)..."
  $prevToken = $env:PETNEST_DEMO_TOKEN
  try {
    $env:PETNEST_DEMO_TOKEN = $token
    docker compose up -d --no-deps --force-recreate simulator | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "重建 simulator 容器失败。" }
  } finally {
    if ($null -eq $prevToken) { Remove-Item Env:PETNEST_DEMO_TOKEN -ErrorAction SilentlyContinue } else { $env:PETNEST_DEMO_TOKEN = $prevToken }
  }

  Wait-Endpoint "$SimulatorUrl/api/devices" 30 | Out-Null
  Invoke-RestMethod -Method Post -Uri "$SimulatorUrl/api/targets/petnest/test" -ContentType 'application/json' -Body '{}' | Out-Null
  $enableBody = @{ enabled = $true; deviceIds = @($DeviceIds) } | ConvertTo-Json -Compress
  Invoke-RestMethod -Method Put -Uri "$SimulatorUrl/api/targets/petnest" -ContentType 'application/json' -Body $enableBody | Out-Null
  foreach ($extId in $DeviceIds) {
    Invoke-RestMethod -Method Post -Uri "$SimulatorUrl/api/devices/$extId/start" -ContentType 'application/json' -Body '{}' | Out-Null
  }
  Write-Host "      模拟器联调已启用，设备 $($DeviceIds -join ', ') 开始每 5 秒上报。"
} else {
  Write-Host "[4/4] 已按参数跳过模拟器自动联调。"
}

Write-Host ""
Write-Host "PetNest AIoT 演示环境初始化完成：" -ForegroundColor Green
Write-Host "  - 门店管理端 : $AdminUrl  (admin / admin123)"
Write-Host "  - 主人端 H5  : http://127.0.0.1:8082  (user / user123)"
Write-Host "  - 设备模拟器 : $SimulatorUrl  (可直接调高 $($DeviceIds -join '/') 温度触发告警闭环)"

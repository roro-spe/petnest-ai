# PowerShell 7. 使用临时目录和独立回环端口。
param(
    [Parameter(Mandatory)][string]$MySqlBin,
    [Parameter(Mandatory)][string]$RedisBin,
    [int]$DbPort = 13317,
    [int]$RedisPort = 16379,
    [int]$AppPort = 18081,
    [switch]$InteractiveDemo,
    [switch]$Browser,
    [string]$PlaywrightCliPath = '',
    [string]$PlaywrightModulePath = '',
    [string]$BrowserExecutable = '',
    [switch]$WriteDemoSnapshot,
    [switch]$CheckOwnerDirectory,
    [switch]$CheckPets,
    [switch]$CheckBooking,
    [switch]$CheckStay,
    [switch]$CheckCare,
    [switch]$CheckAi,
    [switch]$CheckIot,
    [switch]$CheckBilling,
    [switch]$CheckReleaseFlow,
    [switch]$AiOnly,
    [switch]$CareOnly,
    [switch]$BookingOnly,
    [switch]$IotOnly
)
$ErrorActionPreference = 'Stop'
if ($CheckBilling -and ($InteractiveDemo -or $WriteDemoSnapshot -or $Browser -or $CheckReleaseFlow -or $CheckAi -or $CheckCare -or $CheckStay -or $CheckBooking -or $CheckIot -or $CheckOwnerDirectory -or $CheckPets -or $AiOnly -or $CareOnly -or $BookingOnly -or $IotOnly)) {
    # Billing writes a store-wide pricing rule for the fixed-fee snapshot assertions.
    throw '请单独使用 -CheckBilling 运行计价、收款与退款验收。'
}
if ($CheckReleaseFlow -and (!$Browser -or $CheckAi -or $CheckCare -or $CheckStay -or $CheckBooking -or $CheckIot -or $CheckOwnerDirectory -or $AiOnly -or $CareOnly -or $BookingOnly -or $IotOnly)) {
    throw '请单独使用 -CheckReleaseFlow -Browser 运行双端交付验收。'
}
$root = Split-Path $PSScriptRoot
$builtJar = Join-Path $root 'petnest-server/petnest-admin/target/petnest-admin-0.1.0-SNAPSHOT.jar'
$java = Join-Path $env:JAVA_HOME 'bin/java.exe'
$temp = Join-Path ([IO.Path]::GetTempPath()) ('petnest-p1-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $temp | Out-Null
# Each run uses one immutable JAR across all application restarts.
$jar = Join-Path $temp 'petnest.jar'
Copy-Item -LiteralPath $builtJar -Destination $jar -ErrorAction Stop
$data = Join-Path $temp 'data'
$mysql = Join-Path $MySqlBin 'mysql.exe'
$mysqlAdmin = Join-Path $MySqlBin 'mysqladmin.exe'
$redisCli = Join-Path $RedisBin 'redis-cli.exe'
$redis = Join-Path $RedisBin 'redis-server.exe'
$mysqld = Join-Path $MySqlBin 'mysqld.exe'
$uri = "http://127.0.0.1:$AppPort/api/v1"
$processes = [System.Collections.Generic.List[System.Diagnostics.Process]]::new()

function Start-LocalProcess($file, $arguments, $label, $variables = @{}) {
    $process = Start-Process -FilePath $file -ArgumentList $arguments -WorkingDirectory $temp -WindowStyle Hidden -PassThru -Environment $variables -RedirectStandardOutput (Join-Path $temp "$label.out") -RedirectStandardError (Join-Path $temp "$label.err")
    $processes.Add($process)
    return $process
}
function Wait-Until($label, $check, $seconds = 25) {
    $end = [DateTime]::UtcNow.AddSeconds($seconds)
    while ([DateTime]::UtcNow -lt $end) {
        if (& $check) { return }
        Start-Sleep -Milliseconds 500
    }
    throw "$label 检查超时，日志位于 $temp"
}
function Assert-Status($expected, $path, $method = 'Get', $token = '', $body = $null, $extraHeaders = @{}) {
    $headers = @{}
    if ($token) { $headers.Authorization = "Bearer $token" }
    foreach ($key in $extraHeaders.Keys) { $headers[$key] = $extraHeaders[$key] }
    $request = @{ Uri = "$uri$path"; Method = $method; Headers = $headers; TimeoutSec = 5; SkipHttpErrorCheck = $true }
    if ($null -ne $body) { $request.Body = $body | ConvertTo-Json -Compress; $request.ContentType = 'application/json' }
    $result = Invoke-WebRequest @request
    if ($result.StatusCode -ne $expected) { throw "$method $path expected $expected, got $($result.StatusCode)" }
    if ($result.Content) { return $result.Content | ConvertFrom-Json -NoEnumerate }
}
function Start-App($label, $profile = 'demo', $db = 'petnest_demo', $extra = @{}) {
    $variables = @{ DB_HOST = '127.0.0.1'; DB_PORT = "$DbPort"; DB_NAME = $db; DB_USER = 'root'; DB_PASSWORD = '';
        REDIS_HOST = '127.0.0.1'; REDIS_PORT = "$RedisPort"; REDIS_PASSWORD = '';
        SPRING_PROFILES_ACTIVE = $profile; PETNEST_SESSION_NAMESPACE = $profile }
    # 仅 -CheckIot 的 demo 启动使用快速 IoT 周期，prod 不注入模拟器相关覆盖；$extra 总是可覆盖默认值。
    if ($CheckIot -and $profile -eq 'demo') {
        $variables.IOT_SIMULATOR_INTERVAL_MS = '1000'
        $variables.IOT_SIMULATOR_INITIAL_DELAY_MS = '1000'
        $variables.IOT_ALERT_INTERVAL_MS = '500'
        $variables.IOT_ALERT_INITIAL_DELAY_MS = '500'
        $variables.IOT_OFFLINE_AFTER_MS = '5000'
        $variables.IOT_ALERT_FRESHNESS_MS = '60000'
    }
    foreach ($key in $extra.Keys) { $variables[$key] = $extra[$key] }
    $process = Start-LocalProcess $java @('-jar', ('"' + $jar + '"'), "--server.port=$AppPort", '--server.address=127.0.0.1') $label $variables
    Wait-Until $label { try { (Invoke-RestMethod "$uri/health" -TimeoutSec 1).status -eq 'UP' } catch { $false } } 45
    if ($profile -eq 'demo') {
        # Tomcat 先于 ApplicationRunner 的 DemoSeed 接收请求；等演示种子落库后再返回，避免首个登录偶发 401。
        Wait-Until "$label demo seed" { try {
            $accounts = & $mysql --no-defaults -h 127.0.0.1 -P $DbPort -u root -N -e "SELECT COUNT(*) FROM $db.pn_account;"
            $devices = & $mysql --no-defaults -h 127.0.0.1 -P $DbPort -u root -N -e "SELECT COUNT(*) FROM $db.pn_device;"
            ([int]$accounts -ge 7 -and [int]$devices -ge 2)
        } catch { $false } }
    }
    return $process
}

function Start-Preview {
    $node = (Get-Command node.exe).Source
    $null = Start-LocalProcess $node @(
        ('"' + (Join-Path $PSScriptRoot 'p1-static-preview.mjs') + '"'),
        ('"' + (Join-Path $root 'petnest-admin/dist') + '"'),
        ('"' + (Join-Path $root 'petnest-mini/dist/build/h5') + '"'),
        "$AppPort"
    ) 'preview'
    foreach ($port in 28083, 28084) {
        Wait-Until "网页预览 $port" { try { (Invoke-WebRequest "http://127.0.0.1:$port" -TimeoutSec 1).StatusCode -eq 200 } catch { $false } }
    }
}

try {
    $ports = @($DbPort, $RedisPort, $AppPort)
    if ($Browser -or $InteractiveDemo) { $ports += @(28083, 28084) }
    foreach ($port in $ports) {
        if (Test-NetConnection 127.0.0.1 -Port $port -InformationLevel Quiet -WarningAction SilentlyContinue) {
            throw "端口 $port 已被占用"
        }
    }
    & $mysqld --no-defaults --initialize-insecure "--datadir=$data" --console 2> (Join-Path $temp 'mysql-init.err')
    if ($LASTEXITCODE -ne 0) { throw 'MySQL initialization failed' }
    @('bind 127.0.0.1', "port $RedisPort", 'save ""', 'appendonly no') | Set-Content (Join-Path $temp 'redis.conf') -Encoding ascii
    $null = Start-LocalProcess $redis 'redis.conf' 'redis'
    $mysqlProcess = Start-LocalProcess $mysqld @('--no-defaults', ('--datadir="' + $data + '"'), "--port=$DbPort", '--bind-address=127.0.0.1', '--mysqlx=OFF', '--console') 'mysql'
    Wait-Until 'MySQL' { & $mysqlAdmin --no-defaults -h 127.0.0.1 -P $DbPort -u root ping 2>$null | Out-Null; $LASTEXITCODE -eq 0 }
    Wait-Until 'Redis' { (& $redisCli -h 127.0.0.1 -p $RedisPort PING 2>$null) -eq 'PONG' }
    & $mysql --no-defaults -h 127.0.0.1 -P $DbPort -u root -e 'CREATE DATABASE petnest_demo CHARACTER SET utf8mb4; CREATE DATABASE petnest_prod_check CHARACTER SET utf8mb4;'
    if ($LASTEXITCODE -ne 0) { throw 'Database creation failed' }

    $app = Start-App 'demo'
    if ($InteractiveDemo) {
        Start-Preview
        Write-Host '管理端 http://127.0.0.1:28083  账号 admin / admin123'
        Write-Host '主人端 http://127.0.0.1:28084  账号 user / user123（另有 user2 同名密码）'
        Write-Host '第二店员 admin2 / admin123；其余主人 user2~user5 密码均为 user123'
        Write-Host "使用临时演示库，下次启动会重新初始化。日志目录 $temp"
        $null = Read-Host '保留此终端。按 Enter 停止演示'
        return
    }
    $staffCredentials = @{ username = 'admin'; password = 'admin123' }
    $ownerCredentials = @{ username = 'user'; password = 'user123' }
    $staff = (Assert-Status 200 '/auth/staff/login' Post '' $staffCredentials).token
    $owner = (Assert-Status 200 '/auth/demo/owner' Post '' $ownerCredentials).token
    $null = Assert-Status 401 '/auth/staff/login' Post '' $ownerCredentials
    $null = Assert-Status 200 '/auth/me' Get $owner
    $null = Assert-Status 403 '/staff/menu' Get $owner
    if ($CheckBilling) { . (Join-Path $PSScriptRoot 'Test-BillingCases.ps1') }
    if ($CheckBooking) { . (Join-Path $PSScriptRoot 'Test-P3Cases.ps1') }
    if ($CheckCare) { . (Join-Path $PSScriptRoot 'Test-P5Cases.ps1') }
    if ($CheckAi) { . (Join-Path $PSScriptRoot 'Test-P6Cases.ps1') }
    if ($CheckStay) { . (Join-Path $PSScriptRoot 'Test-P4Cases.ps1') }
    if ($CheckIot) { . (Join-Path $PSScriptRoot 'Test-P7Cases.ps1') }
    if ($BookingOnly) { if (!$CheckBooking) { throw 'BookingOnly 需要 CheckBooking' }; return }
    if ($IotOnly) { if (!$CheckIot) { throw 'IotOnly 需要 CheckIot' }; return }
    if ($CheckPets) {
        $ownerId = (Assert-Status 200 '/staff/owners?keyword=user' Get $staff).items[0].id
        $secondOwner = (Assert-Status 200 '/auth/demo/owner' Post '' @{ username = 'user2'; password = 'user123' }).token
        $staff2 = (Assert-Status 200 '/auth/staff/login' Post '' @{ username = 'admin2'; password = 'admin123' }).token
        $body = @{ ownerId = $ownerId; name = '小花'; species = 'CAT' }
        $headers = @{ 'Idempotency-Key' = 'p2-test-create' }
        $created = Assert-Status 201 '/staff/pets' Post $staff $body $headers
        $repeated = Assert-Status 201 '/staff/pets' Post $staff $body $headers
        if ($created.id -ne $repeated.id) { throw '建档重试生成了不同的宠物' }
        $null = Assert-Status 409 '/staff/pets' Post $staff @{ ownerId = $ownerId; name = '另一只'; species = 'CAT' } $headers
        $null = Assert-Status 403 "/staff/pets?ownerId=$ownerId" Get $staff2
        $null = Assert-Status 404 "/owner/pets/$($created.id)" Get $secondOwner
        $pets = Assert-Status 200 ('/owner/pets?name=' + [uri]::EscapeDataString($body.name)) Get $owner
        if ($pets.total -ne 1 -or $pets.items[0].id -ne $created.id) { throw '店员建档未对主人可见' }
        $update = @{ name = '小花'; species = 'CAT'; version = 0 }
        $null = Assert-Status 200 "/owner/pets/$($created.id)" Patch $owner $update
        $conflict = Assert-Status 409 "/staff/pets/$($created.id)" Patch $staff $update
        if ($conflict.code -ne 'VERSION_CONFLICT' -or $conflict.current.version -ne 1) { throw '版本冲突结果异常' }
        $http = [System.Net.Http.HttpClient]::new()
        try {
            $tasks = foreach ($i in 1..2) {
                $req = [System.Net.Http.HttpRequestMessage]::new([System.Net.Http.HttpMethod]::Post, "$uri/owner/pets")
                $req.Headers.Authorization = [System.Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer', $owner)
                $req.Headers.Add('Idempotency-Key', 'p2-concurrent-create')
                $req.Content = [System.Net.Http.StringContent]::new('{"name":"Concurrency","species":"DOG","birthday":"2020-01-02"}', [Text.Encoding]::UTF8, 'application/json')
                $http.SendAsync($req)
            }
            [System.Threading.Tasks.Task]::WaitAll([System.Threading.Tasks.Task[]]$tasks)
            $results = @($tasks | ForEach-Object { if ([int]$_.Result.StatusCode -ne 201) { throw '并发建档失败' }; $_.Result.Content.ReadAsStringAsync().Result | ConvertFrom-Json })
            if ($results[0].id -ne $results[1].id) { throw '并发幂等请求生成多个档案' }
            $requests = foreach ($i in 1..2) {
                $req = [System.Net.Http.HttpRequestMessage]::new([System.Net.Http.HttpMethod]::Patch, "$uri/owner/pets/$($results[0].id)")
                $req.Headers.Authorization = [System.Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer', $owner)
                $req.Content = [System.Net.Http.StringContent]::new('{"name":"Concurrency","species":"DOG","birthday":"2020-01-02","version":0}', [Text.Encoding]::UTF8, 'application/json')
                $http.SendAsync($req)
            }
            [System.Threading.Tasks.Task]::WaitAll([System.Threading.Tasks.Task[]]$requests)
            $statuses = @($requests | ForEach-Object { [int]$_.Result.StatusCode } | Sort-Object)
            if ($statuses[0] -ne 200 -or $statuses[1] -ne 409) { throw "并发编辑状态异常：$statuses" }
        } finally { $http.Dispose() }
        $type = Assert-Status 201 '/staff/inventory/room-types' Post $staff @{ code='TYPE-A'; name='标准'; active=$true; species=@('CAT','DOG') }
        $room = Assert-Status 201 '/staff/inventory/rooms' Post $staff @{ code='ROOM-A'; name='房间'; active=$true; roomTypeId=$type.id }
        $slot = Assert-Status 201 '/staff/inventory/slots' Post $staff @{ code='SLOT-A'; enabled=$true; roomId=$room.id }
        $null = Assert-Status 201 '/staff/inventory/services' Post $staff @{ code='FEED'; name='喂食'; active=$true }
        $null = Assert-Status 403 '/staff/inventory/slots' Get $staff2
        $null = Assert-Status 200 "/staff/inventory/slots/$($slot.id)" Patch $staff @{ code='SLOT-A'; enabled=$false; roomId=$room.id; version=0 }
        $null = Assert-Status 409 "/staff/inventory/slots/$($slot.id)" Patch $staff @{ code='SLOT-A'; enabled=$false; roomId=$room.id; version=0 }
        Write-Output 'PASS: 并发建档幂等、并发版本竞争及库存基础权限'
        $null = Assert-Status 204 '/auth/logout' Post $secondOwner
        $null = Assert-Status 204 '/auth/logout' Post $staff2
        Write-Output 'PASS: 宠物代建、幂等重试、归属权限与跨端版本冲突'
    }
    if ($CheckOwnerDirectory) {
        $term = [uri]::EscapeDataString('主人')
        $path = "/staff/owners?keyword=$term&page=1&size=1"
        $page = Assert-Status 200 $path Get $staff
        if ($page.total -ne 2 -or $page.items.Count -ne 1 -or !$page.items[0].id -or $page.items[0].phone) {
            throw '主人查询分页或脱敏结果异常。'
        }
        $staff2 = (Assert-Status 200 '/auth/staff/login' Post '' @{ username = 'admin2'; password = 'admin123' }).token
        $null = Assert-Status 200 '/staff/menu' Get $staff2
        $null = Assert-Status 403 $path Get $staff2
        $null = Assert-Status 403 $path Get $owner
        $null = Assert-Status 422 '/staff/owners?keyword=x' Get $staff
        $null = Assert-Status 204 '/auth/logout' Post $staff2
        Write-Output 'PASS: 主人目录分页、脱敏与权限拒绝'
    }
    $menu = Assert-Status 200 '/staff/menu' Get $staff
    if ($menu[0].code -ne 'dashboard') { throw 'Unexpected menu' }
    $connections = Assert-Status 200 '/staff/system/dependencies' Get $staff
    if ($connections.redis -ne 'UP' -or $connections.database -ne 'UP') { throw 'Dependency check failed' }

    if ($Browser) {
        if ($CheckReleaseFlow) {
            $null = Assert-Status 201 '/owner/pets' Post $owner @{name='栗子'; species='DOG'; restrictions='适量活动'} @{'Idempotency-Key'='p8-demo-pet'}
        }
        $node = (Get-Command node.exe).Source
        Start-Preview
        $browserMarkers = @{
            p1 = 'PASS: desktop staff and 390px owner H5 login and logout, owner directory and stale pet edits'
            p3 = 'PASS: staff booking visible and cancelled by owner; owner self-booking distinguishes namesake pets'
            p4 = 'PASS: V16 checkout, cleaning gate, retry and stale clean replay across staff and owner browsers'
            p5 = 'PASS: care photo, draft privacy and reviewed publication'
            p6 = 'PASS: assessment review and cited owner chat'
            p7 = 'PASS: IoT alert acknowledged and owner environment shown'
            p8 = 'PASS: V30 booking, check-in, photo retry, report publication, checkout and cleaning'
        }
        $browserCases = if ($CheckReleaseFlow) { 'p8' } elseif ($CheckAi) { 'p6' } elseif ($CheckCare) { 'p5' } elseif ($CheckStay) { 'p4' } elseif ($CheckBooking) {
            if ($CheckOwnerDirectory) { 'p1' }
            'p3'
        } elseif ($CheckIot) { 'p7' } else { 'p1' }
        $cliCommand = if ($PlaywrightCliPath) { $node } else { 'npx.cmd' }
        $cli = if ($PlaywrightCliPath) { @($PlaywrightCliPath, '-s=petnest-p1') } else { @('--yes', '--package', '@playwright/cli', 'playwright-cli', '-s=petnest-p1') }
        $env:npm_config_registry = 'https://registry.npmjs.org/'
        Push-Location $temp
        try {
            if ($PlaywrightModulePath -and !$BrowserExecutable) { throw '指定 PlaywrightModulePath 时必须指定 BrowserExecutable' }
            if (!$PlaywrightModulePath) {
                & $cliCommand @cli open --browser=msedge
                if ($LASTEXITCODE -ne 0) { throw 'Edge 启动失败' }
            }
            foreach ($browserCase in $browserCases) {
                $browserScript = Join-Path $PSScriptRoot "$browserCase-browser.js"
                if ($PlaywrightModulePath) {
                    $browserOutput = & $node (Join-Path $PSScriptRoot 'p1-browser-run.cjs') $PlaywrightModulePath $browserScript $BrowserExecutable | Out-String
                } else {
                    $browserOutput = & $cliCommand @cli run-code --filename=$browserScript | Out-String
                }
                $browserMarker = $browserMarkers[$browserCase]
                if ($LASTEXITCODE -ne 0 -or !$browserOutput.Contains($browserMarker)) { throw "双端浏览器测试失败 ($browserCase)：$browserOutput" }
                Write-Output $browserMarker
            }
        } finally {
            if (!$PlaywrightModulePath) { & $cliCommand @cli close | Out-Null }
            Pop-Location
        }
        if ($CheckReleaseFlow) { Write-Output "V30 截图目录：$temp" }
    }
    if ($CheckCare) { . (Join-Path $PSScriptRoot 'Test-P5After.ps1') }
    if ($AiOnly) { if (!$CheckAi) { throw 'AiOnly requires CheckAi' }; return }
    if ($CareOnly) { if (!$CheckCare) { throw 'CareOnly requires CheckCare' }; return }
    $sessions = @(& $redisCli -p $RedisPort --scan --pattern 'petnest:demo:session:*')
    if ($sessions.Count -ne 2 -or ($sessions -join ' ').Contains($staff)) { throw 'Unexpected Redis session storage' }
    foreach ($key in $sessions) {
        $ttl = [int](& $redisCli -p $RedisPort TTL $key)
        if ($ttl -le 0 -or $ttl -gt 28800) { throw 'Invalid Redis session TTL' }
    }
    $null = Assert-Status 204 '/auth/logout' Post $owner
    $null = Assert-Status 401 '/auth/me' Get $owner
    Wait-Until 'Quartz persisted sample' {
        @(& $redisCli -p $RedisPort --scan --pattern 'petnest:demo:runtime:dependencies:*').Count -gt 0
    } 70
    $sampleKey = @(& $redisCli -p $RedisPort --scan --pattern 'petnest:demo:runtime:dependencies:*')[0]
    if ((& $redisCli -p $RedisPort GET $sampleKey) -ne 'database=UP,redis=UP') { throw 'Quartz sample incorrect' }
    Stop-Process -Id $app.Id
    $app.WaitForExit()

    foreach ($restart in 1..2) {
        $app = Start-App "demo-restart-$restart"
        $null = Assert-Status 200 '/auth/me' Get $staff
        $null = Assert-Status 401 '/auth/me' Get $owner
        $count = & $mysql --no-defaults -h 127.0.0.1 -P $DbPort -u root -N -e 'SELECT COUNT(*) FROM petnest_demo.pn_account;'
        if ($count -ne '7') { throw 'Demo accounts duplicated' }
        if ($CheckBooking) {
            $orderStatus = & $mysql --no-defaults -h 127.0.0.1 -P $DbPort -u root -N -e "SELECT status FROM petnest_demo.pn_order WHERE id=$($neighbor.id);"
            if ($orderStatus -ne 'RESERVED') { throw '预订重启后未保留' }
        }
        Stop-Process -Id $app.Id
        $app.WaitForExit()
    }
    if ($WriteDemoSnapshot) {
        $query = @"
SELECT JSON_OBJECT('username', a.username, 'type', a.account_type) FROM petnest_demo.pn_account a ORDER BY a.username;
"@
        $rows = & $mysql --no-defaults -h 127.0.0.1 -P $DbPort -u root -N --raw -e $query
        if ($LASTEXITCODE -ne 0) { throw '无法获取演示账号快照。' }
        $demoAccounts = @($rows | ForEach-Object { $_ | ConvertFrom-Json })
        $demoSnapshot = [ordered]@{
            schemaVersion = 1
            database = 'petnest_demo'
            accounts = $demoAccounts
        }
    }
    $app = Start-App 'prod' 'prod' 'petnest_prod_check'
    $null = Assert-Status 401 '/auth/demo/owner' Post '' $ownerCredentials
    $count = & $mysql --no-defaults -h 127.0.0.1 -P $DbPort -u root -N -e 'SELECT COUNT(*) FROM petnest_prod_check.pn_account;'
    if ($count -ne '0') { throw 'Demo accounts leaked to production' }
    if ($WriteDemoSnapshot) {
        $fixtures = Join-Path $PSScriptRoot 'fixtures'
        New-Item -ItemType Directory -Path $fixtures -Force | Out-Null
        $demoSnapshot | ConvertTo-Json -Depth 4 | Set-Content (Join-Path $fixtures 'p1-demo-accounts.json') -Encoding utf8
        Write-Output 'PASS: 已导出演示账号快照'
    }
    Write-Output 'PASS: empty MySQL boot, staff and owner login, RBAC, Redis TTL, logout revocation, Quartz sample, application restart, prod demo isolation.'
} finally {
    if ($mysqlProcess) {
        # MySQL for Windows can leave a child process after stopping its launcher.
        $mysqlConnection = @('--no-defaults', '--connect-timeout=2', '-h', '127.0.0.1', '-P', "$DbPort", '-u', 'root')
        try {
            $runningData = & $mysql @mysqlConnection -N --raw -e 'SELECT @@datadir' 2>$null
            if ($LASTEXITCODE -eq 0 -and $runningData -and
                [IO.Path]::GetFullPath($runningData).TrimEnd('\') -eq [IO.Path]::GetFullPath($data)) {
                & $mysqlAdmin @mysqlConnection shutdown 2>$null
            }
        } catch { Write-Warning "MySQL 正常停止失败：$($_.Exception.Message)" }
    }
    for ($i = $processes.Count - 1; $i -ge 0; $i--) {
        if (!$processes[$i].HasExited) { Stop-Process -Id $processes[$i].Id }
    }
}

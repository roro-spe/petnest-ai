# P7 验收：设备遥测、告警状态机与订单环境隔离。
# 由 Test-P1Local.ps1 在 -CheckIot 时 dot-source；只使用本次一次性 MySQL/Redis 与 demo profile。
# 依赖 Test-P1Local 提供的 $staff、$owner、$uri、$mysql、$DbPort、$redisCli、$RedisPort、$temp、$app、
# Assert-Status、Wait-Until、Start-App。所有等待均为轮询；本脚本结尾会自行切换 prod 并恢复 demo 应用。

# ---------- 辅助函数 ----------
function P7Iso([DateTimeOffset]$value) { return $value.UtcDateTime.ToString('yyyy-MM-ddTHH:mm:ss.fffZ') }

# PS 7.5+ 的 ConvertFrom-Json 会把 ISO 时间字符串自动转成 DateTime（Kind=Utc/Local）；
# 这里统一接受 DateTime / DateTimeOffset / ISO 字符串，避免字符串化时丢失时区。
function P7UtcMs($value) {
    if ($null -eq $value) { throw 'P7 需要非空的时间字段' }
    if ($value -is [DateTimeOffset]) { return $value.ToUnixTimeMilliseconds() }
    if ($value -is [DateTime]) { return ([DateTimeOffset]$value).ToUnixTimeMilliseconds() }
    $text = [string]$value
    if (!$text) { throw 'P7 需要非空的时间字段' }
    return [DateTimeOffset]::Parse($text, [Globalization.CultureInfo]::InvariantCulture).ToUnixTimeMilliseconds()
}

function P7Scalar([string]$sql) {
    $value = & $mysql --no-defaults --default-character-set=utf8mb4 -h 127.0.0.1 -P $DbPort -u root -N -e $sql
    if ($LASTEXITCODE -ne 0) { throw "P7 SQL 执行失败：$sql" }
    return ($value | Select-Object -First 1)
}

function P7Count([string]$sql) {
    $value = P7Scalar $sql
    if ($null -eq $value) { return 0 }
    return [int]$value
}

function P7RedisGet([string]$key) {
    $raw = & $redisCli -h 127.0.0.1 -p $RedisPort GET $key
    if ($LASTEXITCODE -ne 0) { throw "P7 Redis GET 失败：$key" }
    return (($raw | Out-String).Trim())
}

function P7RedisExists([string]$key) {
    $value = & $redisCli -h 127.0.0.1 -p $RedisPort EXISTS $key
    if ($LASTEXITCODE -ne 0) { throw "P7 Redis EXISTS 失败：$key" }
    return [int]$value
}

function P7LatestJson([string]$deviceId, [string]$metric) {
    $key = "petnest:demo:iot:latest:${deviceId}:${metric}"
    $raw = P7RedisGet $key
    if (!$raw) { throw "P7 Redis 缺少最新值键 $key" }
    try { return ($raw | ConvertFrom-Json) } catch { throw "P7 Redis 最新值不是合法 JSON：$key => $raw" }
}

# 读 epoch 毫秒（也兼容秒级/ISO），用于证明模拟器与告警调度心跳在推进。
function P7Heartbeat([string]$name) {
    $key = "petnest:demo:runtime:iot:$name"
    $text = P7RedisGet $key
    if (!$text) { throw "P7 缺少调度心跳键 $key" }
    if ($text -match '^\d{12,14}$') { return [long]$text }
    if ($text -match '^\d{9,11}$') { return ([long]$text * 1000) }
    $parsed = [DateTimeOffset]::MinValue
    if ([DateTimeOffset]::TryParse($text, [Globalization.CultureInfo]::InvariantCulture, [Globalization.DateTimeStyles]::RoundtripKind, [ref]$parsed)) {
        return $parsed.ToUnixTimeMilliseconds()
    }
    throw "P7 心跳键 $key 的值无法解析：$text"
}

function P7GetDevices {
    $listing = Assert-Status 200 '/staff/devices' Get $staff
    return $listing
}

# 返回 HTTP 状态码而不抛错，用于 prod 下“接口不可用”这类允许多种拒绝码的断言。
function P7StatusOf([string]$path, [string]$method = 'Get', [string]$token = '', $body = $null) {
    $headers = @{}
    if ($token) { $headers.Authorization = "Bearer $token" }
    $request = @{ Uri = "$uri$path"; Method = $method; Headers = $headers; TimeoutSec = 5; SkipHttpErrorCheck = $true }
    if ($null -ne $body) { $request.Body = $body | ConvertTo-Json -Compress; $request.ContentType = 'application/json' }
    $response = Invoke-WebRequest @request
    return [int]$response.StatusCode
}

function P7FindDevice([string]$externalId) {
    $listing = P7GetDevices
    $matched = @($listing.devices | Where-Object { $_.externalId -eq $externalId })
    if ($matched.Count -ne 1) { throw "P7 设备列表应唯一包含 $externalId，实际 $($matched.Count) 台" }
    return $matched[0]
}

function P7AlertItems([string]$deviceId) {
    $page = Assert-Status 200 "/staff/alerts?deviceId=$deviceId&page=1&size=50" Get $staff
    return @($page.items)
}

function P7RuleAlerts([string]$deviceId, [string]$ruleCode) {
    $items = @(P7AlertItems $deviceId)
    return @($items | Where-Object { $_.ruleCode -eq $ruleCode })
}

function P7SetScenario([string]$scenario, [string]$deviceId) {
    $result = Assert-Status 200 '/staff/demo/scenarios' Post $staff @{ scenario = $scenario; deviceId = $deviceId }
    if ($result.scenario -ne $scenario) { throw "P7 场景切换响应异常：期望 $scenario，实际 $($result.scenario)" }
    if (@($result.deviceIds) -notcontains $deviceId) { throw "P7 场景 $scenario 未作用于设备 $deviceId（返回 deviceIds=$(@($result.deviceIds) -join ',')）" }
    return $result
}

# 注入统一事件；deviceId 是 externalId。
function P7Inject([string]$externalId, [string]$eventId, [string]$metric, $value, [string]$sampleAt, [string]$unit = '') {
    $body = @{ source = 'SIMULATED'; deviceId = $externalId; eventId = $eventId; metric = $metric; value = $value; sampleAt = $sampleAt }
    if ($unit) { $body['unit'] = $unit }
    return Assert-Status 200 '/staff/demo/telemetry' Post $staff $body
}

# 等到“下一个整秒 + bufferMs”。sample_at / check_in_at 在 MySQL 中为秒级 TIMESTAMP，
# 用整秒对齐可以避免“动作前/动作后样本与边界落在同一秒”造成的包含歧义。
function P7NextSecond([int]$bufferMs = 250) {
    $now = [DateTime]::UtcNow
    Start-Sleep -Milliseconds (1000 - $now.Millisecond + $bufferMs)
}

function P7EnvPath([string]$kind, [string]$orderId, [string]$metric, [string]$from, [string]$to) {
    $prefix = if ($kind -eq 'staff') { '/staff' } else { '/owner' }
    return "$prefix/orders/$orderId/environment?metric=$([uri]::EscapeDataString($metric))&from=$([uri]::EscapeDataString($from))&to=$([uri]::EscapeDataString($to))"
}

function P7Env([string]$token, [string]$kind, [string]$orderId, [string]$metric, [string]$from, [string]$to) {
    return Assert-Status 200 (P7EnvPath $kind $orderId $metric $from $to) Get $token
}

function P7AssertWindowEcho($result, [string]$label, $from, $to) {
    if ((P7UtcMs $result.from) -ne (P7UtcMs $from)) { throw "$label from 未回显请求值：请求 $from，返回 $($result.from)" }
    if ((P7UtcMs $result.to) -ne (P7UtcMs $to)) { throw "$label to 未回显请求值：请求 $to，返回 $($result.to)" }
}

function P7AssertEnvOk($result, [string]$label, [string]$orderId, [string]$metric, [string]$unit, [double[]]$expectedValues,
        $expectStayFrom, $expectStayTo, $from, $to, [bool]$expectTruncated = $false) {
    if ($result.orderId -ne $orderId) { throw "$label orderId 应为 $orderId，实际 $($result.orderId)" }
    if ($result.metric -ne $metric) { throw "$label metric 应为 $metric，实际 $($result.metric)" }
    if ($result.unit -ne $unit) { throw "$label unit 应为 $unit，实际 $($result.unit)" }
    if ($result.status -ne 'OK') { throw "$label status 应为 OK，实际 $($result.status)（points=$(@($result.points).Count)）" }
    if ($result.truncated -ne $expectTruncated) { throw "$label truncated 应为 $expectTruncated，实际 $($result.truncated)" }
    P7AssertWindowEcho $result $label $from $to
    if ($expectStayFrom) {
        if (!$result.stayFrom -or (P7UtcMs $result.stayFrom) -ne (P7UtcMs $expectStayFrom)) { throw "$label stayFrom 应为 $expectStayFrom，实际 $($result.stayFrom)" }
    }
    if ($expectStayTo) {
        if (!$result.stayTo -or (P7UtcMs $result.stayTo) -ne (P7UtcMs $expectStayTo)) { throw "$label stayTo 应为 $expectStayTo，实际 $($result.stayTo)" }
    }
    $points = @($result.points)
    if ($points.Count -ne $expectedValues.Count) {
        throw "$label 应返回 $($expectedValues.Count) 个点，实际 $($points.Count)：$((@($points | ForEach-Object { "$($_.value)@$($_.sampleAt)" })) -join '; ')"
    }
    $sources = @($result.sources)
    if ($sources.Count -ne 1 -or $sources[0] -ne 'SIMULATED') { throw "$label sources 应只含 SIMULATED，实际 [$($sources -join ',')]" }
    for ($i = 0; $i -lt $points.Count; $i++) {
        $point = $points[$i]
        if ($null -eq $point.value) { throw "$label 第 $i 个点 value 为 null" }
        if ([Math]::Abs([double]$point.value - $expectedValues[$i]) -gt 0.001) { throw "$label 第 $i 个点值应为 $($expectedValues[$i])，实际 $($point.value)" }
        if ($point.unit -ne $unit) { throw "$label 第 $i 个点 unit 应为 $unit，实际 $($point.unit)" }
        if ($point.source -ne 'SIMULATED') { throw "$label 第 $i 个点 source 应为 SIMULATED，实际 $($point.source)" }
        if ([string]::IsNullOrWhiteSpace([string]$point.deviceName)) { throw "$label 第 $i 个点缺少 deviceName" }
        if (!$point.sampleAt) { throw "$label 第 $i 个点缺少 sampleAt" }
        if ($i -gt 0 -and (P7UtcMs $point.sampleAt) -lt (P7UtcMs $points[$i - 1].sampleAt)) { throw "$label 点顺序未按 sampleAt 升序" }
    }
    return $points
}

function P7AssertEnvNoData($result, [string]$label, [string]$orderId, [string]$metric, [string]$unit,
        $expectStayFrom, $expectStayTo, $from, $to) {
    if ($result.orderId -ne $orderId) { throw "$label orderId 应为 $orderId，实际 $($result.orderId)" }
    if ($result.metric -ne $metric) { throw "$label metric 应为 $metric，实际 $($result.metric)" }
    if ($result.unit -ne $unit) { throw "$label unit 应为 $unit，实际 $($result.unit)" }
    if ($result.status -ne 'NO_DATA') { throw "$label status 应为 NO_DATA，实际 $($result.status)（points=$(@($result.points).Count)）" }
    if (@($result.points).Count -ne 0) { throw "$label 在住无数据时 points 应为空，实际 $(@($result.points).Count) 个" }
    if (@($result.sources).Count -ne 0) { throw "$label 无数据时 sources 应为空，实际 [$(@($result.sources) -join ',')]" }
    if ($result.truncated -ne $false) { throw "$label truncated 应为 false，实际 $($result.truncated)" }
    P7AssertWindowEcho $result $label $from $to
    if ($expectStayFrom) {
        if (!$result.stayFrom -or (P7UtcMs $result.stayFrom) -ne (P7UtcMs $expectStayFrom)) { throw "$label stayFrom 应为 $expectStayFrom，实际 $($result.stayFrom)" }
    }
    if ($expectStayTo) {
        if (!$result.stayTo -or (P7UtcMs $result.stayTo) -ne (P7UtcMs $expectStayTo)) { throw "$label stayTo 应为 $expectStayTo，实际 $($result.stayTo)" }
    }
}

# ---------- 准备：独立账号、独立房型/房间/房位 ----------
$p7Denied = (Assert-Status 200 '/auth/staff/login' Post '' @{ username = 'admin2'; password = 'admin123' }).token
$p7OtherOwner = (Assert-Status 200 '/auth/demo/owner' Post '' @{ username = 'user2'; password = 'user123' }).token

$null = Assert-Status 403 '/staff/devices' Get $p7Denied
$null = Assert-Status 403 '/staff/devices' Post $p7Denied @{ externalId = 'p7-denied-dev'; name = 'P7 越权设备'; source = 'SIMULATED' }
$null = Assert-Status 403 '/staff/alert-rules' Get $p7Denied
$null = Assert-Status 403 '/staff/alert-rules' Post $p7Denied @{ code = 'p7-denied-rule'; name = 'P7 越权规则'; metric = 'temperature'; threshold = 28.0; consecutiveCount = 2; cooldownSeconds = 5 }
$null = Assert-Status 403 '/staff/alerts' Get $p7Denied
$null = Assert-Status 403 '/staff/alerts/1/ack' Post $p7Denied @{ version = 0; note = 'P7 越权确认' }
$null = Assert-Status 403 '/staff/demo/scenarios' Post $p7Denied @{ scenario = 'normal' }
$null = Assert-Status 403 '/staff/demo/telemetry' Post $p7Denied @{ source = 'SIMULATED'; deviceId = 'room-a'; eventId = 'p7-denied-evt'; metric = 'temperature'; value = 24.0; sampleAt = (P7Iso ([DateTimeOffset]::UtcNow)) }
$null = Assert-Status 403 '/staff/devices' Get $owner
Write-Output 'PASS: P7 无 staff:iot:manage 的 admin2 访问设备/规则/告警/确认/场景/事件注入均 403，主人不能访问员工设备接口'

$p7Type = (Assert-Status 201 '/staff/inventory/room-types' Post $staff @{ code = 'P7-TYPE'; name = 'P7 验收房型'; active = $true; species = @('DOG', 'CAT') }).id
$p7Room = (Assert-Status 201 '/staff/inventory/rooms' Post $staff @{ code = 'P7-ROOM'; name = 'P7 验收房间'; active = $true; roomTypeId = $p7Type }).id
$p7SlotA = (Assert-Status 201 '/staff/inventory/slots' Post $staff @{ code = 'P7-SLOT-A'; enabled = $true; roomId = $p7Room }).id
$p7SlotB = (Assert-Status 201 '/staff/inventory/slots' Post $staff @{ code = 'P7-SLOT-B'; enabled = $true; roomId = $p7Room }).id
$p7SlotC = (Assert-Status 201 '/staff/inventory/slots' Post $staff @{ code = 'P7-SLOT-C'; enabled = $true; roomId = $p7Room }).id

# 设备列表基本结构 + 快速环境变量生效 + 种子规则
$p7Listing0 = P7GetDevices
if ($p7Listing0.mode -ne 'demo') { throw "P7 验收必须在 demo profile 运行，实际 mode=$($p7Listing0.mode)" }
if ([int]$p7Listing0.offlineAfterSeconds -ne 5) { throw "P7 快速测试环境未生效：offlineAfterSeconds=$($p7Listing0.offlineAfterSeconds)，期望 5" }
if (@($p7Listing0.rooms | Where-Object { $_.id -eq $p7Room }).Count -ne 1) { throw 'P7 设备列表 rooms 未包含自建房间' }
if (@($p7Listing0.slots | Where-Object { $_.id -eq $p7SlotA }).Count -ne 1) { throw 'P7 设备列表 slots 未包含自建房位' }

$p7Rules = Assert-Status 200 '/staff/alert-rules' Get $staff
$p7SeedTemp = @($p7Rules | Where-Object { $_.code -eq 'temperature-high' })
$p7SeedHum = @($p7Rules | Where-Object { $_.code -eq 'humidity-high' })
if ($p7SeedTemp.Count -ne 1 -or [double]$p7SeedTemp[0].threshold -ne 28.0 -or [int]$p7SeedTemp[0].consecutiveCount -ne 2 -or [int]$p7SeedTemp[0].cooldownSeconds -ne 5 -or $p7SeedTemp[0].enabled -ne $true -or $p7SeedTemp[0].metric -ne 'temperature') {
    throw "种子规则 temperature-high 与契约不符：$($p7SeedTemp | ConvertTo-Json -Compress)"
}
if ($p7SeedHum.Count -ne 1 -or [double]$p7SeedHum[0].threshold -ne 80.0 -or [int]$p7SeedHum[0].consecutiveCount -ne 2 -or [int]$p7SeedHum[0].cooldownSeconds -ne 5 -or $p7SeedHum[0].enabled -ne $true) {
    throw "种子规则 humidity-high 与契约不符：$($p7SeedHum | ConvertTo-Json -Compress)"
}

# ---------- 设备注册、绑定历史与冲突 ----------
$p7BindDev = Assert-Status 201 '/staff/devices' Post $staff @{ externalId = 'p7-bind-dev'; name = 'P7 绑定历史设备'; source = 'SIMULATED' }
$p7BindDevId = [string]$p7BindDev.id
if (!$p7BindDevId -or $p7BindDev.source -ne 'SIMULATED' -or $p7BindDev.enabled -ne $true) { throw 'P7 创建设备响应异常' }
$null = P7SetScenario 'stopReporting' $p7BindDevId
$p7BT0 = P7Iso ([DateTimeOffset]::UtcNow.AddHours(-2))
$p7BT1 = P7Iso ([DateTimeOffset]::UtcNow.AddHours(-1))
$p7BT0min = P7Iso ([DateTimeOffset]::UtcNow.AddMinutes(-110))
$p7B1 = Assert-Status 201 "/staff/devices/$p7BindDevId/bindings" Post $staff @{ targetType = 'SLOT'; targetId = $p7SlotA; validFrom = $p7BT0; validTo = $null; note = 'P7 初始绑定' }
if ($p7B1.targetType -ne 'SLOT' -or $p7B1.targetId -ne $p7SlotA -or $p7B1.targetCode -ne 'P7-SLOT-A' -or !$p7B1.id) { throw "P7 创建设备绑定响应异常：$($p7B1 | ConvertTo-Json -Compress)" }
$p7B2 = Assert-Status 201 "/staff/devices/$p7BindDevId/bindings" Post $staff @{ targetType = 'SLOT'; targetId = $p7SlotB; validFrom = $p7BT1; validTo = $null; note = 'P7 迁移绑定' }
if ($p7B2.targetId -ne $p7SlotB -or $p7B2.targetCode -ne 'P7-SLOT-B') { throw 'P7 迁移绑定响应异常' }
$p7BindRows = @(& $mysql --no-defaults --default-character-set=utf8mb4 -h 127.0.0.1 -P $DbPort -u root -N -e "SELECT CONCAT(target_id,'|',(valid_to IS NULL),'|',COALESCE(valid_from<valid_to,0)) FROM petnest_demo.pn_device_binding WHERE device_id=$p7BindDevId ORDER BY valid_from,id")
if ($LASTEXITCODE -ne 0 -or $p7BindRows.Count -ne 2) { throw "P7 绑定历史应保留 2 条，实际 $($p7BindRows.Count) 条：$($p7BindRows -join '; ')" }
if ($p7BindRows[0] -ne "$($p7SlotA)|0|1") { throw "P7 旧绑定应被截止并保留为已关闭区间，实际 $($p7BindRows[0])（期望 target=$($p7SlotA)|valid_to非空|valid_to>valid_from）" }
if ($p7BindRows[1] -ne "$($p7SlotB)|1|0") { throw "P7 新绑定应为开放区间，实际 $($p7BindRows[1])" }
# 时区无关：旧绑定截止时刻必须恰好等于新绑定的生效起点（历史保留且不产生重叠/空档）。
$p7BindRelation = P7Scalar "SELECT COUNT(*) FROM petnest_demo.pn_device_binding b1 JOIN petnest_demo.pn_device_binding b2 ON b2.device_id=b1.device_id WHERE b1.device_id=$p7BindDevId AND b1.target_type='SLOT' AND b1.target_id=$p7SlotA AND b1.valid_to IS NOT NULL AND b2.target_type='SLOT' AND b2.target_id=$p7SlotB AND b2.valid_to IS NULL AND b1.valid_to=b2.valid_from AND b1.valid_from<b1.valid_to"
if ([int]$p7BindRelation -ne 1) { throw 'P7 旧开放绑定的 valid_to 未恰好截止于新绑定 valid_from' }
$p7BindDevNow = P7FindDevice 'p7-bind-dev'
if (!$p7BindDevNow.binding -or $p7BindDevNow.binding.targetId -ne $p7SlotB -or $p7BindDevNow.binding.targetCode -ne 'P7-SLOT-B' -or $p7BindDevNow.binding.validTo) { throw "P7 设备当前绑定应为开放中的 P7-SLOT-B：$($p7BindDevNow.binding | ConvertTo-Json -Compress)" }

$p7Conflict1 = Assert-Status 409 "/staff/devices/$p7BindDevId/bindings" Post $staff @{ targetType = 'SLOT'; targetId = $p7SlotC; validFrom = $p7BT0; validTo = $null; note = 'P7 与旧绑定重叠' }
if ($p7Conflict1.code -ne 'BINDING_CONFLICT') { throw "P7 与旧绑定重叠应返回 BINDING_CONFLICT，实际 $($p7Conflict1.code)" }
$p7Conflict2 = Assert-Status 409 "/staff/devices/$p7BindDevId/bindings" Post $staff @{ targetType = 'SLOT'; targetId = $p7SlotC; validFrom = $p7BT1; validTo = $null; note = 'P7 与开放绑定同起点' }
if ($p7Conflict2.code -ne 'BINDING_CONFLICT') { throw "P7 与开放绑定同起点应返回 BINDING_CONFLICT，实际 $($p7Conflict2.code)" }
if ((P7Count "SELECT COUNT(*) FROM petnest_demo.pn_device_binding WHERE device_id=$p7BindDevId") -ne 2) { throw 'P7 绑定冲突请求不应写入新绑定' }
Write-Output 'PASS: P7 设备注册/重复 409、开放绑定自动截止并保留历史、重叠绑定 409 BINDING_CONFLICT'

# ---------- V26：统一事件注入、去重、乱序、零值与缺测 ----------
$p7DevA = Assert-Status 201 '/staff/devices' Post $staff @{ externalId = 'p7-v26-dev'; name = 'P7 V26 遥测设备'; source = 'SIMULATED' }
$p7DevAId = [string]$p7DevA.id
$p7DupDev = Assert-Status 409 '/staff/devices' Post $staff @{ externalId = 'p7-v26-dev'; name = 'P7 V26 重复设备'; source = 'SIMULATED' }
if ($p7DupDev.code -ne 'DEVICE_CONFLICT') { throw "重复设备 externalId 应返回 409 DEVICE_CONFLICT，实际 $($p7DupDev.code)" }
# 先停止模拟上报再绑定：本用例所有遥测都由手动注入产生，避免模拟器自动数据干扰精确断言。
$null = P7SetScenario 'stopReporting' $p7DevAId
$p7BindFromA = P7Iso ([DateTimeOffset]::UtcNow.AddMinutes(-15))
$p7BindA = Assert-Status 201 "/staff/devices/$p7DevAId/bindings" Post $staff @{ targetType = 'SLOT'; targetId = $p7SlotA; validFrom = $p7BindFromA; validTo = $null; note = 'P7 V26 遥测绑定' }
if ($p7BindA.targetType -ne 'SLOT' -or $p7BindA.targetId -ne $p7SlotA -or $p7BindA.targetCode -ne 'P7-SLOT-A' -or $p7BindA.validTo) { throw "P7 V26 绑定响应异常：$($p7BindA | ConvertTo-Json -Compress)" }

# 无数据设备：不绑定、不上报，用于证明“缺失”不是 0。
$p7DevN = Assert-Status 201 '/staff/devices' Post $staff @{ externalId = 'p7-v26-nodata'; name = 'P7 V26 无数据设备'; source = 'SIMULATED' }
$p7DevNId = [string]$p7DevN.id
$null = P7SetScenario 'stopReporting' $p7DevNId

# 心跳键出现并推进（证明模拟器/告警调度已启动）。
Wait-Until 'P7 调度心跳键出现' {
    (P7RedisGet 'petnest:demo:runtime:iot:alert') -match '^\d+' -and (P7RedisGet 'petnest:demo:runtime:iot:simulator') -match '^\d+'
} 20
$p7HbAlertStart = P7Heartbeat 'alert'
$p7HbSimStart = P7Heartbeat 'simulator'
Wait-Until 'P7 调度心跳推进' { (P7Heartbeat 'alert') -gt $p7HbAlertStart -and (P7Heartbeat 'simulator') -gt $p7HbSimStart } 10

# 等待若干模拟器 tick，确认 stopReporting 后无自动上报。
Start-Sleep -Milliseconds 1500
$p7RowsDevA = "SELECT COUNT(*) FROM petnest_demo.pn_telemetry WHERE device_id=$p7DevAId"
$p7RowsDevN = "SELECT COUNT(*) FROM petnest_demo.pn_telemetry WHERE device_id=$p7DevNId"
if ((P7Count $p7RowsDevN) -ne 0) { throw 'P7 V26 未绑定设备不应对应任何遥测' }
if ((P7Count $p7RowsDevA) -ne 0) { throw 'P7 V26 场景 stopReporting 后模拟器仍为设备 A 上报，无法进行确定性注入验收' }

# 无数据设备：latest 缺失（null/缺键）、状态 NO_DATA、无绑定、Redis 无 latest 键。
$p7NoDataDev = P7FindDevice 'p7-v26-nodata'
if ($p7NoDataDev.status -ne 'NO_DATA') { throw "P7 V26 无数据设备状态应为 NO_DATA，实际 $($p7NoDataDev.status)" }
if ($p7NoDataDev.enabled -ne $true -or $p7NoDataDev.source -ne 'SIMULATED' -or $p7NoDataDev.scenario -ne 'stopReporting') { throw 'P7 V26 无数据设备字段异常' }
if ($null -ne $p7NoDataDev.binding) { throw 'P7 V26 未绑定设备的 binding 应为 null' }
if ($null -ne $p7NoDataDev.latest -and ($null -ne $p7NoDataDev.latest.temperature -or $null -ne $p7NoDataDev.latest.humidity)) { throw 'P7 V26 无数据设备的 latest 应为 null/缺键' }
if ((P7RedisExists "petnest:demo:iot:latest:${p7DevNId}:temperature") -ne 0 -or (P7RedisExists "petnest:demo:iot:latest:${p7DevNId}:humidity") -ne 0) { throw 'P7 V26 缺失指标不应在 Redis 中生成 latest 键' }
$p7DevA0 = P7FindDevice 'p7-v26-dev'
if ($null -ne $p7DevA0.latest.temperature -or $null -ne $p7DevA0.latest.humidity) { throw 'P7 V26 注入前设备 A 的 latest 应为空' }
if ((P7RedisExists "petnest:demo:iot:latest:${p7DevAId}:temperature") -ne 0) { throw 'P7 V26 注入前设备 A 不应有 Redis latest 键' }

# 1) 正常值（sampleAt 过去 3 秒，仍在 60 秒新鲜窗口内）。
$p7NormalAt = P7Iso ([DateTimeOffset]::UtcNow.AddSeconds(-3))
$p7R = P7Inject 'p7-v26-dev' 'p7-v26-normal' 'temperature' 24.5 $p7NormalAt 'C'
if ($p7R.accepted -ne $true -or $p7R.duplicate -ne $false -or $p7R.externalId -ne 'p7-v26-dev' -or $p7R.eventId -ne 'p7-v26-normal' -or $p7R.metric -ne 'temperature') { throw "P7 V26 正常注入响应异常：$($p7R | ConvertTo-Json -Compress)" }
if ((P7Count "SELECT COUNT(*) FROM petnest_demo.pn_telemetry WHERE device_id=$p7DevAId AND event_id='p7-v26-normal'") -ne 1) { throw 'P7 V26 正常值未按唯一事件落库 1 行' }
$p7DbNormal = P7Scalar "SELECT CONCAT(reading_value,'|',unit,'|',source) FROM petnest_demo.pn_telemetry WHERE device_id=$p7DevAId AND event_id='p7-v26-normal'"
if ($p7DbNormal -ne '24.50|C|SIMULATED') { throw "P7 V26 正常值落库异常：$p7DbNormal" }
$p7LatestA = P7LatestJson $p7DevAId 'temperature'
if ([Math]::Abs([double]$p7LatestA.value - 24.5) -gt 0.001 -or $p7LatestA.source -ne 'SIMULATED' -or $p7LatestA.unit -ne 'C' -or $p7LatestA.eventId -ne 'p7-v26-normal') { throw "P7 V26 正常值 Redis latest 异常：$($p7LatestA | ConvertTo-Json -Compress)" }
$p7DevA1 = P7FindDevice 'p7-v26-dev'
if ($p7DevA1.status -ne 'ONLINE' -or $null -eq $p7DevA1.latest.temperature -or [Math]::Abs([double]$p7DevA1.latest.temperature.value - 24.5) -gt 0.001) { throw "P7 V26 正常值后设备列表 latest 异常：$($p7DevA1 | ConvertTo-Json -Compress)" }

# 2) 重复 eventId：即使内容/时间被改写，也不新增行、不覆盖已落库值和 Redis。
$p7DupAt = P7Iso ([DateTimeOffset]::UtcNow)
$p7R = P7Inject 'p7-v26-dev' 'p7-v26-normal' 'temperature' 26.5 $p7DupAt 'C'
if ($p7R.accepted -ne $true -or $p7R.duplicate -ne $true) { throw "P7 V26 重复 eventId 应返回 duplicate=true，实际：$($p7R | ConvertTo-Json -Compress)" }
if ((P7Count $p7RowsDevA) -ne 1) { throw "P7 V26 重复 eventId 不应累加遥测行，实际 $(P7Count $p7RowsDevA) 行" }
if ((P7Scalar "SELECT CONCAT(reading_value,'|',unit) FROM petnest_demo.pn_telemetry WHERE device_id=$p7DevAId AND event_id='p7-v26-normal'") -ne '24.50|C') { throw 'P7 V26 重复 eventId 改写了已落库的原始值' }
$p7LatestA = P7LatestJson $p7DevAId 'temperature'
if ([Math]::Abs([double]$p7LatestA.value - 24.5) -gt 0.001) { throw "P7 V26 重复 eventId 覆盖了 Redis latest：$($p7LatestA.value)" }

# 3) 较新值（单位使用 °C，验证规范化到 C）。
$p7NewerAt = P7Iso ([DateTimeOffset]::UtcNow)
$p7R = P7Inject 'p7-v26-dev' 'p7-v26-newer' 'temperature' 25.5 $p7NewerAt '°C'
if ($p7R.accepted -ne $true -or $p7R.duplicate -ne $false) { throw 'P7 V26 较新值注入失败' }
if ((P7Count $p7RowsDevA) -ne 2) { throw "P7 V26 较新值应新增 1 行，实际共 $(P7Count $p7RowsDevA) 行" }
$p7LatestA = P7LatestJson $p7DevAId 'temperature'
if ([Math]::Abs([double]$p7LatestA.value - 25.5) -gt 0.001 -or $p7LatestA.eventId -ne 'p7-v26-newer' -or $p7LatestA.unit -ne 'C') { throw "P7 V26 较新值 Redis latest 异常：$($p7LatestA | ConvertTo-Json -Compress)" }
$p7DevA2 = P7FindDevice 'p7-v26-dev'
if ([Math]::Abs([double]$p7DevA2.latest.temperature.value - 25.5) -gt 0.001) { throw "P7 V26 较新值后设备列表 latest 应为 25.5，实际 $($p7DevA2.latest.temperature.value)" }

# 4) 乱序旧值（sampleAt 比“正常值/较新值”都早）：落库但不覆盖 Redis latest。
$p7OlderAt = P7Iso ([DateTimeOffset]::UtcNow.AddSeconds(-20))
$p7R = P7Inject 'p7-v26-dev' 'p7-v26-older' 'temperature' 19.5 $p7OlderAt 'C'
if ($p7R.accepted -ne $true -or $p7R.duplicate -ne $false) { throw 'P7 V26 乱序旧值注入失败' }
if ((P7Count $p7RowsDevA) -ne 3) { throw "P7 V26 乱序旧值应新增 1 行，实际共 $(P7Count $p7RowsDevA) 行" }
if ((P7Scalar "SELECT reading_value FROM petnest_demo.pn_telemetry WHERE device_id=$p7DevAId AND event_id='p7-v26-older'") -ne '19.50') { throw 'P7 V26 乱序旧值未落库' }
$p7LatestA = P7LatestJson $p7DevAId 'temperature'
if ([Math]::Abs([double]$p7LatestA.value - 25.5) -gt 0.001 -or $p7LatestA.eventId -ne 'p7-v26-newer') { throw "P7 V26 旧值覆盖了 Redis latest：value=$($p7LatestA.value), eventId=$($p7LatestA.eventId)" }
$p7DevA3 = P7FindDevice 'p7-v26-dev'
if ([Math]::Abs([double]$p7DevA3.latest.temperature.value - 25.5) -gt 0.001) { throw "P7 V26 旧值后设备列表 latest 应为 25.5，实际 $($p7DevA3.latest.temperature.value)" }
$p7SqlLatest = P7Scalar "SELECT CONCAT(reading_value,'|',event_id) FROM petnest_demo.pn_telemetry WHERE device_id=$p7DevAId AND metric='temperature' ORDER BY sample_at DESC,id DESC LIMIT 1"
if ($p7SqlLatest -ne '25.50|p7-v26-newer') { throw "P7 V26 历史库按 sample_at 的最新行异常：$p7SqlLatest" }

# 5) 真实 0 值：必须落库为 0.00、Redis 存值 0、设备 latest 显示 0（不能当缺失）。
Start-Sleep -Milliseconds 350
$p7ZeroAt = P7Iso ([DateTimeOffset]::UtcNow)
$p7R = P7Inject 'p7-v26-dev' 'p7-v26-zero' 'temperature' 0 $p7ZeroAt
if ($p7R.accepted -ne $true -or $p7R.duplicate -ne $false) { throw 'P7 V26 真实 0 值注入失败' }
if ((P7Count $p7RowsDevA) -ne 4) { throw "P7 V26 0 值应新增 1 行，实际共 $(P7Count $p7RowsDevA) 行" }
if ((P7Scalar "SELECT CONCAT(reading_value,'|',unit) FROM petnest_demo.pn_telemetry WHERE device_id=$p7DevAId AND event_id='p7-v26-zero'") -ne '0.00|C') { throw 'P7 V26 0 值未以 0.00 落库' }
$p7LatestA = P7LatestJson $p7DevAId 'temperature'
if ($null -eq $p7LatestA.value -or [double]$p7LatestA.value -ne 0 -or $p7LatestA.eventId -ne 'p7-v26-zero') { throw "P7 V26 0 值在 Redis 中未存为 0：$($p7LatestA | ConvertTo-Json -Compress)" }
$p7DevA4 = P7FindDevice 'p7-v26-dev'
if ($null -eq $p7DevA4.latest.temperature) { throw 'P7 V26 真实 0 值在设备列表中被当成缺失（latest.temperature=null）' }
if ([double]$p7DevA4.latest.temperature.value -ne 0) { throw "P7 V26 设备列表温度应为 0，实际 $($p7DevA4.latest.temperature.value)" }
if ($null -ne $p7DevA4.latest.humidity) {
    # 仅当模拟器没有提前上报湿度时才要求“湿度缺失”；正常路径下 stopReporting 先于绑定，应为 null。
    throw 'P7 V26 未上报的湿度不应有 latest 值'
}

# 6) 迟到旧高温样本：落库但既不成为最新值，也不能触发告警（此时最新值为 0，低于 28 阈值）。
$p7Late1At = P7Iso ([DateTimeOffset]::UtcNow.AddSeconds(-26))
$p7Late2At = P7Iso ([DateTimeOffset]::UtcNow.AddSeconds(-25))
$p7R = P7Inject 'p7-v26-dev' 'p7-v26-late-1' 'temperature' 42.0 $p7Late1At 'C'
if ($p7R.accepted -ne $true -or $p7R.duplicate -ne $false) { throw 'P7 V26 迟到旧高温 1 注入失败' }
$p7R = P7Inject 'p7-v26-dev' 'p7-v26-late-2' 'temperature' 41.0 $p7Late2At 'C'
if ($p7R.accepted -ne $true -or $p7R.duplicate -ne $false) { throw 'P7 V26 迟到旧高温 2 注入失败' }
if ((P7Count $p7RowsDevA) -ne 6) { throw "P7 V26 迟到旧值应落库 2 行，实际共 $(P7Count $p7RowsDevA) 行" }
$p7LatestA = P7LatestJson $p7DevAId 'temperature'
if ([double]$p7LatestA.value -ne 0 -or $p7LatestA.eventId -ne 'p7-v26-zero') { throw "P7 V26 迟到旧高温覆盖了 Redis latest：$($p7LatestA | ConvertTo-Json -Compress)" }
$p7DevA5 = P7FindDevice 'p7-v26-dev'
if ([double]$p7DevA5.latest.temperature.value -ne 0) { throw "P7 V26 迟到旧高温后设备列表 latest 应仍为 0，实际 $($p7DevA5.latest.temperature.value)" }
# 给告警评估调度至少 1.5 秒（≥3 个评估周期）运行，再检查告警。
$p7HbBeforeLate = P7Heartbeat 'alert'
Wait-Until 'P7 V26 迟到旧高温后告警评估推进' { (P7Heartbeat 'alert') -ge ($p7HbBeforeLate + 1500) } 10
$p7AlertsA = @(P7AlertItems $p7DevAId)
if ($p7AlertsA.Count -ne 0) { throw "P7 V26 迟到旧高温不应触发告警，实际 $($p7AlertsA.Count) 条：$($p7AlertsA[0] | ConvertTo-Json -Compress)" }
if ((P7Count "SELECT COUNT(*) FROM petnest_demo.pn_alert_event WHERE device_id=$p7DevAId") -ne 0) { throw 'P7 V26 迟到旧高温不应写入告警表' }
# 缺测 vs 零值最终复核：设备 A 温度键存在且为 0；无数据设备两个指标都没有键、latest 仍为空。
if ((P7RedisExists "petnest:demo:iot:latest:${p7DevAId}:temperature") -ne 1) { throw 'P7 V26 设备 A 温度 latest 键应存在' }
if ((P7RedisExists "petnest:demo:iot:latest:${p7DevNId}:temperature") -ne 0 -or (P7RedisExists "petnest:demo:iot:latest:${p7DevNId}:humidity") -ne 0) { throw 'P7 V26 缺测设备不应生成 latest 键' }
$p7NoDataFinal = P7FindDevice 'p7-v26-nodata'
if ($null -ne $p7NoDataFinal.latest -and ($null -ne $p7NoDataFinal.latest.temperature -or $null -ne $p7NoDataFinal.latest.humidity)) { throw 'P7 V26 缺测设备 latest 仍应为 null' }
$p7LateRow = P7Scalar "SELECT CONCAT(reading_value,'|',DATE_FORMAT(sample_at,'%Y-%m-%dT%H:%i:%sZ')) FROM petnest_demo.pn_telemetry WHERE device_id=$p7DevAId AND event_id='p7-v26-late-1'"
if (!$p7LateRow.StartsWith('42.00|')) { throw "P7 V26 迟到旧高温历史行异常：$p7LateRow" }
Write-Output 'PASS: P7 V26 统一事件注入（正常/重复/较新/乱序旧值/真实0/迟到旧高温）：DB 去重、Redis latest 不回退、0 与缺失区分、迟到旧值不触发告警'

# ---------- V27：告警开启、确认、恢复、冷却、重启与离线 ----------
# 新建一条永不被触发的规则（阈值 99°C），验证 POST /staff/alert-rules 与列表读取；生命周期使用种子规则 temperature-high。
$p7Rule = Assert-Status 201 '/staff/alert-rules' Post $staff @{ code = 'p7-temp-guard'; name = 'P7 高阈值哨兵规则'; metric = 'temperature'; threshold = 99.0; consecutiveCount = 2; cooldownSeconds = 5 }
if (!$p7Rule.id -or $p7Rule.code -ne 'p7-temp-guard' -or $p7Rule.metric -ne 'temperature' -or [double]$p7Rule.threshold -ne 99.0 -or [int]$p7Rule.consecutiveCount -ne 2 -or [int]$p7Rule.cooldownSeconds -ne 5 -or $p7Rule.enabled -ne $true) { throw "P7 创建告警规则响应异常：$($p7Rule | ConvertTo-Json -Compress)" }
$p7Rules = Assert-Status 200 '/staff/alert-rules' Get $staff
if (@($p7Rules | Where-Object { $_.code -eq 'p7-temp-guard' }).Count -ne 1) { throw 'P7 新建告警规则未出现在规则列表' }

$p7DevB = Assert-Status 201 '/staff/devices' Post $staff @{ externalId = 'p7-v27-sim'; name = 'P7 V27 告警设备'; source = 'SIMULATED' }
$p7DevBId = [string]$p7DevB.id
$null = P7SetScenario 'stopReporting' $p7DevBId
$p7BindFromB = P7Iso ([DateTimeOffset]::UtcNow.AddMinutes(-15))
$p7BindB = Assert-Status 201 "/staff/devices/$p7DevBId/bindings" Post $staff @{ targetType = 'SLOT'; targetId = $p7SlotB; validFrom = $p7BindFromB; validTo = $null; note = 'P7 V27 告警绑定' }
if ($p7BindB.targetCode -ne 'P7-SLOT-B') { throw 'P7 V27 绑定目标异常' }
$p7RowsDevB = "SELECT COUNT(*) FROM petnest_demo.pn_telemetry WHERE device_id=$p7DevBId"

# 切到 highTemperature；模拟器下一 tick 起持续上报 30.5°C，连续 2 次 > 28.0 后应产生唯一 OPEN。
$p7HighAt = P7Iso ([DateTimeOffset]::UtcNow)
$null = P7SetScenario 'highTemperature' $p7DevBId
Wait-Until 'P7 V27 高温场景触发 OPEN 告警' {
    @(P7RuleAlerts $p7DevBId 'temperature-high' | Where-Object { $_.state -eq 'OPEN' }).Count -ge 1
} 30
$p7OpenRows = @(P7RuleAlerts $p7DevBId 'temperature-high' | Where-Object { $_.state -eq 'OPEN' })
if ($p7OpenRows.Count -ne 1) { throw "P7 V27 首次开启应有唯一 OPEN，实际 $($p7OpenRows.Count) 条" }
$p7Open1 = $p7OpenRows[0]
if ($p7Open1.state -ne 'OPEN' -or $p7Open1.source -ne 'SIMULATED' -or $p7Open1.metric -ne 'temperature' -or $p7Open1.ruleCode -ne 'temperature-high') { throw "P7 V27 告警字段异常：$($p7Open1 | ConvertTo-Json -Compress)" }
if ($p7Open1.deviceId -ne $p7DevBId -or $p7Open1.externalId -ne 'p7-v27-sim' -or $p7Open1.deviceName -ne 'P7 V27 告警设备') { throw "P7 V27 告警设备关联异常：$($p7Open1 | ConvertTo-Json -Compress)" }
if ([double]$p7Open1.threshold -ne 28.0) { throw "P7 V27 告警阈值应为 28.0，实际 $($p7Open1.threshold)" }
if ([double]$p7Open1.openedValue -le 28.0 -or [double]$p7Open1.openedValue -gt 45.0) { throw "P7 V27 openedValue 不合理（应 >28 且 ≤45）：$($p7Open1.openedValue)" }
if (!$p7Open1.openedAt -or $p7Open1.closedAt -or $p7Open1.closeReason -or $p7Open1.acknowledged -ne $false -or [long]$p7Open1.version -ne 0) { throw "P7 V27 新 OPEN 告警的关闭/确认/版本字段异常：$($p7Open1 | ConvertTo-Json -Compress)" }
$p7OpenMs = P7UtcMs $p7Open1.openedAt
$p7HighMs = P7UtcMs $p7HighAt
# opened_at 为秒级 TIMESTAMP（可能向下取整最多 999ms）；告警需连续 2 个新鲜样本，正常应晚于设置时间。
if ($p7OpenMs -lt ($p7HighMs - 1000)) { throw "P7 V27 openedAt 早于高温场景设置时间：openedAt=$($p7Open1.openedAt) ($p7OpenMs)，highAt=$p7HighAt ($p7HighMs)" }
$p7DevBOpen = P7FindDevice 'p7-v27-sim'
if ($p7DevBOpen.scenario -ne 'highTemperature' -or $p7DevBOpen.status -ne 'ONLINE') { throw "P7 V27 高温场景期间设备状态异常：scenario=$($p7DevBOpen.scenario), status=$($p7DevBOpen.status)" }
if ($null -eq $p7DevBOpen.latest.temperature -or [double]$p7DevBOpen.latest.temperature.value -le 28.0) { throw 'P7 V27 高温场景期间设备 latest 温度应高于阈值' }

# 持续上报期间不得重复开启（等待遥测继续增长并经过多次评估）。
$p7HbWait = P7Heartbeat 'alert'
$p7TelB = P7Count $p7RowsDevB
Wait-Until 'P7 V27 高温持续期间遥测与评估继续推进' { (P7Count $p7RowsDevB) -ge ($p7TelB + 2) -and (P7Heartbeat 'alert') -ge ($p7HbWait + 1500) } 15
$p7Rows1 = @(P7RuleAlerts $p7DevBId 'temperature-high')
if ($p7Rows1.Count -ne 1 -or $p7Rows1[0].state -ne 'OPEN' -or $p7Rows1[0].id -ne $p7Open1.id) { throw "P7 V27 高温持续期间出现重复/异常告警：$($p7Rows1 | ForEach-Object { "$($_.id):$($_.state)" } -join ', ')" }
if ((P7Count "SELECT COUNT(*) FROM petnest_demo.pn_alert_event WHERE device_id=$p7DevBId AND rule_id=$($p7Open1.ruleId)") -ne 1) { throw 'P7 V27 高温持续期间告警表出现重复行' }
$p7OpenFilter = Assert-Status 200 "/staff/alerts?state=OPEN&deviceId=$p7DevBId&page=1&size=50" Get $staff
$p7OpenFiltered = @($p7OpenFilter.items | Where-Object { $_.ruleCode -eq 'temperature-high' })
if ($p7OpenFiltered.Count -ne 1 -or $p7OpenFiltered[0].id -ne $p7Open1.id) { throw 'P7 V27 state=OPEN&deviceId 筛选结果异常' }

# 确认处理：错误版本 409；正确版本 200 并写入确认人/时间/备注；重复确认 409。
$p7WrongVer = Assert-Status 409 "/staff/alerts/$($p7Open1.id)/ack" Post $staff @{ version = [long]$p7Open1.version + 7; note = 'P7 错误版本确认' }
if ($p7WrongVer.code -ne 'VERSION_CONFLICT') { throw "P7 V27 错误版本确认应返回 409 VERSION_CONFLICT，实际 $($p7WrongVer.code)" }
$p7Still = @(P7RuleAlerts $p7DevBId 'temperature-high' | Where-Object { $_.id -eq $p7Open1.id })[0]
if ($p7Still.acknowledged -ne $false -or [long]$p7Still.version -ne [long]$p7Open1.version) { throw 'P7 V27 错误版本确认不应修改告警' }
$p7AckNote = 'P7 验收：已核对持续高温读数并现场检查，继续观察'
$p7Ack = Assert-Status 200 "/staff/alerts/$($p7Open1.id)/ack" Post $staff @{ version = [long]$p7Open1.version; note = $p7AckNote }
if ($p7Ack.id -ne $p7Open1.id -or $p7Ack.acknowledged -ne $true -or $p7Ack.ackNote -ne $p7AckNote) { throw "P7 V27 确认处理响应异常：$($p7Ack | ConvertTo-Json -Compress)" }
if (!$p7Ack.acknowledgedBy -or !$p7Ack.acknowledgedByName -or !$p7Ack.acknowledgedAt) { throw 'P7 V27 确认处理缺少确认人/确认时间' }
if ([long]$p7Ack.version -ne ([long]$p7Open1.version + 1)) { throw "P7 V27 确认后 version 应递增 1，实际 $($p7Ack.version)" }
if ($p7Ack.state -ne 'OPEN' -or $p7Ack.closedAt -or (P7UtcMs $p7Ack.openedAt) -ne (P7UtcMs $p7Open1.openedAt)) { throw 'P7 V27 确认处理不应关闭或改写告警开启信息' }
$p7DbAck = P7Scalar "SELECT CONCAT(state,'|',(acknowledged_by IS NOT NULL),'|',(acknowledged_at IS NOT NULL),'|',COALESCE(CHAR_LENGTH(ack_note),0)) FROM petnest_demo.pn_alert_event WHERE id=$($p7Open1.id)"
if ($p7DbAck -ne "OPEN|1|1|$($p7AckNote.Length)") { throw "P7 V27 确认处理未落库（state|确认人|时间|备注字数）：$p7DbAck" }
$p7AckAgain = Assert-Status 409 "/staff/alerts/$($p7Open1.id)/ack" Post $staff @{ version = [long]$p7Ack.version; note = 'P7 重复确认' }
if ($p7AckAgain.code -ne 'ALREADY_ACKNOWLEDGED') { throw "P7 V27 重复确认应返回 409 ALREADY_ACKNOWLEDGED，实际 $($p7AckAgain.code)" }
$p7AckStale = Assert-Status 409 "/staff/alerts/$($p7Open1.id)/ack" Post $staff @{ version = [long]$p7Open1.version; note = 'P7 旧版本再确认' }
if ($p7AckStale.code -ne 'VERSION_CONFLICT') { throw "P7 V27 旧版本再确认应返回 409 VERSION_CONFLICT，实际 $($p7AckStale.code)" }
$p7AckAfter = @(P7RuleAlerts $p7DevBId 'temperature-high' | Where-Object { $_.id -eq $p7Open1.id })[0]
if ($p7AckAfter.acknowledged -ne $true -or $p7AckAfter.ackNote -ne $p7AckNote -or [long]$p7AckAfter.version -ne [long]$p7Ack.version) { throw 'P7 V27 重复确认后处理记录被改写' }
$p7OpenAck = Assert-Status 200 "/staff/alerts?state=OPEN&deviceId=$p7DevBId&page=1&size=50" Get $staff
$p7OpenAckRow = @($p7OpenAck.items | Where-Object { $_.id -eq $p7Open1.id })
if ($p7OpenAckRow.Count -ne 1 -or $p7OpenAckRow[0].acknowledged -ne $true -or $p7OpenAckRow[0].ackNote -ne $p7AckNote -or !$p7OpenAckRow[0].acknowledgedByName) { throw 'P7 V27 告警列表未显示确认处理记录' }
Write-Output 'PASS: P7 V27 高温场景连续超阈值开启唯一 OPEN 告警（source=SIMULATED、openedValue/阈值合理），确认处理（错误版本/重复确认 409）与确认记录可见'

# 恢复：recover 持续上报 24.0°C，最新值 <= 阈值后关闭，closeReason=RECOVERED。
$null = P7SetScenario 'recover' $p7DevBId
Wait-Until 'P7 V27 recover 关闭告警' {
    @(P7RuleAlerts $p7DevBId 'temperature-high' | Where-Object { $_.id -eq $p7Open1.id -and $_.state -eq 'CLOSED' }).Count -eq 1
} 25
$p7Closed = @(P7RuleAlerts $p7DevBId 'temperature-high' | Where-Object { $_.id -eq $p7Open1.id })[0]
if ($p7Closed.state -ne 'CLOSED' -or $p7Closed.closeReason -ne 'RECOVERED' -or !$p7Closed.closedAt) { throw "P7 V27 恢复关闭字段异常：$($p7Closed | ConvertTo-Json -Compress)" }
if ((P7UtcMs $p7Closed.closedAt) -lt (P7UtcMs $p7Closed.openedAt)) { throw 'P7 V27 closedAt 早于 openedAt' }
if ($p7Closed.acknowledged -ne $true -or $p7Closed.ackNote -ne $p7AckNote -or !$p7Closed.acknowledgedAt -or [long]$p7Closed.version -le [long]$p7Ack.version) { throw 'P7 V27 恢复关闭后确认记录未保留或版本未递增' }
$p7DbClosed = P7Scalar "SELECT CONCAT(state,'|',COALESCE(close_reason,''),'|',(closed_at IS NOT NULL)) FROM petnest_demo.pn_alert_event WHERE id=$($p7Open1.id)"
if ($p7DbClosed -ne 'CLOSED|RECOVERED|1') { throw "P7 V27 恢复关闭未按 RECOVERED 落库：$p7DbClosed" }
Wait-Until 'P7 V27 恢复后设备在线且读数正常' {
    $d = P7FindDevice 'p7-v27-sim'
    $d.status -eq 'ONLINE' -and $null -ne $d.latest.temperature -and [double]$d.latest.temperature.value -le 28.0 -and $d.scenario -eq 'recover'
} 15
$p7ClosedMs = P7UtcMs $p7Closed.closedAt

# 冷却期内再次切回 highTemperature：在 closedAt+3.8s 之前轮询，不能出现新告警。
$p7EarlyLimit = $p7ClosedMs + 3800
$null = P7SetScenario 'highTemperature' $p7DevBId
while ([DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds() -lt $p7EarlyLimit) {
    $p7Early = @(P7RuleAlerts $p7DevBId 'temperature-high' | Where-Object { $_.id -ne $p7Open1.id })
    if ($p7Early.Count -gt 0) { throw "P7 V27 冷却期内提前出现新告警：id=$($p7Early[0].id), openedAt=$($p7Early[0].openedAt), closedAt=$($p7Closed.closedAt)" }
    Start-Sleep -Milliseconds 200
}
# 冷却结束后应重新开启（同规则/设备再次 OPEN，新记录）。
Wait-Until 'P7 V27 冷却后重新开启告警' {
    @(P7RuleAlerts $p7DevBId 'temperature-high' | Where-Object { $_.id -ne $p7Open1.id -and $_.state -eq 'OPEN' }).Count -ge 1
} 25
$p7Reopened = @(P7RuleAlerts $p7DevBId 'temperature-high' | Where-Object { $_.id -ne $p7Open1.id -and $_.state -eq 'OPEN' })
if ($p7Reopened.Count -ne 1) { throw "P7 V27 冷却后重新开启应恰有 1 条新 OPEN，实际 $($p7Reopened.Count) 条" }
$p7Open2 = $p7Reopened[0]
$p7Delta = (P7UtcMs $p7Open2.openedAt) - $p7ClosedMs
if ($p7Delta -lt 4800) { throw "P7 V27 冷却未生效：closedAt=$($p7Closed.closedAt), 新 openedAt=$($p7Open2.openedAt), 间隔 ${p7Delta}ms（应 ≥ 约 5000ms）" }
if ($p7Open2.state -ne 'OPEN' -or $p7Open2.source -ne 'SIMULATED' -or $p7Open2.ruleCode -ne 'temperature-high' -or [double]$p7Open2.openedValue -le 28.0 -or $p7Open2.closedAt -or $p7Open2.closeReason -or $p7Open2.acknowledged -ne $false) { throw "P7 V27 冷却后新 OPEN 告警字段异常：$($p7Open2 | ConvertTo-Json -Compress)" }
$p7AllAfterReopen = @(P7RuleAlerts $p7DevBId 'temperature-high')
if ($p7AllAfterReopen.Count -ne 2) { throw "P7 V27 冷却重开后告警应共 2 条（1 CLOSED + 1 OPEN），实际 $($p7AllAfterReopen.Count) 条" }
$p7OldAfterReopen = @($p7AllAfterReopen | Where-Object { $_.id -eq $p7Open1.id })[0]
if ($p7OldAfterReopen.state -ne 'CLOSED' -or $p7OldAfterReopen.closeReason -ne 'RECOVERED') { throw 'P7 V27 重开后旧告警状态被改写' }
# 新 OPEN 后持续上报仍不得产生第三条。
$p7HbAfterReopen = P7Heartbeat 'alert'
$p7TelAfterReopen = P7Count $p7RowsDevB
Wait-Until 'P7 V27 冷却重开后持续评估' { (P7Count $p7RowsDevB) -ge ($p7TelAfterReopen + 1) -and (P7Heartbeat 'alert') -ge ($p7HbAfterReopen + 1200) } 15
if (@(P7RuleAlerts $p7DevBId 'temperature-high').Count -ne 2) { throw 'P7 V27 冷却重开后持续高温期间出现重复告警' }
Write-Output "PASS: P7 V27 恢复关闭 closeReason=RECOVERED、冷却期（5s）内不重开、冷却后重新 OPEN（间隔 ${p7Delta}ms），旧确认记录保留且无重复告警"

# 重启：模拟器场景/遥测、OPEN 告警与调度心跳需延续（同一 JAR，同一 MySQL/Redis）。
$p7HbAlertBefore = P7Heartbeat 'alert'
$p7HbSimBefore = P7Heartbeat 'simulator'
$p7DevBBeforeRestart = P7FindDevice 'p7-v27-sim'
$p7LastBefore = $p7DevBBeforeRestart.lastReportAt
$p7TelBeforeRestart = P7Count $p7RowsDevB
if (!$p7LastBefore) { throw 'P7 V27 重启前设备无 lastReportAt' }
Stop-Process -Id $app.Id
$app.WaitForExit()
$app = Start-App 'p7-restart'
Wait-Until 'P7 V27 重启后模拟/告警调度心跳刷新' {
    (P7Heartbeat 'alert') -gt $p7HbAlertBefore -and (P7Heartbeat 'simulator') -gt $p7HbSimBefore
} 25
Wait-Until 'P7 V27 重启后模拟上报、场景与 OPEN 告警延续' {
    $d = P7FindDevice 'p7-v27-sim'
    (P7Count $p7RowsDevB) -gt $p7TelBeforeRestart -and
    $d.lastReportAt -and (P7UtcMs $d.lastReportAt) -gt (P7UtcMs $p7LastBefore) -and
    $d.status -eq 'ONLINE' -and $d.scenario -eq 'highTemperature' -and
    @(P7RuleAlerts $p7DevBId 'temperature-high' | Where-Object { $_.id -eq $p7Open2.id -and $_.state -eq 'OPEN' }).Count -eq 1
} 25
$p7HbNow = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
$p7HbAlertFresh = P7Heartbeat 'alert'
$p7HbSimFresh = P7Heartbeat 'simulator'
if (($p7HbNow - $p7HbAlertFresh) -gt 15000 -or ($p7HbNow - $p7HbSimFresh) -gt 15000) { throw "P7 V27 重启后调度心跳不新鲜：now=$p7HbNow alert=$p7HbAlertFresh simulator=$p7HbSimFresh" }
$null = Assert-Status 200 '/auth/me' Get $staff
# 再等一轮上报与评估，确认重启后 OPEN 告警不重复。
$p7HbAfterRestart = P7Heartbeat 'alert'
$p7TelAfterRestart = P7Count $p7RowsDevB
Wait-Until 'P7 V27 重启后持续上报与评估' {
    (P7Count $p7RowsDevB) -ge ($p7TelAfterRestart + 1) -and (P7Heartbeat 'alert') -ge ($p7HbAfterRestart + 1200)
} 15
$p7RowsAfterRestart = @(P7RuleAlerts $p7DevBId 'temperature-high')
if ($p7RowsAfterRestart.Count -ne 2) { throw "P7 V27 重启后告警数应仍为 2，实际 $($p7RowsAfterRestart.Count) 条" }
$p7OpenAfterRestart = @($p7RowsAfterRestart | Where-Object { $_.state -eq 'OPEN' })
if ($p7OpenAfterRestart.Count -ne 1 -or $p7OpenAfterRestart[0].id -ne $p7Open2.id -or $p7OpenAfterRestart[0].acknowledged -ne $false) { throw 'P7 V27 重启后 OPEN 告警异常或重复' }
$p7DevBAfterRestart = P7FindDevice 'p7-v27-sim'
if ($p7DevBAfterRestart.scenario -ne 'highTemperature' -or $p7DevBAfterRestart.status -ne 'ONLINE') { throw 'P7 V27 重启后场景未持久化或设备不在线' }
if ($null -eq $p7DevBAfterRestart.latest.temperature -or [double]$p7DevBAfterRestart.latest.temperature.value -le 28.0) { throw 'P7 V27 重启后设备最新温度异常' }
$p7TelRowsAfterRestart = P7Count $p7RowsDevB
Write-Output "PASS: P7 V27 应用重启后场景 highTemperature 延续、遥测行数由 $p7TelBeforeRestart 增至 $p7TelRowsAfterRestart、OPEN 告警保留且无重复、告警/模拟器心跳持续刷新"

# 离线 vs 恢复：OPEN 状态下停止上报 → 设备 OFFLINE，但告警不得被自动关闭。
$null = P7SetScenario 'stopReporting' $p7DevBId
Wait-Until 'P7 V27 停止上报后设备 OFFLINE' {
    $d = P7FindDevice 'p7-v27-sim'
    $d.status -eq 'OFFLINE' -and $d.scenario -eq 'stopReporting'
} 25
$p7OfflineDev = P7FindDevice 'p7-v27-sim'
$p7OfflineCount = P7Count $p7RowsDevB
$p7OfflineLastReport = $p7OfflineDev.lastReportAt
$p7HbOffline = P7Heartbeat 'alert'
Wait-Until 'P7 V27 离线期间告警调度仍推进' { (P7Heartbeat 'alert') -ge ($p7HbOffline + 1500) } 10
$p7OfflineDev2 = P7FindDevice 'p7-v27-sim'
if ($p7OfflineDev2.status -ne 'OFFLINE') { throw 'P7 V27 离线期间设备状态应保持 OFFLINE' }
$p7OfflineRows = @(P7RuleAlerts $p7DevBId 'temperature-high')
if ($p7OfflineRows.Count -ne 2) { throw "P7 V27 设备离线不应新增告警，实际共 $($p7OfflineRows.Count) 条" }
$p7OfflineOpen = @($p7OfflineRows | Where-Object { $_.id -eq $p7Open2.id })[0]
if ($p7OfflineOpen.state -ne 'OPEN' -or $p7OfflineOpen.closedAt -or $p7OfflineOpen.closeReason) { throw "P7 V27 设备离线后 OPEN 告警被自动改写：state=$($p7OfflineOpen.state), closedAt=$($p7OfflineOpen.closedAt), closeReason=$($p7OfflineOpen.closeReason)" }
if ((P7Count $p7RowsDevB) -ne $p7OfflineCount) { throw "P7 V27 设备已 OFFLINE 但遥测仍在增长：$p7OfflineCount -> $(P7Count $p7RowsDevB)" }
if ((P7UtcMs $p7OfflineDev2.lastReportAt) -ne (P7UtcMs $p7OfflineLastReport)) { throw 'P7 V27 设备 OFFLINE 后 lastReportAt 仍在变化' }
Write-Output 'PASS: P7 V27 设备停止上报转为 OFFLINE 时 OPEN 告警保持开启（离线不自动关闭），离线期间无新遥测、无新告警'

# 离线后切回 recover：新正常读数应关闭 OPEN 告警（与离线区分），设备重新 ONLINE。
$null = P7SetScenario 'recover' $p7DevBId
Wait-Until 'P7 V27 离线后 recover 关闭告警' {
    @(P7RuleAlerts $p7DevBId 'temperature-high' | Where-Object { $_.id -eq $p7Open2.id -and $_.state -eq 'CLOSED' }).Count -eq 1
} 25
$p7Closed2 = @(P7RuleAlerts $p7DevBId 'temperature-high' | Where-Object { $_.id -eq $p7Open2.id })[0]
if ($p7Closed2.state -ne 'CLOSED' -or $p7Closed2.closeReason -ne 'RECOVERED' -or !$p7Closed2.closedAt -or $p7Closed2.acknowledged -ne $false) { throw "P7 V27 离线后恢复关闭字段异常：$($p7Closed2 | ConvertTo-Json -Compress)" }
Wait-Until 'P7 V27 恢复后设备重新 ONLINE 且温度正常' {
    $d = P7FindDevice 'p7-v27-sim'
    $d.status -eq 'ONLINE' -and $d.scenario -eq 'recover' -and $null -ne $d.latest.temperature -and [double]$d.latest.temperature.value -le 28.0
} 20
$p7AfterRecoverRows = @(P7RuleAlerts $p7DevBId 'temperature-high')
if ($p7AfterRecoverRows.Count -ne 2) { throw "P7 V27 离线恢复后告警数应仍为 2，实际 $($p7AfterRecoverRows.Count) 条" }

# 再次 stopReporting：设备 OFFLINE，已恢复关闭的告警保持 CLOSED/RECOVERED，不因离线或冷却产生新告警。
$null = P7SetScenario 'stopReporting' $p7DevBId
Wait-Until 'P7 V27 再次停止上报后 OFFLINE' {
    $d = P7FindDevice 'p7-v27-sim'
    $d.status -eq 'OFFLINE' -and $d.scenario -eq 'stopReporting'
} 25
$p7FinalCount = P7Count $p7RowsDevB
$p7FinalHb = P7Heartbeat 'alert'
Wait-Until 'P7 V27 最终离线状态稳定' { (P7Heartbeat 'alert') -ge ($p7FinalHb + 1500) } 10
$p7FinalRows = @(P7RuleAlerts $p7DevBId 'temperature-high')
if ($p7FinalRows.Count -ne 2) { throw "P7 V27 最终离线后出现额外告警，实际 $($p7FinalRows.Count) 条：$($p7FinalRows | ForEach-Object { "$($_.id):$($_.state):$($_.closeReason)" } -join '; ')" }
$p7FinalClosed = @($p7FinalRows | Where-Object { $_.id -eq $p7Open2.id })[0]
if ($p7FinalClosed.state -ne 'CLOSED' -or $p7FinalClosed.closeReason -ne 'RECOVERED' -or !$p7FinalClosed.closedAt) { throw 'P7 V27 最终离线状态改写了已恢复告警' }
if ((P7Count $p7RowsDevB) -ne $p7FinalCount) { throw 'P7 V27 最终停止上报后仍有新遥测' }
if (@($p7FinalRows | Where-Object { $_.state -eq 'OPEN' }).Count -ne 0) { throw 'P7 V27 最终离线状态仍存在 OPEN 告警' }
Write-Output 'PASS: P7 V27 离线后恢复读数关闭告警（RECOVERED）并重新上线，再停止上报转 OFFLINE 且无新告警，恢复与离线可区分'

# ---------- V28：同一房位两单首尾交接的订单环境隔离 ----------
$p7PetA = (Assert-Status 201 '/owner/pets' Post $owner @{ name = 'P7-A'; species = 'DOG' } @{ 'Idempotency-Key' = 'p7-v28-pet-a' }).id
$p7PetB = (Assert-Status 201 '/owner/pets' Post $owner @{ name = 'P7-B'; species = 'DOG' } @{ 'Idempotency-Key' = 'p7-v28-pet-b' }).id
$p7PetC = (Assert-Status 201 '/owner/pets' Post $p7OtherOwner @{ name = 'P7-C'; species = 'DOG' } @{ 'Idempotency-Key' = 'p7-v28-pet-c' }).id

$p7DevC = Assert-Status 201 '/staff/devices' Post $staff @{ externalId = 'p7-v28-dev'; name = 'P7 V28 房位环境设备'; source = 'SIMULATED' }
$p7DevCId = [string]$p7DevC.id
$null = P7SetScenario 'stopReporting' $p7DevCId
$p7BindC = Assert-Status 201 "/staff/devices/$p7DevCId/bindings" Post $staff @{ targetType = 'SLOT'; targetId = $p7SlotC; validFrom = (P7Iso ([DateTimeOffset]::UtcNow.AddMinutes(-30))); validTo = $null; note = 'P7 V28 房位绑定' }
if ($p7BindC.targetType -ne 'SLOT' -or $p7BindC.targetId -ne $p7SlotC -or $p7BindC.targetCode -ne 'P7-SLOT-C') { throw "P7 V28 设备绑定响应异常：$($p7BindC | ConvertTo-Json -Compress)" }

$p7Day = [TimeZoneInfo]::ConvertTimeBySystemTimeZoneId([DateTime]::UtcNow, 'China Standard Time').ToString('yyyy-MM-dd')
$p7NextDay = ([DateTime]::ParseExact($p7Day, 'yyyy-MM-dd', [Globalization.CultureInfo]::InvariantCulture)).AddDays(1).ToString('yyyy-MM-dd')
$p7From = "${p7Day}T00:00:00+08:00"
$p7To = "${p7NextDay}T00:00:00+08:00"
$p7RowsDevC = "SELECT COUNT(*) FROM petnest_demo.pn_telemetry WHERE device_id=$p7DevCId"

# 第一单：预约但未入住 → NOT_IN_STAY（即使随后有入住前样本也不属于该单）。
$p7Order1 = Assert-Status 201 '/owner/orders' Post $owner @{ petId = $p7PetA; slotId = $p7SlotC; arrival = $p7Day; departure = $p7NextDay } @{ 'Idempotency-Key' = 'p7-v28-order-1' }
$p7Order1Id = [string]$p7Order1.id
if ($p7Order1.status -ne 'RESERVED' -or $p7Order1.checkInAt) { throw 'P7 V28 第一单创建状态异常' }
$p7NotYet = P7Env $owner 'owner' $p7Order1Id 'temperature' $p7From $p7To
if ($p7NotYet.status -ne 'NOT_IN_STAY' -or $p7NotYet.orderId -ne $p7Order1Id -or $p7NotYet.metric -ne 'temperature' -or $p7NotYet.unit -ne 'C') { throw "P7 V28 未入住环境状态异常：$($p7NotYet | ConvertTo-Json -Compress)" }
if ($null -ne $p7NotYet.stayFrom -or $null -ne $p7NotYet.stayTo) { throw 'P7 V28 未入住时 stayFrom/stayTo 应为 null' }
if (@($p7NotYet.points).Count -ne 0 -or @($p7NotYet.sources).Count -ne 0 -or $p7NotYet.truncated -ne $false) { throw 'P7 V28 未入住时不应返回点/来源或截断' }
P7AssertWindowEcho $p7NotYet 'P7 V28 未入住' $p7From $p7To

# 入住前样本（18.5）：不应进入第一单或第二单。
$p7PreAt = P7Iso ([DateTimeOffset]::UtcNow)
$p7R = P7Inject 'p7-v28-dev' 'p7-v28-pre' 'temperature' 18.5 $p7PreAt 'C'
if ($p7R.accepted -ne $true -or $p7R.duplicate -ne $false) { throw 'P7 V28 入住前样本注入失败' }

# 第一单入住。
P7NextSecond
$p7In1 = Assert-Status 200 "/staff/orders/$p7Order1Id/check-in" Post $staff @{ version = 0 } @{ 'Idempotency-Key' = 'p7-v28-in-1' }
if ($p7In1.status -ne 'CHECKED_IN' -or !$p7In1.checkInAt) { throw "P7 V28 第一单入住响应异常：$($p7In1 | ConvertTo-Json -Compress)" }
$p7CheckIn1 = $p7In1.checkInAt
if ((P7UtcMs $p7PreAt) -ge (P7UtcMs $p7CheckIn1)) { throw "P7 V28 时间对齐失败：入住前样本未早于 checkInAt（pre=$p7PreAt, checkIn=$p7CheckIn1）" }

# 入住后、在住样本前：窗口与在住区间相交但无样本 → NO_DATA（入住前样本被排除）。
$p7NoDataInStay = P7Env $owner 'owner' $p7Order1Id 'temperature' $p7From $p7To
P7AssertEnvNoData $p7NoDataInStay 'P7 V28 第一单在住无数据' $p7Order1Id 'temperature' 'C' $p7CheckIn1 '' $p7From $p7To
if (!$p7NoDataInStay.stayTo -or (P7UtcMs $p7NoDataInStay.stayTo) -le (P7UtcMs $p7CheckIn1)) { throw 'P7 V28 在住订单 stayTo 应为 now 且晚于 stayFrom' }

# 第一单在住样本：21.5、22.5。
P7NextSecond
$p7Stay1At = P7Iso ([DateTimeOffset]::UtcNow)
$p7R = P7Inject 'p7-v28-dev' 'p7-v28-stay1-a' 'temperature' 21.5 $p7Stay1At 'C'
if ($p7R.accepted -ne $true -or $p7R.duplicate -ne $false) { throw 'P7 V28 第一单样本 a 注入失败' }
$p7R = P7Inject 'p7-v28-dev' 'p7-v28-stay1-b' 'temperature' 22.5 $p7Stay1At 'C'
if ($p7R.accepted -ne $true -or $p7R.duplicate -ne $false) { throw 'P7 V28 第一单样本 b 注入失败' }

# 第一单离店。
P7NextSecond
$p7Out1 = Assert-Status 200 "/staff/orders/$p7Order1Id/check-out" Post $staff @{ version = [long]$p7In1.version } @{ 'Idempotency-Key' = 'p7-v28-out-1' }
if ($p7Out1.status -ne 'CHECKED_OUT' -or !$p7Out1.checkOutAt) { throw "P7 V28 第一单离店响应异常：$($p7Out1 | ConvertTo-Json -Compress)" }
$p7CheckOut1 = $p7Out1.checkOutAt
if ((P7UtcMs $p7CheckIn1) -ge (P7UtcMs $p7CheckOut1)) { throw 'P7 V28 第一单离店时间不晚于入住时间' }
if ((P7UtcMs $p7Stay1At) -lt (P7UtcMs $p7CheckIn1) -or (P7UtcMs $p7Stay1At) -ge (P7UtcMs $p7CheckOut1)) { throw "P7 V28 时间对齐失败：第一单样本不在 [checkIn1,checkOut1) 内（sample=$p7Stay1At, in=$p7CheckIn1, out=$p7CheckOut1）" }

# 查询第一单全天窗口：只包含 21.5、22.5；入住前/空档/下一单的样本均不得出现。
$p7Env1 = P7Env $owner 'owner' $p7Order1Id 'temperature' $p7From $p7To
$p7Pts1 = P7AssertEnvOk $p7Env1 'P7 V28 第一单温度' $p7Order1Id 'temperature' 'C' @(21.5, 22.5) $p7CheckIn1 $p7CheckOut1 $p7From $p7To
foreach ($pt in $p7Pts1) {
    $ms = P7UtcMs $pt.sampleAt
    if ($ms -lt (P7UtcMs $p7CheckIn1) -or $ms -ge (P7UtcMs $p7CheckOut1)) { throw "P7 V28 第一单出现区间外样本：$($pt.sampleAt)" }
}
if (@($p7Pts1 | Where-Object { $_.deviceName -ne 'P7 V28 房位环境设备' }).Count -ne 0) { throw 'P7 V28 第一单来源设备名称异常' }
# 第一单没有湿度上报：应 NO_DATA（缺失不是 0）。
$p7Env1H = P7Env $owner 'owner' $p7Order1Id 'humidity' $p7From $p7To
P7AssertEnvNoData $p7Env1H 'P7 V28 第一单湿度缺失' $p7Order1Id 'humidity' '%' $p7CheckIn1 $p7CheckOut1 $p7From $p7To

# 空档样本（离店后、入住前）：29.5（低于阈值单条，不触发告警）与 20.5。
P7NextSecond
$p7GapAt = P7Iso ([DateTimeOffset]::UtcNow)
$p7R = P7Inject 'p7-v28-dev' 'p7-v28-gap-a' 'temperature' 29.5 $p7GapAt 'C'
if ($p7R.accepted -ne $true -or $p7R.duplicate -ne $false) { throw 'P7 V28 空档样本 a 注入失败' }
$p7R = P7Inject 'p7-v28-dev' 'p7-v28-gap-b' 'temperature' 20.5 $p7GapAt 'C'
if ($p7R.accepted -ne $true -or $p7R.duplicate -ne $false) { throw 'P7 V28 空档样本 b 注入失败' }
if ((P7UtcMs $p7GapAt) -le (P7UtcMs $p7CheckOut1)) { throw "P7 V28 时间对齐失败：空档样本未晚于第一单离店（gap=$p7GapAt, out=$p7CheckOut1）" }

# 第二单（同一房位、同一主人另一只宠物）：先预约，再确认交接清洁，再入住。
P7NextSecond
$p7Order2 = Assert-Status 201 '/owner/orders' Post $owner @{ petId = $p7PetB; slotId = $p7SlotC; arrival = $p7Day; departure = $p7NextDay } @{ 'Idempotency-Key' = 'p7-v28-order-2' }
$p7Order2Id = [string]$p7Order2.id
if ($p7Order2.status -ne 'RESERVED' -or $p7Order2.checkInAt) { throw 'P7 V28 第二单创建状态异常' }
$p7Cal = Assert-Status 200 "/staff/calendar?from=$p7Day&to=$p7NextDay" Get $staff
$p7SlotState = @($p7Cal | Where-Object { $_.slotId -eq $p7SlotC })[0]
if (!$p7SlotState -or $p7SlotState.liveState -ne 'CLEANING' -or $p7SlotState.cleaningOrderId -ne $p7Order1Id) { throw "P7 V28 交接清洁状态异常：$($p7SlotState | ConvertTo-Json -Compress)" }
$null = Assert-Status 200 "/staff/slots/$p7SlotC/confirm-cleaning" Post $staff @{ version = [long]$p7SlotState.version; previousOrderId = $p7Order1Id; note = 'P7 V28 交接清洁' } @{ 'Idempotency-Key' = 'p7-v28-clean-1' }
P7NextSecond
$p7In2 = Assert-Status 200 "/staff/orders/$p7Order2Id/check-in" Post $staff @{ version = [long]$p7Order2.version } @{ 'Idempotency-Key' = 'p7-v28-in-2' }
if ($p7In2.status -ne 'CHECKED_IN' -or !$p7In2.checkInAt) { throw "P7 V28 第二单入住响应异常：$($p7In2 | ConvertTo-Json -Compress)" }
$p7CheckIn2 = $p7In2.checkInAt
if ((P7UtcMs $p7CheckIn2) -le (P7UtcMs $p7CheckOut1)) { throw 'P7 V28 第二单入住时间未晚于第一单离店' }
if ((P7UtcMs $p7GapAt) -ge (P7UtcMs $p7CheckIn2)) { throw "P7 V28 时间对齐失败：空档样本未早于第二单入住（gap=$p7GapAt, checkIn2=$p7CheckIn2）" }

# 第二单在住样本：23.5、24.5；湿度真实 0（两条，分别用 % 与 %RH 单位）。
P7NextSecond
$p7Stay2At = P7Iso ([DateTimeOffset]::UtcNow)
$p7R = P7Inject 'p7-v28-dev' 'p7-v28-stay2-a' 'temperature' 23.5 $p7Stay2At 'C'
if ($p7R.accepted -ne $true -or $p7R.duplicate -ne $false) { throw 'P7 V28 第二单样本 a 注入失败' }
$p7R = P7Inject 'p7-v28-dev' 'p7-v28-stay2-b' 'temperature' 24.5 $p7Stay2At 'C'
if ($p7R.accepted -ne $true -or $p7R.duplicate -ne $false) { throw 'P7 V28 第二单样本 b 注入失败' }
$p7R = P7Inject 'p7-v28-dev' 'p7-v28-hum-a' 'humidity' 0 $p7Stay2At '%'
if ($p7R.accepted -ne $true -or $p7R.duplicate -ne $false) { throw 'P7 V28 第二单湿度 0 样本 a 注入失败' }
$p7R = P7Inject 'p7-v28-dev' 'p7-v28-hum-b' 'humidity' 0 $p7Stay2At '%RH'
if ($p7R.accepted -ne $true -or $p7R.duplicate -ne $false) { throw 'P7 V28 第二单湿度 0 样本 b 注入失败' }
# sample_at 是秒级 TIMESTAMP，MySQL 会对毫秒四舍五入；等到下一个整秒后再查询，
# 保证刚注入的样本已确定落在 stayTo(now) 之前（否则 .5s 之后的样本可能被进位到“未来”那一秒）。
P7NextSecond

# 第二单温度：只含 23.5、24.5（空档 29.5/20.5、第一单、入住前 18.5 均排除）。
$p7Env2 = P7Env $owner 'owner' $p7Order2Id 'temperature' $p7From $p7To
$p7Pts2 = P7AssertEnvOk $p7Env2 'P7 V28 第二单温度' $p7Order2Id 'temperature' 'C' @(23.5, 24.5) $p7CheckIn2 '' $p7From $p7To
if (!$p7Env2.stayTo -or (P7UtcMs $p7Env2.stayTo) -lt (P7UtcMs $p7Stay2At)) { throw "P7 V28 第二单 stayTo 应覆盖最新样本：stayTo=$($p7Env2.stayTo), sample=$p7Stay2At" }
foreach ($pt in $p7Pts2) {
    $ms = P7UtcMs $pt.sampleAt
    if ($ms -lt (P7UtcMs $p7CheckIn2) -or $ms -ge (P7UtcMs $p7Env2.stayTo)) { throw "P7 V28 第二单出现区间外样本：$($pt.sampleAt)" }
}
# 第二单湿度：真实 0 必须返回为 0（不是缺失/被丢弃）。
$p7Env2H = P7Env $owner 'owner' $p7Order2Id 'humidity' $p7From $p7To
$p7Pts2H = P7AssertEnvOk $p7Env2H 'P7 V28 第二单湿度（真实 0）' $p7Order2Id 'humidity' '%' @(0, 0) $p7CheckIn2 '' $p7From $p7To
foreach ($pt in $p7Pts2H) {
    if ($null -eq $pt.value -or [double]$pt.value -ne 0 -or $pt.unit -ne '%') { throw "P7 V28 第二单湿度 0 值异常：$($pt | ConvertTo-Json -Compress)" }
}
# 第一单湿度仍为 NO_DATA（第二单的 0 不会串入第一单）。
P7AssertEnvNoData (P7Env $owner 'owner' $p7Order1Id 'humidity' $p7From $p7To) 'P7 V28 第一单湿度再次校验' $p7Order1Id 'humidity' '%' $p7CheckIn1 $p7CheckOut1 $p7From $p7To
if ((P7Count $p7RowsDevC) -ne 9) { throw "P7 V28 设备 C 遥测行数应为 9（1 入住前 + 2 第一单 + 2 空档 + 2 第二单温度 + 2 第二单湿度），实际 $(P7Count $p7RowsDevC) 行" }

# 权限与越权：跨主人 404；员工路径需 staff:order:manage；主人/员工路径互不越权。
$p7Path1 = P7EnvPath 'owner' $p7Order1Id 'temperature' $p7From $p7To
$p7Path2 = P7EnvPath 'owner' $p7Order2Id 'temperature' $p7From $p7To
if ((P7EnvPath 'staff' $p7Order1Id 'temperature' $p7From $p7To) -notmatch '^/staff/orders/') { throw 'P7 测试辅助路径拼接异常' }
$null = Assert-Status 404 $p7Path1 Get $p7OtherOwner
$null = Assert-Status 404 $p7Path2 Get $p7OtherOwner
$null = Assert-Status 403 $p7Path1 Get $staff
$null = Assert-Status 403 (P7EnvPath 'staff' $p7Order1Id 'temperature' $p7From $p7To) Get $p7Denied
$null = Assert-Status 401 $p7Path1 Get ''
$p7StaffEnv = Assert-Status 200 (P7EnvPath 'staff' $p7Order1Id 'temperature' $p7From $p7To) Get $staff
P7AssertEnvOk $p7StaffEnv 'P7 V28 员工读取第一单温度' $p7Order1Id 'temperature' 'C' @(21.5, 22.5) $p7CheckIn1 $p7CheckOut1 $p7From $p7To | Out-Null
$p7BadMetric = Assert-Status 422 (P7EnvPath 'owner' $p7Order1Id 'pressure' $p7From $p7To) Get $owner
if ($p7BadMetric.code -ne 'INVALID_REQUEST') { throw "P7 V28 非法指标应返回 422 INVALID_REQUEST，实际 $($p7BadMetric | ConvertTo-Json -Compress)" }
$p7BadRange = Assert-Status 422 (P7EnvPath 'owner' $p7Order1Id 'temperature' '2026-01-01T00:00:00+08:00' '2026-01-09T00:00:00+08:00') Get $owner
if ($p7BadRange.code -ne 'INVALID_DATE_RANGE') { throw "P7 V28 超过 7 天窗口应返回 422 INVALID_DATE_RANGE，实际 $($p7BadRange | ConvertTo-Json -Compress)" }
$p7Reverse = Assert-Status 422 (P7EnvPath 'owner' $p7Order1Id 'temperature' $p7To $p7From) Get $owner
if ($p7Reverse.code -ne 'INVALID_DATE_RANGE') { throw "P7 V28 from>=to 应返回 422 INVALID_DATE_RANGE，实际 $($p7Reverse | ConvertTo-Json -Compress)" }

# 房间级绑定：同房间其他在住订单覆盖的时段应排除房间设备的读数（避免主人之间串用）。
$p7DevD = Assert-Status 201 '/staff/devices' Post $staff @{ externalId = 'p7-v28-room-dev'; name = 'P7 V28 房间环境设备'; source = 'SIMULATED' }
$p7DevDId = [string]$p7DevD.id
$null = P7SetScenario 'stopReporting' $p7DevDId
$p7BindD = Assert-Status 201 "/staff/devices/$p7DevDId/bindings" Post $staff @{ targetType = 'ROOM'; targetId = $p7Room; validFrom = (P7Iso ([DateTimeOffset]::UtcNow.AddMinutes(-30))); validTo = $null; note = 'P7 V28 房间级绑定' }
if ($p7BindD.targetType -ne 'ROOM' -or $p7BindD.targetId -ne $p7Room -or $p7BindD.targetCode -ne 'P7-ROOM' -or $p7BindD.roomName -ne 'P7 验收房间') { throw "P7 V28 房间级绑定响应异常：$($p7BindD | ConvertTo-Json -Compress)" }
$p7RowsDevD = "SELECT COUNT(*) FROM petnest_demo.pn_telemetry WHERE device_id=$p7DevDId"

# 只有第二单在住时，房间设备读数应归属第二单。
$p7RoomAt = P7Iso ([DateTimeOffset]::UtcNow)
$p7R = P7Inject 'p7-v28-room-dev' 'p7-v28-room-1' 'temperature' 27.5 $p7RoomAt 'C'
if ($p7R.accepted -ne $true -or $p7R.duplicate -ne $false) { throw 'P7 V28 房间设备样本 1 注入失败' }
P7NextSecond
$p7Env2Room = P7Env $owner 'owner' $p7Order2Id 'temperature' $p7From $p7To
$p7Pts2Room = P7AssertEnvOk $p7Env2Room 'P7 V28 第二单含房间设备' $p7Order2Id 'temperature' 'C' @(23.5, 24.5, 27.5) $p7CheckIn2 '' $p7From $p7To
$p7RoomPoint = @($p7Pts2Room | Where-Object { [Math]::Abs([double]$_.value - 27.5) -lt 0.001 })[0]
if ($p7RoomPoint.deviceName -ne 'P7 V28 房间环境设备') { throw 'P7 V28 房间绑定读数未按设备名称返回' }
# 湿度不受房间设备影响（其未上报湿度），仍为两条 0。
$p7Env2HRoom = P7Env $owner 'owner' $p7Order2Id 'humidity' $p7From $p7To
P7AssertEnvOk $p7Env2HRoom 'P7 V28 第二单湿度含房间设备后' $p7Order2Id 'humidity' '%' @(0, 0) $p7CheckIn2 '' $p7From $p7To | Out-Null

# 另一主人（user2）在自建房位 P7-SLOT-A 入住，和第二单同房间同时段在住。
$p7PetC = [string]$p7PetC
$p7Order3 = Assert-Status 201 '/owner/orders' Post $p7OtherOwner @{ petId = $p7PetC; slotId = $p7SlotA; arrival = $p7Day; departure = $p7NextDay } @{ 'Idempotency-Key' = 'p7-v28-order-3' }
$p7Order3Id = [string]$p7Order3.id
if ($p7Order3.status -ne 'RESERVED') { throw 'P7 V28 第三单（另一主人）创建状态异常' }
P7NextSecond
$p7In3 = Assert-Status 200 "/staff/orders/$p7Order3Id/check-in" Post $staff @{ version = 0 } @{ 'Idempotency-Key' = 'p7-v28-in-3' }
if ($p7In3.status -ne 'CHECKED_IN' -or !$p7In3.checkInAt) { throw "P7 V28 第三单入住响应异常：$($p7In3 | ConvertTo-Json -Compress)" }
$p7CheckIn3 = $p7In3.checkInAt
if ((P7UtcMs $p7CheckIn3) -le (P7UtcMs $p7RoomAt)) { throw 'P7 V28 时间对齐失败：第三单入住应晚于房间设备样本 27.5' }
# 与第二单同时段在住的另一单存在时，房间设备的新读数 26.5 对两单都不归属。
P7NextSecond
$p7Room2At = P7Iso ([DateTimeOffset]::UtcNow)
$p7R = P7Inject 'p7-v28-room-dev' 'p7-v28-room-2' 'temperature' 26.5 $p7Room2At 'C'
if ($p7R.accepted -ne $true -or $p7R.duplicate -ne $false) { throw 'P7 V28 房间设备样本 2 注入失败' }
P7NextSecond
$p7Env2Shared = P7Env $owner 'owner' $p7Order2Id 'temperature' $p7From $p7To
P7AssertEnvOk $p7Env2Shared 'P7 V28 第二单（排除同房间其他在住时段）' $p7Order2Id 'temperature' 'C' @(23.5, 24.5, 27.5) $p7CheckIn2 '' $p7From $p7To | Out-Null
$p7Env3 = P7Env $p7OtherOwner 'owner' $p7Order3Id 'temperature' $p7From $p7To
if ($p7Env3.status -ne 'NO_DATA' -or @($p7Env3.points).Count -ne 0) { throw "P7 V28 同房间重叠在住时房间设备读数应被排除（第三单应 NO_DATA），实际 status=$($p7Env3.status), points=$(@($p7Env3.points).Count)" }
if (!$p7Env3.stayFrom -or (P7UtcMs $p7Env3.stayFrom) -ne (P7UtcMs $p7CheckIn3) -or !$p7Env3.stayTo) { throw 'P7 V28 第三单 stayFrom/stayTo 异常' }
$null = Assert-Status 404 (P7EnvPath 'owner' $p7Order3Id 'temperature' $p7From $p7To) Get $owner
P7AssertEnvNoData (P7Env $p7OtherOwner 'owner' $p7Order3Id 'humidity' $p7From $p7To) 'P7 V28 第三单湿度缺失' $p7Order3Id 'humidity' '%' $p7CheckIn3 '' $p7From $p7To

# 第三单离店后：重叠在住区间已成历史，但房间设备 26.5 仍落在第三单 [checkIn3,checkOut3) 与第二单在住的重叠时段，
# 因此仍不应归属任何一单；第二单只保留 [23.5,24.5,27.5]，第三单仍 NO_DATA。
P7NextSecond
$p7Out3 = Assert-Status 200 "/staff/orders/$p7Order3Id/check-out" Post $staff @{ version = [long]$p7In3.version } @{ 'Idempotency-Key' = 'p7-v28-out-3' }
if ($p7Out3.status -ne 'CHECKED_OUT' -or !$p7Out3.checkOutAt) { throw "P7 V28 第三单离店响应异常：$($p7Out3 | ConvertTo-Json -Compress)" }
$p7CheckOut3 = $p7Out3.checkOutAt
if ((P7UtcMs $p7CheckOut3) -le (P7UtcMs $p7Room2At)) { throw 'P7 V28 时间对齐失败：第三单离店未晚于重叠时段样本 26.5' }
Start-Sleep -Milliseconds 150
P7AssertEnvOk (P7Env $owner 'owner' $p7Order2Id 'temperature' $p7From $p7To) 'P7 V28 第二单（第三单离店后复核）' $p7Order2Id 'temperature' 'C' @(23.5, 24.5, 27.5) $p7CheckIn2 '' $p7From $p7To | Out-Null
$p7Env3After = P7Env $p7OtherOwner 'owner' $p7Order3Id 'temperature' $p7From $p7To
if ($p7Env3After.status -ne 'NO_DATA' -or @($p7Env3After.points).Count -ne 0) { throw "P7 V28 第三单离店后房间设备重叠读数仍应被排除，实际 status=$($p7Env3After.status), points=$(@($p7Env3After.points).Count)" }
if (!$p7Env3After.stayFrom -or (P7UtcMs $p7Env3After.stayFrom) -ne (P7UtcMs $p7CheckIn3) -or !$p7Env3After.stayTo -or (P7UtcMs $p7Env3After.stayTo) -ne (P7UtcMs $p7CheckOut3)) { throw "P7 V28 第三单离店后 stayFrom/stayTo 异常：$($p7Env3After.stayFrom) / $($p7Env3After.stayTo)" }
if ((P7Count $p7RowsDevD) -ne 2) { throw "P7 V28 房间设备应落库 2 行，实际 $(P7Count $p7RowsDevD) 行" }

# 最终复核第一单/第二单（避免房间设备与第三单操作污染）：
P7AssertEnvOk (P7Env $owner 'owner' $p7Order1Id 'temperature' $p7From $p7To) 'P7 V28 第一单最终复核' $p7Order1Id 'temperature' 'C' @(21.5, 22.5) $p7CheckIn1 $p7CheckOut1 $p7From $p7To | Out-Null
P7AssertEnvNoData (P7Env $owner 'owner' $p7Order1Id 'humidity' $p7From $p7To) 'P7 V28 第一单湿度最终复核' $p7Order1Id 'humidity' '%' $p7CheckIn1 $p7CheckOut1 $p7From $p7To
P7AssertEnvOk (P7Env $owner 'owner' $p7Order2Id 'temperature' $p7From $p7To) 'P7 V28 第二单温度最终复核' $p7Order2Id 'temperature' 'C' @(23.5, 24.5, 27.5) $p7CheckIn2 '' $p7From $p7To | Out-Null
P7AssertEnvOk (P7Env $owner 'owner' $p7Order2Id 'humidity' $p7From $p7To) 'P7 V28 第二单湿度最终复核' $p7Order2Id 'humidity' '%' @(0, 0) $p7CheckIn2 '' $p7From $p7To | Out-Null
if ((P7Count $p7RowsDevC) -ne 9) { throw 'P7 V28 环境查询不应改动遥测行数' }
Write-Output 'PASS: P7 V28 同一房位两单真实首尾交接：第一单仅含在住样本、第二单不含入住前/空档/离店后样本、空档不归属任何一单、真实 0 与缺失区分、sources/unit/truncated 正确、跨主人 404、员工权限与参数边界'
Write-Output 'PASS: P7 V28 房间级绑定：仅第二单在住时房间设备读数归属第二单；同房间其他在住订单重叠时段的房间读数对双方均不归属（第三单离店后仍不串用）'

# ---------- prod 隔离：demo 控制面/模拟数据不暴露；之后恢复 demo 供浏览器/后续用例 ----------
Stop-Process -Id $app.Id
$app.WaitForExit()
$app = Start-App 'p7-prod' 'prod' 'petnest_prod_check'
$p7ProdHealth = Assert-Status 200 '/health' Get ''
if ($p7ProdHealth.status -ne 'UP' -or $p7ProdHealth.demo -ne $false) { throw "P7 prod 健康检查异常：$($p7ProdHealth | ConvertTo-Json -Compress)" }
if (@($p7ProdHealth.profiles) -notcontains 'prod') { throw "P7 prod 激活 profile 异常：$($p7ProdHealth.profiles -join ',')" }
$null = Assert-Status 401 '/auth/staff/login' Post '' @{ username = 'admin'; password = 'admin123' }
$null = Assert-Status 401 '/auth/demo/owner' Post '' @{ username = 'user'; password = 'user123' }
$p7ProdStatuses = [ordered]@{
    'POST /staff/demo/scenarios' = P7StatusOf '/staff/demo/scenarios' 'Post' '' @{ scenario = 'normal' }
    'POST /staff/demo/telemetry' = P7StatusOf '/staff/demo/telemetry' 'Post' '' @{ source = 'SIMULATED'; deviceId = 'room-a'; eventId = 'p7-prod-probe'; metric = 'temperature'; value = 24.0; sampleAt = (P7Iso ([DateTimeOffset]::UtcNow)) }
    'GET /staff/devices' = P7StatusOf '/staff/devices' 'Get' ''
    'GET /staff/alert-rules' = P7StatusOf '/staff/alert-rules' 'Get' ''
    'GET /staff/alerts' = P7StatusOf '/staff/alerts' 'Get' ''
}
foreach ($entry in $p7ProdStatuses.GetEnumerator()) {
    if ($entry.Value -notin @(401, 403, 404)) { throw "P7 prod 下 $($entry.Key) 应不可用（401/403/404），实际 $($entry.Value)" }
}
$p7ProdEvents = P7Count 'SELECT COUNT(*) FROM petnest_prod_check.pn_account'
if ($p7ProdEvents -ne 0) { throw 'P7 prod 检查不应创建任何账号' }
# 恢复 demo：既有的员工/主人会话应继续有效，后续浏览器与 Test-P1Local 重启流程可继续。
Stop-Process -Id $app.Id
$app.WaitForExit()
$app = Start-App 'p7-demo-after-prod'
$p7DemoHealth = Assert-Status 200 '/health' Get ''
if ($p7DemoHealth.demo -ne $true) { throw "P7 恢复 demo 失败：$($p7DemoHealth | ConvertTo-Json -Compress)" }
$null = Assert-Status 200 '/auth/me' Get $staff
$null = Assert-Status 200 '/auth/me' Get $owner
# 只注销本脚本创建的额外会话（admin2 / user2），不触碰 $staff/$owner。
$null = Assert-Status 204 '/auth/logout' Post $p7Denied
$null = Assert-Status 204 '/auth/logout' Post $p7OtherOwner
$null = Assert-Status 401 '/auth/me' Get $p7Denied
$null = Assert-Status 401 '/auth/me' Get $p7OtherOwner
Write-Output 'PASS: P7 prod 隔离（/health demo=false、demo 账号登录 401、设备/规则/告警/模拟场景/事件注入全部不可用）；恢复 demo 后既有会话与接口继续可用'

# Dot-sourced from Test-P1Local.ps1. All fixtures and assertions use only its disposable database.
function P4Today([int]$offset = 0) {
    $date = [TimeZoneInfo]::ConvertTimeBySystemTimeZoneId([DateTime]::UtcNow, 'China Standard Time').Date
    return $date.AddDays($offset).ToString('yyyy-MM-dd')
}
function P4DbScalar([string]$sql) {
    $value = & $mysql --no-defaults -h 127.0.0.1 -P $DbPort -u root -N -B -e $sql
    if ($LASTEXITCODE -ne 0) { throw "P4 数据库检查失败：$sql" }
    return (($value -join "`n").Trim())
}
function P4DbExec([string]$sql) {
    & $mysql --no-defaults -h 127.0.0.1 -P $DbPort -u root -e $sql
    if ($LASTEXITCODE -ne 0) { throw 'P4 数据库预置失败' }
}
function P4Expect([string]$sql, [string]$expected, [string]$message) {
    $actual = P4DbScalar $sql
    if ($actual -ne $expected) { throw "$message：预期 [$expected]，实际 [$actual]" }
}
function P4NewPet([string]$name, [string]$idemKey) {
    return (Assert-Status 201 '/owner/pets' Post $owner @{ name=$name; species='DOG' } @{ 'Idempotency-Key'=$idemKey }).id
}
function P4NewSlot([string]$code) {
    return (Assert-Status 201 '/staff/inventory/slots' Post $staff @{ code=$code; enabled=$true; roomId=$p4Room }).id
}
function P4Book([string]$petId, [string]$slotId, [int]$nights, [string]$idemKey) {
    return Assert-Status 201 '/owner/orders' Post $owner @{
        petId=$petId; slotId=$slotId; arrival=(P4Today 0); departure=(P4Today $nights)
    } @{ 'Idempotency-Key'=$idemKey }
}
function P4Race($first, $second) {
    $client = [System.Net.Http.HttpClient]::new()
    try {
        $items = @($first, $second)
        $tasks = foreach ($item in $items) {
            $request = [System.Net.Http.HttpRequestMessage]::new([System.Net.Http.HttpMethod]::Post, "$uri$($item.path)")
            $request.Headers.Authorization = [System.Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer', $item.token)
            $request.Headers.Add('Idempotency-Key', $item.key)
            $json = $item.body | ConvertTo-Json -Compress -Depth 8
            $request.Content = [System.Net.Http.StringContent]::new($json, [Text.Encoding]::UTF8, 'application/json')
            $client.SendAsync($request)
        }
        [System.Threading.Tasks.Task]::WaitAll([System.Threading.Tasks.Task[]]@($tasks))
        $results = @()
        for ($i = 0; $i -lt $items.Count; $i++) {
            $response = $tasks[$i].Result
            $text = $response.Content.ReadAsStringAsync().Result
            $body = $null
            if ($text) { $body = $text | ConvertFrom-Json }
            $results += [pscustomobject]@{ tag=$items[$i].tag; status=[int]$response.StatusCode; body=$body; text=$text }
            $response.Dispose()
        }
        return $results
    } finally { $client.Dispose() }
}

# V16/V17 HTTP handover, idempotency, stale cleaning and database invariants.
$p4Pet=(Assert-Status 201 '/owner/pets' Post $owner @{name='P4';species='DOG'} @{'Idempotency-Key'='p4-pet'}).id
$p4Type=(Assert-Status 201 '/staff/inventory/room-types' Post $staff @{code='P4';name='P4';active=$true;species=@('DOG')}).id
$null = Assert-Status 200 "/staff/inventory/pricing/room-types/$p4Type" Put $staff @{basePriceCents=10000}
$p4Room=(Assert-Status 201 '/staff/inventory/rooms' Post $staff @{code='P4';name='P4';active=$true;roomTypeId=$p4Type}).id
$p4Slot=(Assert-Status 201 '/staff/inventory/slots' Post $staff @{code='P4';enabled=$true;roomId=$p4Room}).id
$p4Date=P4Today 0
$p4Order=Assert-Status 201 '/owner/orders' Post $owner @{petId=$p4Pet;slotId=$p4Slot;arrival=$p4Date;departure=(P4Today 3)} @{'Idempotency-Key'='p4-book'}
$p4Path='/staff/orders/'+$p4Order.id
$null=Assert-Status 403 ($p4Path+'/check-in') Post $owner @{version=0} @{'Idempotency-Key'='p4-in'}
$null=Assert-Status 200 ($p4Path+'/check-in') Post $staff @{version=0} @{'Idempotency-Key'='p4-in'}
$null=Assert-Status 200 ($p4Path+'/check-in') Post $staff @{version=0} @{'Idempotency-Key'='p4-in'}
$p4Cancel=Assert-Status 409 ('/owner/orders/'+$p4Order.id+'/cancel') Post $owner @{version=1;reason='too late'} @{'Idempotency-Key'='p4-cancel'}
if ($p4Cancel.code -ne 'ORDER_STATE_CHANGED') { throw '已入住订单取消失败码不正确' }
$null=Assert-Status 200 ($p4Path+'/check-out') Post $staff @{version=1} @{'Idempotency-Key'='p4-out'}
$null=Assert-Status 200 ($p4Path+'/check-out') Post $staff @{version=1} @{'Idempotency-Key'='p4-out'}
$p4Next=Assert-Status 201 '/owner/orders' Post $owner @{petId=$p4Pet;slotId=$p4Slot;arrival=$p4Date;departure=(P4Today 2)} @{'Idempotency-Key'='p4-next'}
$p4Blocked=Assert-Status 409 ('/staff/orders/'+$p4Next.id+'/check-in') Post $staff @{version=0} @{'Idempotency-Key'='p4-next-in'}
if ($p4Blocked.code -ne 'CLEANING_REQUIRED') { throw '未清洁时入住失败码不正确' }
$p4Calendar=Assert-Status 200 ('/staff/calendar?from='+$p4Date+'&to='+(P4Today 1)) Get $staff
$p4State=$p4Calendar | Where-Object slotId -eq $p4Slot
if ($p4State.liveState -ne 'CLEANING' -or $p4State.cleaningOrderId -ne $p4Order.id -or [int]$p4State.version -ne 2) { throw '离店后的房位待清洁状态不正确' }
$p4Clean=@{version=$p4State.version;previousOrderId=$p4State.cleaningOrderId;note='clean'}
$null=Assert-Status 200 ('/staff/slots/'+$p4Slot+'/confirm-cleaning') Post $staff $p4Clean @{'Idempotency-Key'='p4-clean'}
$null=Assert-Status 200 ('/staff/orders/'+$p4Next.id+'/check-in') Post $staff @{version=0} @{'Idempotency-Key'='p4-next-in'}
$null=Assert-Status 200 ('/staff/slots/'+$p4Slot+'/confirm-cleaning') Post $staff $p4Clean @{'Idempotency-Key'='p4-clean'}
$p4Stale=Assert-Status 409 ('/staff/slots/'+$p4Slot+'/confirm-cleaning') Post $staff $p4Clean @{'Idempotency-Key'='p4-old-page'}
if ($p4Stale.code -ne 'STALE_CLEANING') { throw '过期清洁确认失败码不正确' }
P4Expect "SELECT CONCAT(status,'|',version,'|',IF(check_in_at IS NULL,'NO','YES'),'|',IF(check_out_at IS NULL,'NO','YES')) FROM petnest_demo.pn_order WHERE id=$($p4Order.id)" 'CHECKED_OUT|2|YES|YES' '首单离店状态不正确'
P4Expect "SELECT CONCAT(status,'|',version,'|',IF(check_in_at IS NULL,'NO','YES'),'|',IF(check_out_at IS NULL,'NO','YES')) FROM petnest_demo.pn_order WHERE id=$($p4Next.id)" 'CHECKED_IN|1|YES|NO' '清洁后下一单入住状态不正确'
P4Expect "SELECT CONCAT(live_state,'|',version,'|',COALESCE(current_order_id,''),'|',COALESCE(cleaning_order_id,'')) FROM petnest_demo.pn_slot WHERE id=$p4Slot" "OCCUPIED|4|$($p4Next.id)|" '旧清洁请求不得覆盖新入住状态'
P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_cleaning_record WHERE previous_order_id=$($p4Order.id) AND slot_id=$p4Slot" '1' '同一上一单只能有一条清洁确认'
P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_active_stay WHERE order_id=$($p4Next.id) AND slot_id=$p4Slot AND pet_id=$p4Pet" '1' '新入住未写唯一在住记录'
P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_active_stay WHERE order_id=$($p4Order.id)" '0' '离店未删除原在住记录'
P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_occupancy_night WHERE order_id=$($p4Next.id)" '2' '新入住不应丢失后续每晚占用'
P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_occupancy_night WHERE order_id=$($p4Order.id)" '0' '提前离店应释放本单全部每晚占用'
P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_work_item WHERE order_id=$($p4Next.id) AND job_type='CARE_INITIAL'" '1' '新入住应只有一个初始照护工作项'
P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_order_event WHERE order_id=$($p4Next.id) AND action='CHECK_IN'" '1' '新入住应只有一条入住事件'
P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_order_event WHERE order_id=$($p4Order.id) AND action='CHECK_OUT'" '1' '离店重试不应增加离店事件'
Write-Output 'PASS: MySQL P4 stay, early checkout, cleaning handover, retry and stale confirmation.'

# V14: check-in and owner cancellation race on the same RESERVED order.
$p4V14Winners=@()
foreach ($round in 1..2) {
    $racePet=P4NewPet "P4-R14-$round" "p4-r14-pet-$round"
    $raceSlot=P4NewSlot "P4-R14-SLOT-$round"
    $raceOrder=P4Book $racePet $raceSlot 2 "p4-r14-book-$round"
    $raceId=$raceOrder.id
    $raceResults=@(P4Race @{path="/staff/orders/$raceId/check-in";token=$staff;body=@{version=0;note='race check-in'};key="p4-r14-in-$round";tag='in'} @{path="/owner/orders/$raceId/cancel";token=$owner;body=@{version=0;reason='race cancel'};key="p4-r14-cancel-$round";tag='cancel'})
    $inResult=@($raceResults | Where-Object { $_.tag -eq 'in' })[0]
    $cancelResult=@($raceResults | Where-Object { $_.tag -eq 'cancel' })[0]
    if ($inResult.status -eq 200 -and $cancelResult.status -eq 409) {
        if ($cancelResult.body.code -ne 'ORDER_STATE_CHANGED') { throw "V14 取消失败码不正确：$($cancelResult.text)" }
        $p4V14Winners += 'CHECK_IN'
        P4Expect "SELECT CONCAT(status,'|',version,'|',IF(check_in_at IS NULL,'NO','YES'),'|',IF(cancel_reason IS NULL,'NO','YES')) FROM petnest_demo.pn_order WHERE id=$raceId" 'CHECKED_IN|1|YES|NO' 'V14 入住胜出后的订单状态不正确'
        P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_active_stay WHERE order_id=$raceId AND pet_id=$racePet AND slot_id=$raceSlot" '1' 'V14 入住胜出后应有唯一在住记录'
        P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_occupancy_night WHERE order_id=$raceId" '2' 'V14 入住胜出后应保留全部每晚占用'
        P4Expect "SELECT CONCAT(live_state,'|',version,'|',COALESCE(current_order_id,''),'|',COALESCE(cleaning_order_id,'')) FROM petnest_demo.pn_slot WHERE id=$raceSlot" "OCCUPIED|1|$raceId|" 'V14 入住胜出后房位现场状态不正确'
        P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_work_item WHERE order_id=$raceId AND job_type='CARE_INITIAL'" '1' 'V14 入住胜出后应只有一个初始照护工作项'
        P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_order_event WHERE order_id=$raceId AND action='CHECK_IN'" '1' 'V14 入住胜出后应只有一条入住事件'
        P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_order_event WHERE order_id=$raceId AND action='CANCEL'" '0' 'V14 入住胜出后不应有取消事件'
    } elseif ($inResult.status -eq 409 -and $cancelResult.status -eq 200) {
        if (@('ORDER_STATE_CHANGED','VERSION_CONFLICT') -notcontains $inResult.body.code) { throw "V14 入住失败码不正确：$($inResult.text)" }
        $p4V14Winners += 'CANCEL'
        P4Expect "SELECT CONCAT(status,'|',version,'|',IF(check_in_at IS NULL,'NO','YES'),'|',IF(cancel_reason IS NULL,'NO','YES')) FROM petnest_demo.pn_order WHERE id=$raceId" 'CANCELLED|1|NO|YES' 'V14 取消胜出后的订单状态不正确'
        P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_active_stay WHERE order_id=$raceId" '0' 'V14 取消胜出后不得写住在记录'
        P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_occupancy_night WHERE order_id=$raceId" '0' 'V14 取消胜出后应释放全部每晚占用'
        P4Expect "SELECT CONCAT(live_state,'|',version,'|',COALESCE(current_order_id,''),'|',COALESCE(cleaning_order_id,'')) FROM petnest_demo.pn_slot WHERE id=$raceSlot" 'READY|0||' 'V14 取消胜出后房位应保持可用'
        P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_work_item WHERE order_id=$raceId" '0' 'V14 取消胜出后不得生成入住工作项'
        P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_order_event WHERE order_id=$raceId AND action='CHECK_IN'" '0' 'V14 取消胜出后不应有入住事件'
        P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_order_event WHERE order_id=$raceId AND action='CANCEL'" '1' 'V14 取消胜出后应只有一条取消事件'
    } else {
        throw "V14 入住/取消竞争返回不允许的组合：in=$($inResult.status) cancel=$($cancelResult.status)"
    }
    P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_order_event WHERE order_id=$raceId AND action IN ('CHECK_IN','CANCEL')" '1' 'V14 入住与取消不得同时留痕'
    P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_order_event WHERE order_id=$raceId AND action='CHECK_OUT'" '0' 'V14 竞争不得触发离店事件'
}
Write-Output "PASS: MySQL P4 V14 check-in/cancel races stay consistent (winners: $($p4V14Winners -join ', '))."

# Two staff confirm the same cleaning concurrently: one succeeds, one gets STALE_CLEANING.
$cleanSlot=P4NewSlot 'P4-RCLEAN-SLOT'
$cleanPet=P4NewPet 'P4-RCLEAN-PET' 'p4-rclean-pet'
$cleanOrder=P4Book $cleanPet $cleanSlot 1 'p4-rclean-book'
$null=Assert-Status 200 "/staff/orders/$($cleanOrder.id)/check-in" Post $staff @{version=0;note='race clean setup'} @{'Idempotency-Key'='p4-rclean-in'}
$null=Assert-Status 200 "/staff/orders/$($cleanOrder.id)/check-out" Post $staff @{version=1;note='race clean setup'} @{'Idempotency-Key'='p4-rclean-out'}
$cleanCalendar=Assert-Status 200 ("/staff/calendar?from="+(P4Today 0)+"&to="+(P4Today 1)) Get $staff
$cleanState=$cleanCalendar | Where-Object slotId -eq $cleanSlot
if ($cleanState.liveState -ne 'CLEANING' -or $cleanState.cleaningOrderId -ne $cleanOrder.id -or [int]$cleanState.version -ne 2) { throw '并发清洁场景的待清洁状态不正确' }
$cleanResults=@(P4Race @{path="/staff/slots/$cleanSlot/confirm-cleaning";token=$staff;body=@{version=$cleanState.version;previousOrderId=$cleanState.cleaningOrderId;note='race clean A'};key='p4-rclean-key-a';tag='cleanA'} @{path="/staff/slots/$cleanSlot/confirm-cleaning";token=$staff;body=@{version=$cleanState.version;previousOrderId=$cleanState.cleaningOrderId;note='race clean B'};key='p4-rclean-key-b';tag='cleanB'})
if (@($cleanResults | Where-Object { $_.status -eq 200 }).Count -ne 1 -or @($cleanResults | Where-Object { $_.status -eq 409 -and $_.body.code -eq 'STALE_CLEANING' }).Count -ne 1) { throw "并发清洁应只有一次成功：$($cleanResults | ConvertTo-Json -Compress -Depth 6)" }
P4Expect "SELECT CONCAT(live_state,'|',version,'|',COALESCE(current_order_id,''),'|',COALESCE(cleaning_order_id,'')) FROM petnest_demo.pn_slot WHERE id=$cleanSlot" 'READY|3||' '并发清洁后的房位版本不正确'
P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_cleaning_record WHERE previous_order_id=$($cleanOrder.id) AND slot_id=$cleanSlot" '1' '并发清洁只能留下一条清洁记录'
P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_order_event WHERE order_id=$($cleanOrder.id) AND action='CLEAN'" '1' '并发清洁只能留下一条清洁事件'
P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_order_request WHERE operation='CLEAN' AND order_id=$($cleanOrder.id)" '1' '并发清洁只能记住一个成功幂等键'
Write-Output 'PASS: MySQL P4 concurrent cleaning confirms exactly once and rejects the stale confirmation.'

# Next check-in racing with the cleaning confirmation: either blocked before cleaning or succeeds after it, never a lost update.
$handSlot=P4NewSlot 'P4-RHAND-SLOT'
$handPet1=P4NewPet 'P4-RHAND-PET-1' 'p4-rhand-pet-1'
$handPet2=P4NewPet 'P4-RHAND-PET-2' 'p4-rhand-pet-2'
$handFirst=P4Book $handPet1 $handSlot 1 'p4-rhand-first'
$null=Assert-Status 200 "/staff/orders/$($handFirst.id)/check-in" Post $staff @{version=0;note='race handover setup'} @{'Idempotency-Key'='p4-rhand-first-in'}
$null=Assert-Status 200 "/staff/orders/$($handFirst.id)/check-out" Post $staff @{version=1;note='race handover setup'} @{'Idempotency-Key'='p4-rhand-first-out'}
$handNext=Assert-Status 201 '/owner/orders' Post $owner @{petId=$handPet2;slotId=$handSlot;arrival=(P4Today 0);departure=(P4Today 1)} @{'Idempotency-Key'='p4-rhand-next'}
$handCalendar=Assert-Status 200 ("/staff/calendar?from="+(P4Today 0)+"&to="+(P4Today 1)) Get $staff
$handState=$handCalendar | Where-Object slotId -eq $handSlot
if ($handState.liveState -ne 'CLEANING' -or $handState.cleaningOrderId -ne $handFirst.id -or [int]$handState.version -ne 2) { throw '入住与清洁竞争场景的待清洁状态不正确' }
$handResults=@(P4Race @{path="/staff/orders/$($handNext.id)/check-in";token=$staff;body=@{version=0;note='race handover in'};key='p4-rhand-in';tag='in'} @{path="/staff/slots/$handSlot/confirm-cleaning";token=$staff;body=@{version=$handState.version;previousOrderId=$handState.cleaningOrderId;note='race handover clean'};key='p4-rhand-clean';tag='clean'})
$handIn=@($handResults | Where-Object { $_.tag -eq 'in' })[0]
$handClean=@($handResults | Where-Object { $_.tag -eq 'clean' })[0]
if ($handClean.status -ne 200) { throw "入住/清洁竞争中清洁应最终成功：$($handClean.text)" }
P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_cleaning_record WHERE previous_order_id=$($handFirst.id) AND slot_id=$handSlot" '1' '入住/清洁竞争应留下一条清洁记录'
P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_order_event WHERE order_id=$($handFirst.id) AND action='CLEAN'" '1' '入住/清洁竞争应留下一条清洁事件'
if ($handIn.status -eq 200) {
    P4Expect "SELECT CONCAT(status,'|',version) FROM petnest_demo.pn_order WHERE id=$($handNext.id)" 'CHECKED_IN|1' '先清洁后入住场景的下一单状态不正确'
    P4Expect "SELECT CONCAT(live_state,'|',version,'|',COALESCE(current_order_id,''),'|',COALESCE(cleaning_order_id,'')) FROM petnest_demo.pn_slot WHERE id=$handSlot" "OCCUPIED|4|$($handNext.id)|" '先清洁后入住场景的房位状态不正确'
    P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_active_stay WHERE order_id=$($handNext.id) AND slot_id=$handSlot AND pet_id=$handPet2" '1' '先清洁后入住场景缺少唯一在住记录'
    P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_work_item WHERE order_id=$($handNext.id) AND job_type='CARE_INITIAL'" '1' '先清洁后入住场景应生成一个初始照护工作项'
    P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_order_event WHERE order_id=$($handNext.id) AND action='CHECK_IN'" '1' '先清洁后入住场景应只有一条入住事件'
    Write-Output 'PASS: MySQL P4 check-in vs cleaning race allowed cleaning first and then check-in (slot OCCUPIED).'
} elseif ($handIn.status -eq 409 -and $handIn.body.code -eq 'CLEANING_REQUIRED') {
    P4Expect "SELECT CONCAT(status,'|',version) FROM petnest_demo.pn_order WHERE id=$($handNext.id)" 'RESERVED|0' '入住被清洁阻挡后下一单应保持 RESERVED'
    P4Expect "SELECT CONCAT(live_state,'|',version,'|',COALESCE(current_order_id,''),'|',COALESCE(cleaning_order_id,'')) FROM petnest_demo.pn_slot WHERE id=$handSlot" 'READY|3||' '入住被清洁阻挡后房位应为已清洁可用'
    P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_active_stay WHERE order_id=$($handNext.id)" '0' '入住被清洁阻挡后不得写在住记录'
    P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_work_item WHERE order_id=$($handNext.id)" '0' '入住被清洁阻挡后不得生成工作项'
    P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_order_event WHERE order_id=$($handNext.id) AND action='CHECK_IN'" '0' '入住被清洁阻挡后不得写入住事件'
    Write-Output 'PASS: MySQL P4 check-in vs cleaning race rejected check-in before cleaning and left slot READY.'
} else { throw "入住/清洁竞争返回不允许的入住结果：$($handIn.status) $($handIn.text)" }
P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_occupancy_night WHERE order_id=$($handNext.id)" '1' '入住/清洁竞争不得改动下一单的预订占用'
P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_active_stay WHERE order_id=$($handFirst.id)" '0' '入住/清洁竞争不得复活上一单在住记录'

# Two staff attempt the same check-in with different idempotency keys: exactly one succeeds.
$multiSlot=P4NewSlot 'P4-RIN-SLOT'
$multiPet=P4NewPet 'P4-RIN-PET' 'p4-rin-pet'
$multiOrder=P4Book $multiPet $multiSlot 1 'p4-rin-book'
$multiResults=@(P4Race @{path="/staff/orders/$($multiOrder.id)/check-in";token=$staff;body=@{version=0;note='same order A'};key='p4-rin-key-a';tag='inA'} @{path="/staff/orders/$($multiOrder.id)/check-in";token=$staff;body=@{version=0;note='same order B'};key='p4-rin-key-b';tag='inB'})
if (@($multiResults | Where-Object { $_.status -eq 200 }).Count -ne 1 -or @($multiResults | Where-Object { $_.status -eq 409 -and @('ORDER_STATE_CHANGED','VERSION_CONFLICT') -contains $_.body.code }).Count -ne 1) { throw "并发入住同一订单应只有一次成功：$($multiResults | ConvertTo-Json -Compress -Depth 6)" }
P4Expect "SELECT CONCAT(status,'|',version) FROM petnest_demo.pn_order WHERE id=$($multiOrder.id)" 'CHECKED_IN|1' '并发入住同一订单后的状态不正确'
P4Expect "SELECT CONCAT(live_state,'|',version,'|',COALESCE(current_order_id,''),'|',COALESCE(cleaning_order_id,'')) FROM petnest_demo.pn_slot WHERE id=$multiSlot" "OCCUPIED|1|$($multiOrder.id)|" '并发入住同一订单后的房位状态不正确'
P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_active_stay WHERE order_id=$($multiOrder.id)" '1' '并发入住同一订单只能有一条在住记录'
P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_work_item WHERE order_id=$($multiOrder.id) AND job_type='CARE_INITIAL'" '1' '并发入住同一订单只能生成一个初始照护工作项'
P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_order_event WHERE order_id=$($multiOrder.id) AND action='CHECK_IN'" '1' '并发入住同一订单只能写一条入住事件'
P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_order_request WHERE operation='CHECK_IN' AND order_id=$($multiOrder.id)" '1' '并发入住同一订单只能记住一个成功幂等键'
Write-Output 'PASS: MySQL P4 concurrent staff check-ins accept one active stay and one event.'

# V15 with real MySQL: a prior-day stay that has not left today blocks the adjacent arrival.
# A3 日期规则下，整段已结束（departure <= 门店今天）的区间不能再经 HTTP 新建，因此历史在住单
# （订单、逐晚占用、在住记录、房位现场状态、入离事件与房位快照）全部在隔离测试库内 SQL 预置；
# 下一单及后续入住/离店/清洁/再入住仍走真实 HTTP API 与 MySQL 事务。
$lateSlot=P4NewSlot 'P4-RLATE-SLOT'
$latePet1=P4NewPet 'P4-RLATE-PET-1' 'p4-rlate-pet-1'
$latePet2=P4NewPet 'P4-RLATE-PET-2' 'p4-rlate-pet-2'
$lateArrival=(P4Today -2)
$lateDeparture=(P4Today 0)
$latePrevNight=(P4Today -1)
$lateOrderNo='PN-RLATE-' + ([guid]::NewGuid().ToString('N').Substring(0,12)).ToUpper()
P4DbExec @"
INSERT INTO petnest_demo.pn_order(order_no,owner_id,pet_id,slot_id,arrival,departure,status,creator_id,version,check_in_at,check_in_room_id)
SELECT '$lateOrderNo', o.id, $latePet1, $lateSlot, '$lateArrival', '$lateDeparture', 'CHECKED_IN', o.account_id, 1,
       DATE_SUB(UTC_TIMESTAMP(), INTERVAL 1 DAY),
       (SELECT room_id FROM petnest_demo.pn_slot WHERE id=$lateSlot)
FROM petnest_demo.pn_owner o JOIN petnest_demo.pn_account a ON a.id=o.account_id WHERE a.username='user';
INSERT INTO petnest_demo.pn_occupancy_night(order_id,slot_id,pet_id,night)
SELECT id, $lateSlot, $latePet1, '$lateArrival' FROM petnest_demo.pn_order WHERE order_no='$lateOrderNo'
UNION ALL
SELECT id, $lateSlot, $latePet1, '$latePrevNight' FROM petnest_demo.pn_order WHERE order_no='$lateOrderNo';
INSERT INTO petnest_demo.pn_active_stay(order_id,slot_id,pet_id,checked_in_at)
SELECT id, $lateSlot, $latePet1, DATE_SUB(UTC_TIMESTAMP(), INTERVAL 1 DAY) FROM petnest_demo.pn_order WHERE order_no='$lateOrderNo';
INSERT INTO petnest_demo.pn_order_event(order_id,action,actor_id,reason,created_at)
SELECT id, 'CREATE', (SELECT a.id FROM petnest_demo.pn_owner o JOIN petnest_demo.pn_account a ON a.id=o.account_id WHERE a.username='user'), '迟退场景预置', DATE_SUB(UTC_TIMESTAMP(), INTERVAL 1 DAY) FROM petnest_demo.pn_order WHERE order_no='$lateOrderNo'
UNION ALL
SELECT id, 'CHECK_IN', (SELECT a.id FROM petnest_demo.pn_owner o JOIN petnest_demo.pn_account a ON a.id=o.account_id WHERE a.username='user'), '迟退场景预置', DATE_SUB(UTC_TIMESTAMP(), INTERVAL 1 DAY) FROM petnest_demo.pn_order WHERE order_no='$lateOrderNo';
UPDATE petnest_demo.pn_slot SET live_state='OCCUPIED', current_order_id=(SELECT id FROM petnest_demo.pn_order WHERE order_no='$lateOrderNo'), version=version+1 WHERE id=$lateSlot;
"@
$lateStayingId = [long](P4DbScalar "SELECT id FROM petnest_demo.pn_order WHERE order_no='$lateOrderNo'")
$lateNext=Assert-Status 201 '/owner/orders' Post $owner @{petId=$latePet2;slotId=$lateSlot;arrival=(P4Today 0);departure=(P4Today 1)} @{'Idempotency-Key'='p4-rlate-next'}
$lateCurrent=Assert-Status 200 "/staff/orders/$lateStayingId" Get $staff
if ($lateCurrent.status -ne 'CHECKED_IN' -or [int]$lateCurrent.version -ne 1) { throw '迟退场景预置的在住订单状态不正确' }
$lateBlocked=Assert-Status 409 "/staff/orders/$($lateNext.id)/check-in" Post $staff @{version=0;note='too early'} @{'Idempotency-Key'='p4-rlate-early'}
if ($lateBlocked.code -ne 'SLOT_OCCUPIED') { throw "迟退阻挡失败码不正确：$($lateBlocked.code)" }
P4Expect "SELECT status FROM petnest_demo.pn_order WHERE id=$lateStayingId" 'CHECKED_IN' '迟退阻挡不得改变原在住订单'
P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_active_stay WHERE order_id=$lateStayingId" '1' '迟退阻挡不得删除原在住记录'
P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_active_stay WHERE order_id=$($lateNext.id)" '0' '迟退阻挡不得写入下一单在住记录'
P4Expect "SELECT status FROM petnest_demo.pn_order WHERE id=$($lateNext.id)" 'RESERVED' '迟退阻挡后下一单应保持预约'
P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_occupancy_night WHERE order_id=$($lateNext.id)" '1' '迟退阻挡不得释放下一单预订占用'
P4Expect "SELECT CONCAT(live_state,'|',version,'|',COALESCE(current_order_id,'')) FROM petnest_demo.pn_slot WHERE id=$lateSlot" "OCCUPIED|1|$lateStayingId" '迟退阻挡后房位应仍属于原在住订单'
$null=Assert-Status 200 "/staff/orders/$lateStayingId/check-out" Post $staff @{version=1;note='late checkout'} @{'Idempotency-Key'='p4-rlate-out'}
P4Expect "SELECT status FROM petnest_demo.pn_order WHERE id=$($lateNext.id)" 'RESERVED' '原单离店不得改变下一单预约状态'
P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_active_stay WHERE order_id=$lateStayingId" '0' '原单迟退离店后应删除原在住记录'
P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_occupancy_night WHERE order_id=$lateStayingId" '0' '原单迟退离店应释放本单所有占用'
P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_occupancy_night WHERE order_id=$($lateNext.id)" '1' '原单迟退离店不得释放下一单占用'
$lateCalendar=Assert-Status 200 ("/staff/calendar?from="+(P4Today 0)+"&to="+(P4Today 1)) Get $staff
$lateState=$lateCalendar | Where-Object slotId -eq $lateSlot
if ($lateState.liveState -ne 'CLEANING' -or $lateState.cleaningOrderId -ne $lateStayingId -or [int]$lateState.version -ne 2) { throw '迟退离店后的待清洁状态不正确' }
$null=Assert-Status 200 "/staff/slots/$lateSlot/confirm-cleaning" Post $staff @{version=$lateState.version;previousOrderId=$lateState.cleaningOrderId;note='late clean'} @{'Idempotency-Key'='p4-rlate-clean'}
$null=Assert-Status 200 "/staff/orders/$($lateNext.id)/check-in" Post $staff @{version=0;note='after late clean'} @{'Idempotency-Key'='p4-rlate-in'}
P4Expect "SELECT CONCAT(status,'|',version) FROM petnest_demo.pn_order WHERE id=$lateStayingId" 'CHECKED_OUT|2' '迟退首单离店后的状态不正确'
P4Expect "SELECT CONCAT(status,'|',version) FROM petnest_demo.pn_order WHERE id=$($lateNext.id)" 'CHECKED_IN|1' '迟退交接后下一单应可入住'
P4Expect "SELECT CONCAT(live_state,'|',version,'|',COALESCE(current_order_id,''),'|',COALESCE(cleaning_order_id,'')) FROM petnest_demo.pn_slot WHERE id=$lateSlot" "OCCUPIED|4|$($lateNext.id)|" '迟退清洁并入住后的房位状态不正确'
P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_active_stay WHERE order_id=$($lateNext.id) AND slot_id=$lateSlot" '1' '迟退交接后缺少下一单在住记录'
P4Expect "SELECT COUNT(*) FROM petnest_demo.pn_cleaning_record WHERE previous_order_id=$lateStayingId AND slot_id=$lateSlot" '1' '迟退清洁应只记录一条责任记录'
Write-Output 'PASS: MySQL P4 late checkout blocks the adjacent arrival until cleaning, then releases only its own stay.'

# Browser V16 scene: first order is already CHECKED_IN; p4-browser.js books the second order after checkout,
# then drives the cleaning rejection, retry, clean confirmation and stale-cleaning replay in two login contexts.
if ($Browser) {
    $browserToday=[TimeZoneInfo]::ConvertTimeBySystemTimeZoneId([DateTime]::UtcNow, 'China Standard Time').Date
    $browserPet=P4NewPet 'V16-PET' 'p4-browser-pet'
    $browserType=(Assert-Status 201 '/staff/inventory/room-types' Post $staff @{code='V16-TYPE';name='V16';active=$true;species=@('DOG')}).id
    $null = Assert-Status 200 "/staff/inventory/pricing/room-types/$browserType" Put $staff @{basePriceCents=10000}
    $browserRoom=(Assert-Status 201 '/staff/inventory/rooms' Post $staff @{code='V16-ROOM';name='V16';active=$true;roomTypeId=$browserType}).id
    $browserSlot=(Assert-Status 201 '/staff/inventory/slots' Post $staff @{code='V16-SLOT';enabled=$true;roomId=$browserRoom}).id
    $browserOrder=Assert-Status 201 '/owner/orders' Post $owner @{petId=$browserPet;slotId=$browserSlot;arrival=$browserToday.ToString('yyyy-MM-dd');departure=$browserToday.AddDays(2).ToString('yyyy-MM-dd')} @{'Idempotency-Key'='p4-browser-order'}
    $null=Assert-Status 200 "/staff/orders/$($browserOrder.id)/check-in" Post $staff @{version=0;note='browser V16 scene'} @{'Idempotency-Key'='p4-browser-in'}
    # 停用夹具：独立启用房型/房间/房位，再把房间停用（该层级下无未来预订，不会触发 FUTURE_BOOKINGS），供 p4-browser.js 校验 ROOM_DISABLED。
    $disType=(Assert-Status 201 '/staff/inventory/room-types' Post $staff @{code='V16-DIS-TYPE';name='V16-DIS';active=$true;species=@('DOG')}).id
    $disRoom=(Assert-Status 201 '/staff/inventory/rooms' Post $staff @{code='V16-DIS-ROOM';name='V16-DIS';active=$true;roomTypeId=$disType}).id
    $disSlot=(Assert-Status 201 '/staff/inventory/slots' Post $staff @{code='V16-DIS';enabled=$true;roomId=$disRoom}).id
    $null=Assert-Status 200 "/staff/inventory/rooms/$disRoom" Patch $staff @{code='V16-DIS-ROOM';name='V16-DIS';active=$false;roomTypeId=$disType}
    $browserScene=[ordered]@{
        ownerId=$browserOrder.ownerId
        petId=$browserPet
        petName='V16-PET'
        slotId=$browserSlot
        slotCode='V16-SLOT'
        disabledSlotCode='V16-DIS'
        disabledReason='ROOM_DISABLED'
        firstOrderId=$browserOrder.id
        firstOrderNo=$browserOrder.orderNo
        arrival=$browserToday.ToString('yyyy-MM-dd')
        departure=$browserToday.AddDays(1).ToString('yyyy-MM-dd')
    }
    $browserScene | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $temp 'p4-browser-scene.json') -Encoding utf8
    Write-Output 'INFO: P4 V16 browser scene prepared (first order CHECKED_IN, second order not yet booked).'
}

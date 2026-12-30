# Dot-sourced from Test-P1Local.ps1; all fixtures live in its disposable database.
$p3Owner2 = (Assert-Status 200 '/auth/demo/owner' Post '' @{ username='user2'; password='user123' }).token
$p3Staff2 = (Assert-Status 200 '/auth/staff/login' Post '' @{ username='admin2'; password='admin123' }).token
$null = Assert-Status 403 '/staff/orders' Get $p3Staff2
$p3OwnerId = (Assert-Status 200 '/staff/owners?keyword=user' Get $staff).items[0].id
$p3PetA = (Assert-Status 201 '/owner/pets' Post $owner @{name='P3-A';species='DOG'} @{'Idempotency-Key'='p3-pet-a'}).id
$p3PetB = (Assert-Status 201 '/owner/pets' Post $owner @{name='P3-B';species='DOG'} @{'Idempotency-Key'='p3-pet-b'}).id
$p3PetC = (Assert-Status 201 '/owner/pets' Post $p3Owner2 @{name='P3-C';species='DOG'} @{'Idempotency-Key'='p3-pet-c'}).id
$p3Type = (Assert-Status 201 '/staff/inventory/room-types' Post $staff @{code='P3-TYPE';name='P3';active=$true;species=@('DOG')}).id
$null = Assert-Status 200 "/staff/inventory/pricing/room-types/$p3Type" Put $staff @{basePriceCents=10000}
$p3Room = (Assert-Status 201 '/staff/inventory/rooms' Post $staff @{code='P3-ROOM';name='P3';active=$true;roomTypeId=$p3Type}).id
$p3Slots = @(1..4 | ForEach-Object { (Assert-Status 201 '/staff/inventory/slots' Post $staff @{code="P3-SLOT-$_";enabled=$true;roomId=$p3Room}).id })
$p3Start = [DateTime]::Today.AddDays(30)
function P3Date([int]$offset) { return $p3Start.AddDays($offset).ToString('yyyy-MM-dd') }
function P3Body($pet,$slot,$start,$end) { return @{petId=$pet;slotId=$slot;arrival=(P3Date $start);departure=(P3Date $end)} }
function P3Race($first,$second) {
    $http = [System.Net.Http.HttpClient]::new()
    try {
        $tasks = foreach ($item in @($first,$second)) {
            $request = [System.Net.Http.HttpRequestMessage]::new([System.Net.Http.HttpMethod]::Post,"$uri/owner/orders")
            $request.Headers.Authorization = [System.Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer',$item.token)
            $request.Headers.Add('Idempotency-Key',$item.key)
            $json = $item.body | ConvertTo-Json -Compress
            $request.Content = [System.Net.Http.StringContent]::new($json,[Text.Encoding]::UTF8,'application/json')
            $http.SendAsync($request)
        }
        [System.Threading.Tasks.Task]::WaitAll([System.Threading.Tasks.Task[]]$tasks)
        return @($tasks | ForEach-Object { [pscustomobject]@{status=[int]$_.Result.StatusCode;body=($_.Result.Content.ReadAsStringAsync().Result | ConvertFrom-Json)} })
    } finally { $http.Dispose() }
}
function P3Count([string]$sql) {
    $value = & $mysql --no-defaults -h 127.0.0.1 -P $DbPort -u root -N -e $sql
    if ($LASTEXITCODE -ne 0) { throw 'P3 数据库检查失败' }
    return [int]$value
}

$null = Assert-Status 422 '/owner/orders' Post $owner (P3Body $p3PetA $p3Slots[0] 0 0) @{'Idempotency-Key'='p3-invalid'}
$null = Assert-Status 422 '/owner/orders' Post $owner (P3Body $p3PetA $p3Slots[0] 2 1) @{'Idempotency-Key'='p3-invalid-reverse'}
$race = P3Race @{token=$owner;key='p3-slot-a';body=(P3Body $p3PetA $p3Slots[0] 0 3)} @{token=$p3Owner2;key='p3-slot-b';body=(P3Body $p3PetC $p3Slots[0] 0 3)}
if (@($race | Where-Object status -eq 201).Count -ne 1 -or @($race | Where-Object { $_.status -eq 409 -and $_.body.code -eq 'SLOT_CONFLICT' }).Count -ne 1) { throw '房位并发冲突结果不正确' }
if ((P3Count 'SELECT COUNT(*) FROM petnest_demo.pn_order') -ne 1 -or (P3Count 'SELECT COUNT(*) FROM petnest_demo.pn_occupancy_night') -ne 3) { throw '房位并发留下额外订单或占用' }
$null = Assert-Status 201 '/owner/orders' Post $owner (P3Body $p3PetB $p3Slots[0] 3 4) @{'Idempotency-Key'='p3-adjacent'}

$race = P3Race @{token=$owner;key='p3-pet-race-a';body=(P3Body $p3PetB $p3Slots[1] 10 13)} @{token=$owner;key='p3-pet-race-b';body=(P3Body $p3PetB $p3Slots[2] 10 13)}
if (@($race | Where-Object status -eq 201).Count -ne 1 -or @($race | Where-Object { $_.status -eq 409 -and $_.body.code -eq 'PET_CONFLICT' }).Count -ne 1) { throw '宠物并发冲突结果不正确' }

$body = P3Body $p3PetA $p3Slots[1] 20 23
$body.ownerId = $p3OwnerId
$booking = Assert-Status 201 '/staff/orders' Post $staff $body @{'Idempotency-Key'='p3-staff-order'}
$blocked = Assert-Status 409 "/staff/inventory/slots/$($p3Slots[1])" Patch $staff @{code='P3-SLOT-2';enabled=$false;roomId=$p3Room;version=0}
if ($blocked.code -ne 'FUTURE_BOOKINGS') { throw '停用未提示未来预订' }
$again = Assert-Status 201 '/staff/orders' Post $staff $body @{'Idempotency-Key'='p3-staff-order'}
if ($booking.id -ne $again.id) { throw '订单重试产生多笔订单' }
$changed = P3Body $p3PetA $p3Slots[2] 20 23; $changed.ownerId = $p3OwnerId
$null = Assert-Status 409 '/staff/orders' Post $staff $changed @{'Idempotency-Key'='p3-staff-order'}
$null = Assert-Status 200 "/owner/orders/$($booking.id)" Get $owner
$null = Assert-Status 404 "/owner/orders/$($booking.id)" Get $p3Owner2
$null = Assert-Status 404 "/owner/orders/$($booking.id)/cancel" Post $p3Owner2 @{version=$booking.version;reason='越权测试'} @{'Idempotency-Key'='p3-cross-owner'}
$null = Assert-Status 409 '/owner/orders' Post $p3Owner2 (P3Body $p3PetC $p3Slots[1] 18 25) @{'Idempotency-Key'='p3-partial-conflict'}
if ((P3Count "SELECT COUNT(*) FROM petnest_demo.pn_occupancy_night WHERE slot_id=$($p3Slots[1]) AND night >= '$(P3Date 18)' AND night < '$(P3Date 25)'") -ne 3) { throw '中途冲突未整单回滚' }
$neighbor = Assert-Status 201 '/owner/orders' Post $owner (P3Body $p3PetB $p3Slots[2] 20 23) @{'Idempotency-Key'='p3-neighbor'}
if ((P3Count "SELECT COUNT(*) FROM petnest_demo.pn_order o JOIN petnest_demo.pn_account a ON a.id=o.creator_id WHERE (o.id=$($booking.id) AND a.username='admin') OR (o.id=$($neighbor.id) AND a.username='user')") -ne 2) { throw '自订和代订经办人不正确' }
$mine = Assert-Status 200 '/owner/orders?page=1&size=50' Get $owner
if (@($mine.items | Where-Object { $_.id -eq $booking.id -or $_.id -eq $neighbor.id }).Count -ne 2) { throw '主人订单列表未包含自订和代订' }
$null = Assert-Status 200 "/owner/orders/$($booking.id)/cancel" Post $owner @{version=$booking.version;reason='测试取消'} @{'Idempotency-Key'='p3-cancel'}
$null = Assert-Status 200 "/owner/orders/$($booking.id)/cancel" Post $owner @{version=$booking.version;reason='测试取消'} @{'Idempotency-Key'='p3-cancel'}
if ((P3Count "SELECT COUNT(*) FROM petnest_demo.pn_occupancy_night WHERE order_id=$($neighbor.id)") -ne 3) { throw '取消影响其他订单占用' }
$null = Assert-Status 201 '/owner/orders' Post $p3Owner2 (P3Body $p3PetC $p3Slots[1] 20 23) @{'Idempotency-Key'='p3-rebook'}
$http = [System.Net.Http.HttpClient]::new()
try {
    $reserve = [System.Net.Http.HttpRequestMessage]::new([System.Net.Http.HttpMethod]::Post,"$uri/owner/orders")
    $reserve.Headers.Authorization = [System.Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer',$owner)
    $reserve.Headers.Add('Idempotency-Key','p3-disable-race')
    $reserve.Content = [System.Net.Http.StringContent]::new(((P3Body $p3PetA $p3Slots[3] 40 43) | ConvertTo-Json -Compress),[Text.Encoding]::UTF8,'application/json')
    $disable = [System.Net.Http.HttpRequestMessage]::new([System.Net.Http.HttpMethod]::Patch,"$uri/staff/inventory/slots/$($p3Slots[3])")
    $disable.Headers.Authorization = [System.Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer',$staff)
    $disable.Content = [System.Net.Http.StringContent]::new((@{code='P3-SLOT-4';enabled=$false;roomId=$p3Room;version=0} | ConvertTo-Json -Compress),[Text.Encoding]::UTF8,'application/json')
    $a = $http.SendAsync($reserve); $b = $http.SendAsync($disable)
    [System.Threading.Tasks.Task]::WaitAll([System.Threading.Tasks.Task[]]@($a,$b))
    $createStatus=[int]$a.Result.StatusCode; $disableStatus=[int]$b.Result.StatusCode
    if (!(($createStatus -eq 201 -and $disableStatus -eq 409) -or ($createStatus -eq 409 -and $disableStatus -eq 200))) { throw "预订与停用竞争异常：$createStatus/$disableStatus" }
} finally { $http.Dispose() }
$null = Assert-Status 204 '/auth/logout' Post $p3Owner2
$null = Assert-Status 204 '/auth/logout' Post $p3Staff2
if ($Browser) {
    $null = Assert-Status 201 '/owner/pets' Post $owner @{name='同名栗子';species='DOG'} @{'Idempotency-Key'='p3-browser-same-a'}
    $null = Assert-Status 201 '/owner/pets' Post $owner @{name='同名栗子';species='DOG'} @{'Idempotency-Key'='p3-browser-same-b'}
    # A2 浏览器停用场景：分别停用房位 / 房间 / 房型，供 p3-browser.js 断言页面不再标可订并显示停用原因。
    $p3A2Type = (Assert-Status 201 '/staff/inventory/room-types' Post $staff @{code='P3-A2-TYPE';name='P3停用房型';active=$true;species=@('DOG')}).id
    $p3A2Room = (Assert-Status 201 '/staff/inventory/rooms' Post $staff @{code='P3-A2-ROOM';name='P3停用房间';active=$true;roomTypeId=$p3A2Type}).id
    $p3A2Slot = (Assert-Status 201 '/staff/inventory/slots' Post $staff @{code='P3-A2-SLOT';enabled=$false;roomId=$p3A2Room}).id
    $p3A2RoomType2 = (Assert-Status 201 '/staff/inventory/room-types' Post $staff @{code='P3-A2-TYPE2';name='P3房型R';active=$true;species=@('DOG')}).id
    $p3A2Room2 = (Assert-Status 201 '/staff/inventory/rooms' Post $staff @{code='P3-A2-ROOM2';name='P3房间R';active=$true;roomTypeId=$p3A2RoomType2}).id
    $p3A2SlotRoom = (Assert-Status 201 '/staff/inventory/slots' Post $staff @{code='P3-A2-SLOT-ROOM';enabled=$true;roomId=$p3A2Room2}).id
    $null = Assert-Status 200 "/staff/inventory/rooms/$p3A2Room2" Patch $staff @{code='P3-A2-ROOM2';name='P3房间R';active=$false;roomTypeId=$p3A2RoomType2}
    $p3A2Type3 = (Assert-Status 201 '/staff/inventory/room-types' Post $staff @{code='P3-A2-TYPE3';name='P3房型T';active=$true;species=@('DOG')}).id
    $p3A2Room3 = (Assert-Status 201 '/staff/inventory/rooms' Post $staff @{code='P3-A2-ROOM3';name='P3房间T';active=$true;roomTypeId=$p3A2Type3}).id
    $p3A2SlotType = (Assert-Status 201 '/staff/inventory/slots' Post $staff @{code='P3-A2-SLOT-TYPE';enabled=$true;roomId=$p3A2Room3}).id
    $null = Assert-Status 200 "/staff/inventory/room-types/$p3A2Type3" Patch $staff @{code='P3-A2-TYPE3';name='P3房型T';active=$false;species=@('DOG')}
}
Write-Output 'PASS: P3 日期、双重并发、预订与停用竞争、事务回滚、幂等、代订归属和取消释放'

# Dot-sourced: uses only the disposable MySQL and Redis instances.
$p5Other=(Assert-Status 200 '/auth/demo/owner' Post '' @{username='user2';password='user123'}).token
$p5Denied=(Assert-Status 200 '/auth/staff/login' Post '' @{username='admin2';password='admin123'}).token
$null=Assert-Status 403 '/staff/care-plans' Get $p5Denied
$p5Pet=(Assert-Status 201 '/owner/pets' Post $owner @{name='P5';species='DOG';restrictions='不跑跳'} @{'Idempotency-Key'='p5-pet'}).id
$p5Type=(Assert-Status 201 '/staff/inventory/room-types' Post $staff @{code='P5';name='P5';active=$true;species=@('DOG')}).id
$null = Assert-Status 200 "/staff/inventory/pricing/room-types/$p5Type" Put $staff @{basePriceCents=10000}
$p5Room=(Assert-Status 201 '/staff/inventory/rooms' Post $staff @{code='P5';name='P5';active=$true;roomTypeId=$p5Type}).id
$p5Slot=(Assert-Status 201 '/staff/inventory/slots' Post $staff @{code='P5';enabled=$true;roomId=$p5Room}).id
$p5Now=[TimeZoneInfo]::ConvertTimeBySystemTimeZoneId([DateTime]::UtcNow,'China Standard Time')
$p5Due=$p5Now.AddSeconds(25)
$p5Plan=(Assert-Status 200 '/staff/care-plans' Post $staff @{name='P5实时验收';items=@(@{code='WATER';label='加水';time=$p5Due.ToString('HH:mm:ss');instruction='核对饮水'},@{code='WALK';label='活动';time=$p5Due.ToString('HH:mm:ss');instruction='按注意事项活动'},@{code='REST';label='休息核对';time=$p5Now.AddHours(1).ToString('HH:mm:ss');instruction='核对休息情况'})}).id
$p5Date=$p5Now.ToString('yyyy-MM-dd')
$p5Order=Assert-Status 201 '/owner/orders' Post $owner @{petId=$p5Pet;slotId=$p5Slot;arrival=$p5Date;departure=$p5Now.AddDays(2).ToString('yyyy-MM-dd')} @{'Idempotency-Key'='p5-order'}
$p5Id=$p5Order.id
$null=Assert-Status 200 ("/staff/orders/$p5Id/care-plan") Put $staff @{version=0;templateId=[long]$p5Plan}
$null=Assert-Status 200 ("/staff/orders/$p5Id/check-in") Post $staff @{version=1} @{'Idempotency-Key'='p5-in'}
$p5Tasks=Assert-Status 200 ("/staff/tasks?orderId=$p5Id&date=$p5Date") Get $staff
if($p5Tasks.Count -ne 3){throw 'P5 check-in must generate three tasks'}
$p5Water=($p5Tasks | Where-Object item_code -eq 'WATER').id
$p5Rest=($p5Tasks | Where-Object item_code -eq 'REST').id
$null=Assert-Status 403 '/staff/tasks/queue' Get $p5Denied
$null=Assert-Status 200 "/staff/tasks/$p5Rest/schedule" Patch $staff @{version=0;cancel=$true;reason='主人取消本次休息核对'}
$null=Assert-Status 409 "/staff/tasks/$p5Rest/schedule" Patch $staff @{version=0;cancel=$true;reason='重复调整'}
$p5File=Join-Path $temp 'p5-photo.png'
[IO.File]::WriteAllBytes($p5File,[Convert]::FromBase64String('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGNgaGAAAAEEAIFw9selAAAAAElFTkSuQmCC'))
$p5Upload=Invoke-WebRequest -Uri "$uri/staff/media" -Method Post -Headers @{Authorization="Bearer $staff"} -Form @{orderId=$p5Id;taskId=$p5Water;file=(Get-Item $p5File)} -SkipHttpErrorCheck
if($p5Upload.StatusCode -ne 200){throw "P5 upload failed: $($p5Upload.StatusCode) $($p5Upload.Content)"}
$p5Media=($p5Upload.Content | ConvertFrom-Json).mediaId
$null=Assert-Status 404 ("/owner/media/$p5Media") Get $owner
Wait-Until 'P5 planned execution time' { [DateTime]::UtcNow -ge [TimeZoneInfo]::ConvertTimeToUtc($p5Due,[TimeZoneInfo]::FindSystemTimeZoneById('China Standard Time')) } 30
$dueTasks=Assert-Status 200 '/staff/tasks/queue' Get $staff
if($p5Water -notin $dueTasks.id -or $p5Rest -in $dueTasks.id){throw 'P5 due queue mismatch'}
$p5Complete=@{version=0;note='已加水';mediaId=$p5Media}
$null=Assert-Status 200 ("/staff/tasks/$p5Water/complete") Post $staff $p5Complete @{'Idempotency-Key'='p5-water'}
$null=Assert-Status 200 ("/staff/tasks/$p5Water/complete") Post $staff $p5Complete @{'Idempotency-Key'='p5-water'}
$null=Assert-Status 404 ("/owner/media/$p5Media") Get $p5Other
$null=Assert-Status 403 ("/staff/media/$p5Media") Get $p5Denied
$p5Image=Invoke-WebRequest -Uri "$uri/owner/media/$p5Media" -Headers @{Authorization="Bearer $owner"} -SkipHttpErrorCheck
if($p5Image.StatusCode -ne 200 -or $p5Image.Headers['Cache-Control'] -notmatch 'no-store'){throw 'P5 authorized media retrieval failed'}
$null=Assert-Status 404 ("/owner/orders/$p5Id/care?date=$p5Date") Get $p5Other
$p5Records=Assert-Status 200 ("/owner/orders/$p5Id/care?date=$p5Date") Get $owner
if($p5Records.Count -ne 1){throw 'P5 duplicate care record'}
$p5Report=(Assert-Status 200 ("/staff/orders/$p5Id/reports") Post $staff @{date=$p5Date} @{'Idempotency-Key'='p5-report'}).id
$p5Drafts=Assert-Status 200 ("/staff/orders/$p5Id/reports?date=$p5Date") Get $staff
$p5Draft=$p5Drafts | Where-Object id -eq $p5Report
if($p5Draft.summary -notmatch '加水' -or $p5Draft.summary -match '活动' -or $p5Draft.source -ne 'LOCAL_TEMPLATE'){throw 'P5 report fabricated facts'}
$p5Private=Assert-Status 200 ("/owner/orders/$p5Id/reports?date=$p5Date") Get $owner
if($p5Private.Count -ne 0){throw 'P5 draft leaked'}
$null=Assert-Status 403 ("/staff/reports/$p5Report/publish") Post $p5Denied @{version=0;summary=$p5Draft.summary} @{'Idempotency-Key'='p5-publish'}
$null=Assert-Status 200 ("/staff/reports/$p5Report/publish") Post $staff @{version=0;summary=$p5Draft.summary} @{'Idempotency-Key'='p5-publish'}
$null=Assert-Status 200 ("/staff/orders/$p5Id/reports") Post $staff @{date=$p5Date} @{'Idempotency-Key'='p5-report-rerun'}
$p5Public=Assert-Status 200 ("/owner/orders/$p5Id/reports?date=$p5Date") Get $owner
if($p5Public.Count -ne 1 -or $p5Public[0].id -ne $p5Report){throw 'P5 rerun replaced publication'}
$null=Assert-Status 204 '/auth/logout' Post $p5Other
$null=Assert-Status 204 '/auth/logout' Post $p5Denied
Write-Output 'PASS: MySQL care generation, photo ownership, completion retry, template evidence, draft privacy and publication.'

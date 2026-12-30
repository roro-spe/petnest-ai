# No external provider calls: demo mode remains explicit and isolated.
$p6Denied=(Assert-Status 200 '/auth/staff/login' Post '' @{username='admin2';password='admin123'}).token
$p6Other=(Assert-Status 200 '/auth/demo/owner' Post '' @{username='user2';password='user123'}).token
$null=Assert-Status 403 '/staff/knowledge' Get $p6Denied
$p6Mode=Assert-Status 200 '/ai/capabilities' Get $owner
if($p6Mode.mode -ne 'demo'){throw 'P6 test must use demo'}
if($p6Mode.chat -ne 'LOCAL_RULES' -or $p6Mode.knowledge -ne 'LOCAL_KEYWORD'){throw "P6 demo capabilities 异常：$($p6Mode | ConvertTo-Json -Compress)"}
$p6Pet=(Assert-Status 201 '/owner/pets' Post $owner @{name='P6';species='DOG';restrictions='避免剧烈跳跃'} @{'Idempotency-Key'='p6-pet'}).id
$p6Type=(Assert-Status 201 '/staff/inventory/room-types' Post $staff @{code='P6';name='P6';active=$true;species=@('DOG')}).id
$p6Room=(Assert-Status 201 '/staff/inventory/rooms' Post $staff @{code='P6';name='P6';active=$true;roomTypeId=$p6Type}).id
$p6Slot=(Assert-Status 201 '/staff/inventory/slots' Post $staff @{code='P6';enabled=$true;roomId=$p6Room}).id
$p6Date=[DateTime]::Today.AddDays(20)
$p6Order=Assert-Status 201 '/owner/orders' Post $owner @{petId=$p6Pet;slotId=$p6Slot;arrival=$p6Date.ToString('yyyy-MM-dd');departure=$p6Date.AddDays(2).ToString('yyyy-MM-dd')} @{'Idempotency-Key'='p6-order'}
$p6Id=$p6Order.id
$null=Assert-Status 403 ("/staff/orders/$p6Id/assessments") Post $p6Denied @{} @{'Idempotency-Key'='p6-denied'}
$p6Assessment=(Assert-Status 200 ("/staff/orders/$p6Id/assessments") Post $staff @{} @{'Idempotency-Key'='p6-assessment'}).id
$p6Again=(Assert-Status 200 ("/staff/orders/$p6Id/assessments") Post $staff @{} @{'Idempotency-Key'='p6-assessment'}).id
if($p6Again -ne $p6Assessment){throw 'P6 assessment retry duplicated'}
$null=Assert-Status 200 ("/staff/assessments/$p6Assessment/review") Post $staff @{version=0;summary='店员核对禁忌后采用'} @{'Idempotency-Key'='p6-review'}
$p6Unchanged=Assert-Status 200 ("/owner/orders/$p6Id") Get $owner
if($p6Unchanged.status -ne 'RESERVED' -or $p6Unchanged.version -ne 0){throw 'P6 review must not check in or change plan'}
$p6Chat=Assert-Status 200 '/owner/chat/messages' Post $owner @{message='如何退订？'} @{'Idempotency-Key'='p6-chat'}
if($p6Chat.source -ne 'LOCAL_RULES' -or $p6Chat.citations.Count -eq 0){throw 'P6 local chat must cite policy'}
$null=Assert-Status 404 ("/owner/chat/sessions/$($p6Chat.conversationId)") Get $p6Other
$null=Assert-Status 404 '/owner/chat/tools/readMyOrder' Post $p6Other @{orderId=$p6Id;ownerId='1'}
$null=Assert-Status 422 '/owner/chat/tools/cancelOrder' Post $owner @{orderId=$p6Id}
# Dify 已按用户决定移除；原回调路径不提供匿名访问（未认证 401）。
$null=Assert-Status 401 '/integrations/dify/tools/readMyOrder' Post '' @{orderId=$p6Id}
$p6Needs=Assert-Status 200 '/owner/chat/messages' Post $owner @{message='大型犬房';petId=$p6Pet} @{'Idempotency-Key'='p6-needs-dates'}
if($p6Needs.answer.result.needs -notcontains 'arrival'){throw 'P6 room question must ask for missing dates'}
$p6Fresh=Assert-Status 200 '/owner/chat/messages' Post $owner @{conversationId=$p6Needs.conversationId;message=($p6Date.ToString('yyyy-MM-dd')+' 至 '+$p6Date.AddDays(2).ToString('yyyy-MM-dd'))} @{'Idempotency-Key'='p6-fresh'}
if($p6Fresh.answer.result.Count -ne 0){throw 'P6 chat must query live booking occupancy'}
$p6Update=Assert-Status 200 '/staff/knowledge' Post $staff @{code='cancellation';title='预约取消';content='实际入住之前，可在我的订单取消有效预订。最新版本：店员可协助核对。';version=1}
$p6Hits=Assert-Status 200 '/staff/knowledge/search?query=%E9%80%80%E8%AE%A2' Get $staff
if(@($p6Hits.citations | Where-Object document -eq 'cancellation')[0].version -ne 2){throw 'P6 knowledge replacement not active'}
$p6NoHit=Assert-Status 200 '/staff/knowledge/search?query=%E7%81%AB%E6%98%9F%E5%A4%A9%E6%B0%94' Get $staff
if($p6NoHit.citations.Count -ne 0){throw 'P6 no-evidence query must not invent policy'}
if($CheckCare){
    $p6Manual=(Assert-Status 200 ("/staff/orders/$p5Id/reports/manual") Post $staff @{date=$p5Date;summary='人工核对加水记录，其他任务仍待处理'} @{'Idempotency-Key'='p6-manual-report'}).id
    $p6ManualAgain=(Assert-Status 200 ("/staff/orders/$p5Id/reports/manual") Post $staff @{date=$p5Date;summary='人工核对加水记录，其他任务仍待处理'} @{'Idempotency-Key'='p6-manual-report'}).id
    if($p6Manual -ne $p6ManualAgain){throw 'P6 manual report retry duplicated'}
    $p6Private=Assert-Status 200 ("/owner/orders/$p5Id/reports?date=$p5Date") Get $owner
    if(@($p6Private|Where-Object id -eq $p6Manual).Count){throw 'P6 manual draft leaked'}
    $null=Assert-Status 200 ("/staff/reports/$p6Manual/publish") Post $staff @{version=0;summary='人工核对加水记录，其他任务仍待处理'} @{'Idempotency-Key'='p6-manual-publish'}
}
# 注销本脚本额外创建的对照会话，避免影响 Test-P1Local 末尾的 Redis 会话数断言。
$null=Assert-Status 204 '/auth/logout' Post $p6Denied
$null=Assert-Status 204 '/auth/logout' Post $p6Other
Write-Output 'PASS: MySQL assessment idempotency/review, RBAC, cited policies, replacement, conversation isolation, live inventory and read-only tools.'

# Restart compensation and checkout after optional browser review.
$p5BeforePublication=(Assert-Status 200 ("/owner/orders/$p5Id/reports?date=$p5Date") Get $owner)[0].id
Stop-Process -Id $app.Id
$app.WaitForExit()
$app=Start-App 'p5-restart-live'
$p5After=Assert-Status 200 ("/staff/tasks?orderId=$p5Id&date=$p5Date") Get $staff
if($p5After.Count -ne 3){throw 'P5 restart duplicated or lost tasks'}
$p5Version=(Assert-Status 200 ("/staff/orders/$p5Id") Get $staff).version
$null=Assert-Status 200 ("/staff/orders/$p5Id/check-out") Post $staff @{version=$p5Version} @{'Idempotency-Key'='p5-out'}
$null=Assert-Status 200 ("/staff/orders/$p5Id/check-out") Post $staff @{version=$p5Version} @{'Idempotency-Key'='p5-out'}
$p5Closed=Assert-Status 200 ("/staff/tasks?orderId=$p5Id&date=$p5Date") Get $staff
if(@($p5Closed | Where-Object status -in @('PENDING','NEEDS_REVIEW')).Count -ne 0){throw 'P5 checkout left pending tasks'}
Stop-Process -Id $app.Id
$app.WaitForExit()
$app=Start-App 'p5-restart-closed'
Wait-Until 'P5 checkout report compensation' {
    $state=& $mysql --no-defaults -h 127.0.0.1 -P $DbPort -u root -N -e "SELECT state FROM petnest_demo.pn_work_item WHERE order_id=$p5Id AND job_type='REPORT_CHECKOUT';"
    $state -eq 'DONE'
} 20
$p5Final=Assert-Status 200 ("/staff/tasks?orderId=$p5Id&date=$p5Date") Get $staff
if($p5Final.Count -ne 3 -or @($p5Final | Where-Object status -in @('PENDING','NEEDS_REVIEW')).Count){throw 'P5 restart generated tasks after checkout'}
$p5Publication=Assert-Status 200 ("/owner/orders/$p5Id/reports?date=$p5Date") Get $owner
if($p5Publication.Count -ne 1 -or $p5Publication[0].id -ne $p5BeforePublication){throw 'P5 checkout compensation removed publication'}
Write-Output 'PASS: MySQL live restart, checkout closes pending tasks, closed restart and report compensation preserve publication.'

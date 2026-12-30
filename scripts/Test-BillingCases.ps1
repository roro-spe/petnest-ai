function Assert-BillValue($label, $actual, $expected) {
    if ($actual -ne $expected) { throw "$($label): expected $expected, received $actual" }
}
function Read-BillDb($query) {
    $value = & $mysql --no-defaults -h 127.0.0.1 -P $DbPort -u root -N -e $query
    if ($LASTEXITCODE -ne 0) { throw 'MySQL billing verification query failed.' }
    return $value
}

$todayShanghai = [TimeZoneInfo]::ConvertTimeBySystemTimeZoneId([DateTime]::UtcNow, 'China Standard Time').Date
$arrival = $todayShanghai.AddDays(4).ToString('yyyy-MM-dd')
$departure = $todayShanghai.AddDays(6).ToString('yyyy-MM-dd')
$extendedDeparture = $todayShanghai.AddDays(7).ToString('yyyy-MM-dd')
$billOtherOwner = (Assert-Status 200 '/auth/demo/owner' Post '' @{username='user2';password='user123'}).token
$billRestrictedStaff = (Assert-Status 200 '/auth/staff/login' Post '' @{username='admin2';password='admin123'}).token
$billType = (Assert-Status 201 '/staff/inventory/room-types' Post $staff @{code='QA-BILL';name='验收计价';active=$true;species=@('DOG')}).id
$billRoom = (Assert-Status 201 '/staff/inventory/rooms' Post $staff @{code='QA-BILL-R';name='验收房间';active=$true;roomTypeId=$billType}).id
$billSlot = (Assert-Status 201 '/staff/inventory/slots' Post $staff @{code='QA-BILL-S';enabled=$true;roomId=$billRoom}).id
$billPet = (Assert-Status 201 '/owner/pets' Post $owner @{name='费用验收犬';species='DOG'} @{'Idempotency-Key'='qa-bill-pet'}).id
$qaOrderData = @{petId=$billPet;slotId=$billSlot;arrival=$arrival;departure=$departure}
$quoteArgs = "quote?slotId=$billSlot&arrival=$arrival&departure=$departure"
$unpricedResult = Assert-Status 422 "/owner/$quoteArgs" Get $owner
Assert-BillValue 'Missing price quote status' $unpricedResult.code 'PRICE_NOT_CONFIGURED'
$null = Assert-Status 403 "/staff/inventory/pricing/room-types/$billType" Put $billRestrictedStaff @{basePriceCents=10000}
$null = Assert-Status 200 "/staff/inventory/pricing/room-types/$billType" Put $staff @{basePriceCents=10000}
$null = Assert-Status 201 '/staff/inventory/pricing/service-fees' Post $staff @{code='QA-BILL-F';name='验收一次性服务费';priceCents=2000;active=$true}
$quoteAdmin = Assert-Status 200 "/staff/$quoteArgs" Get $staff
$quoteOwner = Assert-Status 200 "/owner/$quoteArgs" Get $owner
Assert-BillValue 'Staff quote' $quoteAdmin.totalCents 22000
Assert-BillValue 'Owner quote' $quoteOwner.totalCents 22000
$billingOrder = Assert-Status 201 '/owner/orders' Post $owner $qaOrderData @{'Idempotency-Key'='qa-bill-order'}
$billingId = $billingOrder.id
$ownerBill = "/owner/orders/$billingId"
$staffBill = "/staff/orders/$billingId"
$null = Assert-Status 404 "$ownerBill/bill" Get $billOtherOwner
$null = Assert-Status 403 "$staffBill/bill" Get $billRestrictedStaff
$null = Assert-Status 200 "/staff/inventory/pricing/room-types/$billType" Put $staff @{basePriceCents=13000}
$billSnapshot = Assert-Status 200 "$staffBill/bill" Get $staff
Assert-BillValue 'Original total after price change' $billSnapshot.totalCents 22000
Assert-BillValue 'Original night snapshots' $billSnapshot.nightly.Count 2
Assert-BillValue 'Fixed fee snapshot' $billSnapshot.serviceFeeCents 2000
Write-Output 'PASS BILL-01: staff and owner quotation, unpriced validation, scope and immutable price snapshot (22000 cents).'

$wrongAmount = Assert-Status 422 "$ownerBill/pay" Post $owner @{amountCents=21999;note='金额验证'} @{'Idempotency-Key'='qa-bill-wrong'}
Assert-BillValue 'Wrong payment amount response' $wrongAmount.code 'AMOUNT_MISMATCH'
Assert-BillValue 'Failed payment transaction count' (Read-BillDb "SELECT COUNT(*) FROM petnest_demo.pn_payment_transaction WHERE order_id=$billingId") '0'
$payBody = @{amountCents=22000;note='模拟主人收款'}
$payHeaders = @{'Idempotency-Key'='qa-bill-owner-pay'}
$null = Assert-Status 200 "$ownerBill/pay" Post $owner $payBody $payHeaders
$null = Assert-Status 200 "$ownerBill/pay" Post $owner $payBody $payHeaders
$paymentSnapshot = Assert-Status 200 "$staffBill/bill" Get $staff
Assert-BillValue 'Paid staff snapshot' $paymentSnapshot.paidCents 22000
Assert-BillValue 'Paid status' $paymentSnapshot.paymentStatus PAID
Assert-BillValue 'Unique payment' $paymentSnapshot.transactions.Count 1
Write-Output 'PASS BILL-02: owner payment, amount rejection, idempotent retry and staff ledger synchronization.'

$extendBody = @{version=$billingOrder.version;newDeparture=$extendedDeparture;note='模拟员工续住'}
$extendHeaders = @{'Idempotency-Key'='qa-bill-staff-extend'}
$null = Assert-Status 200 "$staffBill/extend" Post $staff $extendBody $extendHeaders
$null = Assert-Status 200 "$staffBill/extend" Post $staff $extendBody $extendHeaders
$extended = Assert-Status 200 "$ownerBill/bill" Get $owner
Assert-BillValue 'Extended total' $extended.totalCents 35000
Assert-BillValue 'Fixed fee retained' $extended.serviceFeeCents 2000
Assert-BillValue 'One additional charge' $extended.outstandingCents 13000
Assert-BillValue 'Unique extension' $extended.changes.Count 1
Assert-BillValue 'Three priced nights' $extended.nightly.Count 3
$staffPayment = Assert-Status 200 "$staffBill/pay" Post $staff @{amountCents=13000;note='模拟门店补款'} @{'Idempotency-Key'='qa-bill-staff-pay'}
Assert-BillValue 'Staff supplementary paid amount' $staffPayment.paidCents 35000
Assert-BillValue 'No outstanding after supplement' $staffPayment.outstandingCents 0
Write-Output 'PASS BILL-03: staff extension, owner quote difference, no repeated fixed fee, extension retry and staff collecting balance.'

$pre = Assert-Status 200 "$ownerBill/refund-preview" Get $owner
Assert-BillValue 'Full refund preview' $pre.refundCents 35000
$orderReduced = Assert-Status 200 $ownerBill Get $owner
$cancelBody = @{version=$orderReduced.version;reason='验收取消退款'}
$cancelHeaders = @{'Idempotency-Key'='qa-bill-owner-cancel'}
$null = Assert-Status 200 "$ownerBill/cancel" Post $owner $cancelBody $cancelHeaders
$null = Assert-Status 200 "$ownerBill/cancel" Post $owner $cancelBody $cancelHeaders
$cancelled = Assert-Status 200 "$staffBill/bill" Get $staff
Assert-BillValue 'Cancelled status' $cancelled.status CANCELLED
Assert-BillValue 'Refunded cents' $cancelled.refundedCents 35000
Assert-BillValue 'No outstanding on cancellation' $cancelled.outstandingCents 0
Assert-BillValue 'One persisted refund' (Read-BillDb "SELECT COUNT(*) FROM petnest_demo.pn_payment_transaction WHERE order_id=$billingId AND txn_type='REFUND' AND provider='MOCK'") '1'
Assert-BillValue 'Cancellation releases nights' (Read-BillDb "SELECT COUNT(*) FROM petnest_demo.pn_occupancy_night WHERE order_id=$billingId") '0'
$csv = Invoke-WebRequest -Uri "$uri$staffBill/bill/export" -Headers @{Authorization="Bearer $staff"} -SkipHttpErrorCheck
if ($csv.StatusCode -ne 200 -or $csv.Headers['Content-Type'] -notmatch 'text/csv' -or $csv.Content -notmatch '350\.00') {
    throw "Billing CSV did not expose the final amount (status $($csv.StatusCode))."
}
$null = Assert-Status 204 '/auth/logout' Post $billOtherOwner
$null = Assert-Status 204 '/auth/logout' Post $billRestrictedStaff
Write-Output 'PASS BILL-04: correct refund preview, idempotent cancellation, one MySQL refund, released nights and final CSV.'

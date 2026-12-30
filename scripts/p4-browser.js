async page => {
  const fs = require('fs')
  const scene = JSON.parse(fs.readFileSync('p4-browser-scene.json', 'utf8').replace(/^\uFEFF/, ''))
  page.setDefaultTimeout(15000)
  await page.setViewportSize({ width: 1366, height: 900 })
  await page.goto('http://127.0.0.1:28083/')
  await page.getByLabel('员工账号').fill('admin')
  await page.getByPlaceholder('密码').fill('admin123')
  const [staffLogin] = await Promise.all([
    page.waitForResponse(r => r.url().endsWith('/auth/staff/login') && r.request().method() === 'POST'),
    page.getByRole('button', { name: '登录', exact: true }).click()
  ])
  if (staffLogin.status() !== 200) throw Error('Admin login failed: ' + staffLogin.status())

  await page.getByRole('navigation', { name: '员工菜单' }).getByRole('link', { name: '预订与房态' }).click()
  const section = page.locator('section.booking')
  const orderRow = id => section.locator('[data-order-id="' + id + '"]')
  const calendarRow = () => section.locator('[data-slot-code="' + scene.slotCode + '"]')
  const waitStatus = async (id, status) => { await orderRow(id).filter({ hasText: status }).waitFor() }
  const refreshOrders = async () => {
    const [response] = await Promise.all([
      page.waitForResponse(r => r.url().includes('/staff/orders?') && r.request().method() === 'GET' && r.status() === 200),
      section.getByRole('button', { name: '刷新订单' }).click()
    ])
    if (response.status() !== 200) throw Error('Order refresh failed: ' + response.status())
  }
  const showCalendar = async () => {
    const [response] = await Promise.all([
      page.waitForResponse(r => r.url().includes('/staff/calendar?') && r.request().method() === 'GET'),
      section.getByRole('button', { name: '查看房态' }).click()
    ])
    if (response.status() !== 200) throw Error('Calendar refresh failed: ' + response.status())
  }

  await section.getByRole('button', { name: '刷新订单' }).waitFor()
  await refreshOrders()
  await waitStatus(scene.firstOrderId, '寄养中')
  await section.getByLabel('起始日期').fill(scene.arrival)
  await section.getByLabel('截止日期').fill(scene.departure)
  await showCalendar()
  await calendarRow().filter({ hasText: '在住' }).waitFor()

  // A2 停用场景：场景提供 disabledSlotCode / disabledReason 时，页面不再标可订并显示停用原因。
  if (scene.disabledSlotCode) {
    const disabledRow = section.locator(`[data-slot-code="${scene.disabledSlotCode}"]`)
    await disabledRow.waitFor()
    const reasonLabel = scene.disabledReason === 'SLOT_DISABLED' ? '房位停用'
      : scene.disabledReason === 'ROOM_DISABLED' ? '房间停用'
      : scene.disabledReason === 'ROOM_TYPE_DISABLED' ? '房型停用' : '已停用'
    const chips = disabledRow.locator('[data-state="DISABLED"]')
    const chipCount = await chips.count()
    if (chipCount === 0) throw Error(`停用房位 ${scene.disabledSlotCode} 未标已停用`)
    await chips.nth(0).filter({ hasText: reasonLabel }).waitFor()
    for (let i = 1; i < chipCount; i++) {
      await chips.nth(i).filter({ hasText: '已停用' }).waitFor()
    }
  }

  const ownerContext = await page.context().browser().newContext({ viewport: { width: 390, height: 844 } })
  const owner = await ownerContext.newPage()
  owner.setDefaultTimeout(15000)
  try {
    await owner.goto('http://127.0.0.1:28084/')
    await owner.locator('uni-input input').first().fill('user')
    await owner.locator('uni-input input[type=password]').fill('user123')
    await owner.getByText('登录本地演示', { exact: true }).click()
    await owner.locator('[data-shortcut=orders]').click()
    const ownerBooking = owner.locator('.booking')
    const ownerRow = orderNo => ownerBooking.locator('.order').filter({ hasText: orderNo })
    const refreshOwnerOrders = async () => {
      const [response] = await Promise.all([
        owner.waitForResponse(r => r.url().includes('/owner/orders?') && r.request().method() === 'GET' && r.status() === 200),
        ownerBooking.getByText('刷新订单', { exact: true }).click()
      ])
      if (response.status() !== 200) throw Error('Owner order refresh failed: ' + response.status())
    }
    await ownerRow(scene.firstOrderNo).filter({ hasText: '寄养中' }).waitFor()

    // Checkout through the admin page; the owner's independent context sees the same transition after refresh.
    const [checkout] = await Promise.all([
      page.waitForResponse(r => r.url().endsWith(`/staff/orders/${scene.firstOrderId}/check-out`) && r.request().method() === 'POST'),
      orderRow(scene.firstOrderId).getByRole('button', { name: '办理离店' }).click()
    ])
    if (checkout.status() !== 200) throw Error('Browser checkout failed: ' + await checkout.text())
    await waitStatus(scene.firstOrderId, '已离店')
    await calendarRow().filter({ hasText: '待清洁' }).waitFor()
    const cleanButton = calendarRow().getByRole('button', { name: /确认清洁消毒/ })
    await cleanButton.waitFor()
    await refreshOwnerOrders()
    await ownerRow(scene.firstOrderNo).filter({ hasText: '已离店' }).waitFor()

    // The slot is now free for a new booking today; create the adjacent order in the admin booking form.
    await section.getByRole('button', { name: '新建代订' }).click()
    const drawer = page.getByRole('dialog', { name: '新建代订' })
    await drawer.getByLabel('主人姓名或完整账号').fill('user')
    const [ownersResponse] = await Promise.all([
      page.waitForResponse(r => r.url().includes('/staff/owners?') && r.request().method() === 'GET' && r.status() === 200),
      drawer.getByRole('button', { name: '搜索主人' }).click()
    ])
    if (ownersResponse.status() !== 200) throw Error('Owner search failed: ' + ownersResponse.status())
    const ownerSelect = drawer.locator('select').nth(0)
    await ownerSelect.locator(`option[value="${scene.ownerId}"]`).waitFor({ state: 'attached' })
    await ownerSelect.selectOption(scene.ownerId)
    const petSelect = drawer.locator('select').nth(1)
    await petSelect.locator(`option[value="${scene.petId}"]`).waitFor({ state: 'attached' })
    await petSelect.selectOption(scene.petId)
    await drawer.getByLabel('入住日期').fill(scene.arrival)
    await drawer.getByLabel('离店日期').fill(scene.departure)
    const [availability] = await Promise.all([
      page.waitForResponse(r => r.url().includes('/staff/availability?') && r.request().method() === 'GET'),
      drawer.getByRole('button', { name: '查询可售房位' }).click()
    ])
    if (availability.status() !== 200) throw Error('Availability query failed: ' + availability.status())
    const slotSelect = drawer.locator('select').nth(2)
    await slotSelect.locator(`option[value="${scene.slotId}"]`).waitFor({ state: 'attached' })
    await slotSelect.selectOption(scene.slotId)
    const [bookResponse] = await Promise.all([
      page.waitForResponse(r => r.url().endsWith('/staff/orders') && r.request().method() === 'POST'),
      drawer.getByRole('button', { name: '代主人预订' }).click()
    ])
    if (bookResponse.status() !== 201) throw Error('Browser booking failed: ' + await bookResponse.text())
    const secondOrder = await bookResponse.json()
    const secondId = String(secondOrder.id)
    const secondNo = secondOrder.orderNo
    await orderRow(secondId).waitFor()
    await calendarRow().filter({ hasText: '待清洁' }).waitFor()
    await refreshOwnerOrders()
    await ownerRow(secondNo).filter({ hasText: '待入住' }).waitFor()

    // Before cleaning, the next check-in must be rejected and its retry key retained by the page.
    const [blocked, blockedRequest] = await Promise.all([
      page.waitForResponse(r => r.url().endsWith(`/staff/orders/${secondId}/check-in`) && r.request().method() === 'POST'),
      page.waitForRequest(r => r.url().endsWith(`/staff/orders/${secondId}/check-in`) && r.method() === 'POST'),
      orderRow(secondId).getByRole('button', { name: '办理入住' }).click()
    ])
    if (blocked.status() !== 409 || (await blocked.json()).code !== 'CLEANING_REQUIRED') {
      throw Error('Expected CLEANING_REQUIRED before cleaning, got ' + blocked.status())
    }
    await section.getByRole('alert').filter({ hasText: '请先完成上一单清洁消毒' }).waitFor()
    await waitStatus(secondId, '待入住')
    await calendarRow().filter({ hasText: '待清洁' }).waitFor()
    const blockedKey = await blockedRequest.headerValue('idempotency-key')
    await refreshOwnerOrders()
    await ownerRow(secondNo).filter({ hasText: '待入住' }).waitFor()

    // Confirm cleaning under the slot's current version and capture the exact idempotent request.
    page.once('dialog', dialog => dialog.accept())
    const cleanResponsePromise = page.waitForResponse(r => r.url().includes(`/staff/slots/${scene.slotId}/confirm-cleaning`) && r.request().method() === 'POST')
    const cleanRequestPromise = page.waitForRequest(r => r.url().includes(`/staff/slots/${scene.slotId}/confirm-cleaning`) && r.method() === 'POST')
    const [cleanResponse, cleanRequest] = await Promise.all([cleanResponsePromise, cleanRequestPromise, cleanButton.click()])
    if (cleanResponse.status() !== 200) throw Error('Browser cleaning failed: ' + await cleanResponse.text())
    const cleanBody = cleanRequest.postData()
    const cleanAuthorization = await cleanRequest.headerValue('authorization')
    const cleanKey = await cleanRequest.headerValue('idempotency-key')
    if (!cleanBody || !cleanAuthorization || !cleanKey) throw Error('Could not capture the cleaning request for replay')
    await calendarRow().filter({ hasText: '已就绪' }).waitFor()

    // Retry the same next-order check-in; the page must reuse its pending key and now succeed.
    const [checkedIn, checkedInRequest] = await Promise.all([
      page.waitForResponse(r => r.url().endsWith(`/staff/orders/${secondId}/check-in`) && r.request().method() === 'POST'),
      page.waitForRequest(r => r.url().endsWith(`/staff/orders/${secondId}/check-in`) && r.method() === 'POST'),
      orderRow(secondId).getByRole('button', { name: '办理入住' }).click()
    ])
    if (checkedIn.status() !== 200) throw Error('Check-in after cleaning failed: ' + await checkedIn.text())
    if (await checkedInRequest.headerValue('idempotency-key') !== blockedKey) throw Error('Check-in retry did not reuse the pending idempotency key')
    await waitStatus(secondId, '寄养中')
    await calendarRow().filter({ hasText: '在住' }).waitFor()
    await refreshOwnerOrders()
    await ownerRow(secondNo).filter({ hasText: '寄养中' }).waitFor()
    await ownerRow(scene.firstOrderNo).filter({ hasText: '已离店' }).waitFor()

    // Replaying the old cleaning request after the new check-in must be a no-op, not clear OCCUPIED.
    const replay = await page.evaluate(async ({ url, body, authorization, key }) => {
      const response = await fetch(url, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', Authorization: authorization, 'Idempotency-Key': key },
        body
      })
      return { status: response.status, text: await response.text() }
    }, { url: cleanRequest.url(), body: cleanBody, authorization: cleanAuthorization, key: cleanKey })
    if (replay.status !== 200) throw Error('Old cleaning request replay failed: ' + replay.status + ' ' + replay.text)
    const stale = await page.evaluate(async ({ url, body, authorization, key }) => {
      const response = await fetch(url, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', Authorization: authorization, 'Idempotency-Key': key },
        body
      })
      return { status: response.status, text: await response.text() }
    }, { url: cleanRequest.url(), body: cleanBody, authorization: cleanAuthorization, key: 'p4-browser-old-' + Date.now() })
    if (stale.status !== 409 || JSON.parse(stale.text).code !== 'STALE_CLEANING') {
      throw Error('Expected STALE_CLEANING for an old cleaning request with a new key, got ' + stale.status)
    }
    await refreshOrders()
    await waitStatus(secondId, '寄养中')
    await waitStatus(scene.firstOrderId, '已离店')
    await showCalendar()
    await calendarRow().filter({ hasText: '在住' }).waitFor()
    if (await section.getByRole('button', { name: /确认清洁消毒/ }).count() !== 0) {
      throw Error('Old cleaning replay exposed a cleaning action after the new check-in')
    }
    await refreshOwnerOrders()
    await ownerRow(secondNo).filter({ hasText: '寄养中' }).waitFor()
    await ownerRow(scene.firstOrderNo).filter({ hasText: '已离店' }).waitFor()

    await owner.locator('.owner-nav [data-tab=profile]').click()
    const [ownerLogout] = await Promise.all([
      owner.waitForResponse(r => r.url().endsWith('/auth/logout') && r.request().method() === 'POST'),
      owner.getByText('退出', { exact: true }).click()
    ])
    if (ownerLogout.status() !== 204) throw Error('Owner logout failed: ' + ownerLogout.status())
  } catch (e) {
    try { console.error('Owner page:', await owner.locator('body').innerText()) } catch {}
    throw e
  } finally {
    await ownerContext.close()
  }

  const [staffLogout] = await Promise.all([
    page.waitForResponse(r => r.url().endsWith('/auth/logout') && r.request().method() === 'POST'),
    page.getByRole('button', { name: '退出', exact: true }).click()
  ])
  if (staffLogout.status() !== 204) throw Error('Admin logout failed: ' + staffLogout.status())
  return 'PASS: V16 checkout, cleaning gate, retry and stale clean replay across staff and owner browsers'
}


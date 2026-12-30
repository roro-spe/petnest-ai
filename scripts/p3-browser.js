async page => {
  page.setDefaultTimeout(12000)
  await page.setViewportSize({ width: 1366, height: 900 })
  const shanghaiNow = Date.now() + 8 * 3600000
  const day = offset => new Date(shanghaiNow + offset * 86400000).toISOString().slice(0, 10)
  await page.goto('http://127.0.0.1:28083/')
  await page.getByLabel('员工账号').fill('admin')
  await page.getByPlaceholder('密码').fill('admin123')
  await page.getByRole('button', { name:'登录', exact:true }).click()
  const menu = page.getByRole('navigation', { name: '员工菜单' })
  await page.getByRole('heading', { name: '门店运营概览' }).waitFor()
  await page.locator('.overview-table tbody tr').first().waitFor()
  await page.screenshot({ path: 'reference-admin-home.png' })
  await menu.getByRole('link', { name: '预订与房态' }).click()
  const section = page.locator('section.booking')
  await section.getByRole('button', { name: '新建代订' }).click()
  const drawer = page.getByRole('dialog', { name: '新建代订' })
  await drawer.getByLabel('主人姓名或完整账号').fill('user')
  await Promise.all([page.waitForResponse(r => r.url().includes('/staff/owners?') && r.status()===200), drawer.getByRole('button',{name:'搜索主人'}).click()])
  const owner = drawer.locator('select').nth(0)
  await owner.locator('option').nth(1).waitFor({ state:'attached' })
  await owner.selectOption(await owner.locator('option').nth(1).getAttribute('value'))
  const pet = drawer.locator('select').nth(1)
  await pet.locator('option').filter({hasText:'P3-A'}).waitFor({state:'attached'})
  await pet.selectOption(await pet.locator('option').filter({hasText:'P3-A'}).getAttribute('value'))
  await drawer.getByLabel('入住日期').fill(day(60))
  await drawer.getByLabel('离店日期').fill(day(63))
  await drawer.getByRole('button',{name:'查询可售房位'}).click()
  const slot = drawer.locator('select').nth(2)
  await slot.locator('option').filter({hasText:'P3-SLOT-1'}).waitFor({state:'attached'})
  await slot.selectOption(await slot.locator('option').filter({hasText:'P3-SLOT-1'}).getAttribute('value'))
  const [response] = await Promise.all([page.waitForResponse(r => r.url().endsWith('/staff/orders') && r.request().method()==='POST'), drawer.getByRole('button',{name:'代主人预订'}).click()])
  if (response.status() !== 201) throw Error('代订失败: '+response.status())
  const order = await response.json()
  await drawer.waitFor({ state: 'hidden' })
  await section.getByLabel('起始日期').fill(day(60))
  await section.getByLabel('截止日期').fill(day(64))
  const room = code => section.locator(`[data-slot-code="${code}"]`)
  const assertNights = async (code, expected) => {
    const [response] = await Promise.all([
      page.waitForResponse(r => {
        const url = new URL(r.url())
        return url.pathname.endsWith('/staff/calendar') && url.searchParams.get('from') === day(60)
          && url.searchParams.get('to') === day(64) && r.status() === 200
      }),
      section.getByRole('button', { name: '查看房态' }).click()
    ])
    const slot = (await response.json()).find(item => item.slotCode === code)
    if (slot?.dates.map(day => day.status).join() !== expected.join()) {
      throw Error(`房态 API 与订单不一致 (${code})：${JSON.stringify(slot?.dates)}`)
    }
    const cells = room(code).locator('td').filter({ has: page.locator('[data-state="RESERVED"], [data-state="AVAILABLE"]') })
    for (const [index, state] of expected.entries()) {
      await cells.nth(index).locator(`[data-state="${state}"]`).waitFor()
    }
  }
  const reservedNights = ['RESERVED', 'RESERVED', 'RESERVED', 'AVAILABLE']
  await assertNights(order.slotCode, reservedNights)

  // A2 停用场景：房位/房间/房型三级停用后，日历不再标可订，并显示对应停用原因。
  const a2Disabled = [
    { code: 'P3-A2-SLOT', reason: 'SLOT_DISABLED', label: '房位停用' },
    { code: 'P3-A2-SLOT-ROOM', reason: 'ROOM_DISABLED', label: '房间停用' },
    { code: 'P3-A2-SLOT-TYPE', reason: 'ROOM_TYPE_DISABLED', label: '房型停用' }
  ]
  const [a2Response] = await Promise.all([
    page.waitForResponse(r => {
      const url = new URL(r.url())
      return url.pathname.endsWith('/staff/calendar') && r.status() === 200
    }),
    section.getByRole('button', { name: '查看房态' }).click()
  ])
  const a2Calendar = await a2Response.json()
  for (const item of a2Disabled) {
    const row = a2Calendar.find(entry => entry.slotCode === item.code)
    if (!row) throw Error(`日历缺少停用房位 ${item.code}`)
    if (row.salesEnabled !== false) throw Error(`停用房位 ${item.code} 仍标可订`)
    if (row.disabledReason !== item.reason) throw Error(`停用房位 ${item.code} 停用原因不正确：${row.disabledReason}`)
    const domRow = section.locator(`[data-slot-code="${item.code}"]`)
    const chips = domRow.locator('[data-state="DISABLED"]')
    const chipCount = await chips.count()
    if (chipCount < 2) throw Error(`停用房位 ${item.code} 未在现场状态与日期格标为已停用`)
    await chips.nth(0).filter({ hasText: item.label }).waitFor()
    for (let i = 1; i < chipCount; i++) {
      await chips.nth(i).filter({ hasText: '已停用' }).waitFor()
    }
  }

  const ownerContext = await page.context().browser().newContext({ viewport: { width: 390, height: 844 } })
  try {
    const ownerPage = await ownerContext.newPage()
    ownerPage.setDefaultTimeout(12000)
    await ownerPage.goto('http://127.0.0.1:28084/')
    await ownerPage.locator('uni-input input').first().fill('user')
    await ownerPage.locator('uni-input input[type=password]').fill('user123')
    await ownerPage.getByText('登录本地演示', { exact: true }).click()
    const nav = ownerPage.locator('.owner-nav')
    await ownerPage.locator('[data-shortcut=orders]').click()
    const booking = ownerPage.locator('.booking')
    await booking.locator('[data-booking-view=orders]').waitFor()
    const orderRow = booking.locator('.order').filter({ hasText: order.orderNo })
    await orderRow.waitFor()
    await booking.getByText('预订寄养', { exact: true }).click()

    const petChoice = booking.getByRole('combobox', { name: '预约宠物' })
    const namesakes = petChoice.locator('option').filter({ hasText: '同名栗子' })
    await namesakes.last().waitFor({ state: 'attached' })
    const labels = await namesakes.allTextContents()
    if (labels.length !== 2 || labels[0] === labels[1] || !labels.every(label => label.includes('编号'))) {
      throw Error('同名宠物选项未显示独立档案编号')
    }
    const petId = await namesakes.last().getAttribute('value')
    await petChoice.selectOption(petId)
    await booking.locator('.booking-dates input').nth(0).fill(day(60))
    await booking.locator('.booking-dates input').nth(1).fill(day(63))
    const [availability] = await Promise.all([
      ownerPage.waitForResponse(r => r.url().includes('/owner/availability?')),
      booking.getByText('查询可用房位', { exact: true }).click()
    ])
    if (availability.status() !== 200 || new URL(availability.url()).searchParams.get('petId') !== petId) {
      throw Error('主人端查房使用了错误的宠物编号')
    }
    await booking.locator('.slot-choice').filter({ hasText: 'A01' }).click()
    const [selfBooking] = await Promise.all([
      ownerPage.waitForResponse(r => r.url().endsWith('/owner/orders') && r.request().method() === 'POST'),
      booking.getByText('确认预订', { exact: true }).click()
    ])
    if (selfBooking.status() !== 201 || String(selfBooking.request().postDataJSON().petId) !== petId) {
      throw Error('主人自助预订失败：' + await selfBooking.text())
    }
    const selfOrder = await selfBooking.json()
    const selfRow = booking.locator('.order').filter({ hasText: selfOrder.orderNo })
    await selfRow.getByText('待入住', { exact: true }).waitFor()

    await orderRow.getByText('取消预订', { exact: true }).click()
    await ownerPage.getByPlaceholder('请填写取消原因').fill('行程调整')
    const [cancel] = await Promise.all([
      ownerPage.waitForResponse(r => r.url().includes('/cancel') && r.request().method() === 'POST'),
      ownerPage.getByText('确定', { exact: true }).click()
    ])
    if (cancel.status() !== 200) throw Error('取消失败: ' + cancel.status())
    await orderRow.getByText('已取消', { exact: true }).waitFor()
    await selfRow.getByText('待入住', { exact: true }).waitFor()
    await section.getByRole('button', { name: '刷新订单' }).click()
    const cancelled = section.locator(`[data-order-id="${order.id}"]`)
    await cancelled.getByText('已取消', { exact: true }).waitFor()
    await section.locator(`[data-order-id="${selfOrder.id}"]`).getByText('待入住', { exact: true }).waitFor()
    await section.getByPlaceholder('搜索订单号').fill(selfOrder.orderNo)
    await section.getByLabel('订单状态').selectOption('RESERVED')
    await section.getByRole('button', { name: '查询订单' }).click()
    await cancelled.waitFor({ state: 'detached' })
    await section.locator(`[data-order-id="${selfOrder.id}"]`).waitFor()
    await section.getByRole('button', { name: '重置' }).click()
    await cancelled.waitFor()
    await ownerPage.locator('.order-filters').getByText('已取消', { exact: true }).click()
    await selfRow.waitFor({ state: 'detached' })
    await ownerPage.locator('.order-filters').getByText('全部', { exact: true }).click()
    await selfRow.waitFor()
    await assertNights(order.slotCode, ['AVAILABLE', 'AVAILABLE', 'AVAILABLE', 'AVAILABLE'])
    await assertNights(selfOrder.slotCode, reservedNights)

    await ownerPage.evaluate(() => window.scrollTo(0, 0))
    await ownerPage.screenshot({ path: 'reference-owner-orders.png' })
    await nav.locator('[data-tab=home]').click()
    await ownerPage.locator('.recent-stay').filter({ hasText: selfOrder.petName }).waitFor()
    await ownerPage.screenshot({ path: 'reference-owner-home.png' })
    await page.evaluate(() => window.scrollTo(0, 0))
    await page.screenshot({ path: 'reference-admin-orders.png' })
    await menu.getByRole('link', { name: '工作台', exact: true }).click()
    await page.locator('.overview-table').getByText(selfOrder.orderNo, { exact: true }).waitFor()

    await nav.locator('[data-tab=profile]').click()
    for (const [tab, label] of [[ownerPage, '退出'], [page, '退出']]) {
      const [logout] = await Promise.all([
        tab.waitForResponse(r => r.url().endsWith('/auth/logout')),
        tab.getByText(label, { exact: true }).click()
      ])
      if (logout.status() !== 204) throw Error('退出失败: ' + logout.status())
    }
  } finally {
    await ownerContext.close()
  }
  return 'PASS: staff booking visible and cancelled by owner; owner self-booking distinguishes namesake pets'
}


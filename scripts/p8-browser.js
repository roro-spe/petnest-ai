async page => {
  const fs = require('node:fs')
  const staffUrl = 'http://127.0.0.1:28083'
  const ownerUrl = 'http://127.0.0.1:28084'
  const date = instant => new Date(instant + 8 * 3600000).toISOString()
  const today = date(Date.now()).slice(0, 10)
  const tomorrow = date(Date.now() + 86400000).slice(0, 10)
  const evidence = []
  const record = (id, detail) => {
    evidence.push({ id, detail })
    fs.writeFileSync('normal-browser-evidence.json', JSON.stringify(evidence, null, 2))
    console.log('PASS ' + id + ': ' + detail)
  }
  const action = async (tab, trigger, method, path, status = 200) => {
    const [response] = await Promise.all([
      tab.waitForResponse(res => res.request().method() === method && new URL(res.url()).pathname.endsWith(path)),
      trigger()
    ])
    if (response.status() !== status) throw Error(method + ' ' + path + ' received ' + response.status() + ' ' + await response.text())
    return response
  }
  const click = (tab, locator, method, path, status) => action(tab, () => locator.click(), method, path, status)
  const staffButton = name => page.getByRole('button', { name })
  const visit = async path => {
    await page.goto(staffUrl + '/petnest/' + path)
    await page.locator('.app-wrapper').waitFor()
  }
  const select = async (container, index, option) => {
    await container.locator('.el-select').nth(index).click()
    await page.locator('.el-select-dropdown__item:visible').filter({ hasText: option }).first().click()
  }
  const fillDate = async (drawer, label, value) => {
    const field = drawer.getByPlaceholder(label, { exact: true })
    await field.fill(value)
    await field.press('Enter')
  }
  page.setDefaultTimeout(12000)
  await page.setViewportSize({ width: 1366, height: 900 })
  await page.goto(staffUrl)
  await page.getByLabel('员工账号').fill('admin')
  await page.getByPlaceholder('密码').fill('admin123')
  const login = await click(page, staffButton(/^登录$/), 'POST', '/auth/staff/login')
  const headers = { Authorization: 'Bearer ' + (await login.json()).token }
  await page.getByRole('heading', { name: '门店工作台' }).waitFor()
  const staffRequest = async (verb, path, data) => {
    const response = await page.request[verb](staffUrl + '/api/v1' + path, { headers, data })
    if (!response.ok()) throw Error(verb + ' ' + path + ' received ' + response.status() + ' ' + await response.text())
    return response.json()
  }

  await visit('bookings?tab=orders')
  const booking = page.locator('section.booking')
  await booking.getByRole('heading', { name: '预订管理' }).waitFor()
  if ((await booking.boundingBox()).width < 800) throw Error('Desktop order workspace is too narrow')
  await staffButton(/代客预订/).click()
  const drawer = page.getByRole('dialog', { name: '新建代订' })
  await drawer.getByPlaceholder('输入至少两个字符搜索').fill('user')
  await click(page, drawer.getByRole('button', { name: '搜索主人' }), 'GET', '/staff/owners')
  await select(drawer, 0, /^主人$/)
  await select(drawer, 1, /栗子/)
  await fillDate(drawer, '入住日期', today)
  await fillDate(drawer, '离店日期', tomorrow)
  await click(page, drawer.getByRole('button', { name: '查询可售房位' }), 'GET', '/staff/availability')
  await select(drawer, 2, /^A01 ·/)
  await drawer.getByText(/预估费用/).waitFor()
  const { id, orderNo, slotId, totalCents } = await (await click(page, drawer.getByRole('button', { name: '代主人预订' }), 'POST', '/staff/orders', 201)).json()
  await drawer.waitFor({ state: 'hidden' })
  const row = () => booking.getByRole('row').filter({ hasText: orderNo })
  await row().getByText('待入住', { exact: true }).waitFor()
  await page.screenshot({ path: 'normal-01-staff-booking.png' })

  const ctx = await page.context().browser().newContext({ viewport: { width: 390, height: 844 } })
  const owner = await ctx.newPage()
  owner.setDefaultTimeout(12000)
  try {
    await owner.goto(ownerUrl)
    await owner.locator('uni-input input').first().fill('user')
    await owner.locator('uni-input input[type=password]').fill('user123')
    await click(owner, owner.getByText('登录本地演示', { exact: true }), 'POST', '/auth/demo/owner')
    await owner.locator('uni-button.service').filter({ hasText: '我的订单' }).click()
    const ownerOrders = owner.locator('.booking')
    const ownerOrder = () => ownerOrders.locator('.order').filter({ hasText: orderNo })
    const ownerGo = name => owner.locator('uni-tabbar').getByText(name === 'care' ? '照护' : '预订', { exact: true }).click()
    const ownerButton = (container, label) => container.locator('uni-button').filter({ hasText: label })
    const refreshOwner = () => click(owner, ownerButton(ownerOrders, /^刷新订单$/), 'GET', '/owner/orders')
    await ownerOrder().getByText('待入住', { exact: true }).waitFor()
    record('WEB-01', '普通管理员页面代订成功，独立 H5 会话按同一订单号显示待入住。')

    await click(owner, ownerButton(ownerOrder(), /^订单详情$/), 'GET', '/owner/orders/' + id + '/bill')
    const paid = await (await click(owner, ownerButton(ownerOrder(), /^模拟支付/), 'POST', '/owner/orders/' + id + '/pay')).json()
    if (paid.paidCents !== totalCents || paid.outstandingCents !== 0 || paid.transactions.length !== 1) throw Error('Owner browser billing mismatch')
    await ownerOrder().getByText(/已支付|已付/).first().waitFor()
    const staffBill = await staffRequest('get', '/staff/orders/' + id + '/bill')
    if (staffBill.paidCents !== totalCents || staffBill.outstandingCents !== 0) throw Error('Staff bill was not synchronized')
    await owner.screenshot({ path: 'normal-02-owner-payment.png' })
    record('WEB-02', '主人 H5 打开账单完成模拟支付，员工侧查询显示已付且待收为零。')

    const due = Date.now() + 25000
    const plan = await staffRequest('post', '/staff/care-plans', { name: '本轮换水计划', items: [{ code: 'WATER', label: '更换饮水', time: date(due).slice(11, 19), instruction: '核对并更换饮水' }] })
    await staffRequest('put', '/staff/orders/' + id + '/care-plan', { version: 0, templateId: Number(plan.id) })
    await visit('bookings?tab=orders')
    await click(page, row().getByRole('button', { name: '办理入住' }), 'POST', '/staff/orders/' + id + '/check-in')
    await row().getByText('寄养中', { exact: true }).waitFor()
    await refreshOwner()
    await ownerOrder().getByText('寄养中', { exact: true }).waitFor()
    record('WEB-03', '员工页面办理入住并刷新房态，主人 H5 刷新后显示寄养中。')

    await visit('care?orderId=' + id + '&date=' + today)
    const care = page.locator('section.care')
    const task = care.getByRole('row').filter({ hasText: '更换饮水' })
    await task.waitFor()
    await new Promise(resolve => setTimeout(resolve, Math.max(0, due - Date.now() + 300)))
    await task.getByRole('button', { name: '记录打卡' }).click()
    const complete = page.getByRole('dialog', { name: '记录照护打卡' })
    const note = '已更换饮水并清洗水碗。'
    await complete.getByLabel('执行备注').fill(note)
    await complete.getByLabel('照护照片').setInputFiles({
      name: 'qa-care.png', mimeType: 'image/png',
      buffer: Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGNgaGAAAAEEAIFw9selAAAAAElFTkSuQmCC', 'base64')
    })
    await page.route('**/api/v1/staff/media', route => route.fulfill({ status: 503, json: { code: 'UPLOAD_UNAVAILABLE' } }), { times: 1 })
    const done = complete.getByRole('button', { name: '完成打卡' })
    await click(page, done, 'POST', '/staff/media', 503)
    await complete.getByRole('alert').waitFor()
    if (await complete.getByLabel('执行备注').inputValue() !== note) throw Error('Upload failure discarded note')
    await page.screenshot({ path: 'normal-03-photo-retry.png' })
    await click(page, done, 'POST', '/complete')
    await complete.waitFor({ state: 'hidden' })
    await task.getByText('已完成', { exact: true }).waitFor()
    await care.getByText(note, { exact: true }).waitFor()
    record('WEB-04', '注入一次 503 后保留打卡备注，重试通过真实上传并保存照护记录。')

    await click(page, care.getByRole('button', { name: '生成日报草稿' }), 'POST', '/staff/orders/' + id + '/reports')
    const draft = care.locator('article').filter({ has: page.locator('[data-state=DRAFT]') })
    const summary = '栗子今日已更换饮水，记录已经人工复核。'
    await draft.getByLabel('日报内容').fill(summary)
    const readPath = '/owner/orders/' + id + '/reports'
    const responseBefore = owner.waitForResponse(r => new URL(r.url()).pathname.endsWith(readPath))
    await ownerGo('care')
    const ownerCare = owner.locator('uni-page-body:visible')
    const unpublished = await (await responseBefore).json()
    if (unpublished.length) throw Error('Owner could read unpublished report')
    await draft.getByRole('button', { name: '审核并发布' }).click()
    const publish = page.getByRole('dialog', { name: '发布日报' })
    await click(page, publish.getByRole('button', { name: '确认发布' }), 'POST', '/publish')
    const responseAfter = owner.waitForResponse(r => new URL(r.url()).pathname.endsWith(readPath))
    await owner.reload()
    if ((await responseAfter).status() !== 200) throw Error('Owner report reload failed')
    await ownerCare.getByText(summary, { exact: true }).waitFor()
    await ownerCare.locator('.photo-grid .photo-img').first().waitFor()
    await owner.screenshot({ path: 'normal-04-owner-report.png', fullPage: true })
    const manualSummary = '人工核对草稿，等待审核。'
    await care.getByText('人工填写日报', { exact: true }).click()
    await care.getByLabel('人工日报').fill(manualSummary)
    await click(page, care.getByRole('button', { name: '保存人工日报草稿' }), 'POST', '/staff/orders/' + id + '/reports/manual')
    await care.getByRole('article').filter({ hasText: '人工填写' }).getByText('待审核', { exact: true }).waitFor()
    record('WEB-05', '主人读不到未发布草稿，审核发布后可见日报和照片，员工可另存人工待审核版本。')

    await visit('bookings?tab=orders')
    await click(page, row().getByRole('button', { name: '办理离店' }), 'POST', '/staff/orders/' + id + '/check-out')
    await row().getByText('已离店', { exact: true }).waitFor()
    await ownerGo('booking')
    const reserveView = ownerOrders.locator('[data-booking-view=reserve]')
    if (await reserveView.isVisible()) await ownerOrders.locator('.mode-switch').click()
    await refreshOwner()
    await ownerOrder().getByText('已离店', { exact: true }).waitFor()
    await ownerGo('care')
    await ownerCare.getByText(summary, { exact: true }).waitFor()
    const afterCheckout = owner.waitForResponse(r => new URL(r.url()).pathname.endsWith(readPath) && r.status() === 200)
    await owner.reload()
    const checkoutReports = await (await afterCheckout).json()
    if (!checkoutReports.length || JSON.stringify(checkoutReports).includes(manualSummary)) throw Error('Checkout lost the published report or exposed the pending manual report')
    await ownerCare.getByText(summary, { exact: true }).waitFor()
    await visit('bookings?tab=board')
    const cleanRow = page.locator('.todo-row').filter({ hasText: /A01/ }).filter({ hasText: /清洁/ })
    await cleanRow.waitFor()
    await page.screenshot({ path: 'normal-05-before-cleaning.png' })
    await cleanRow.getByRole('button', { name: '确认清洁' }).click()
    const clean = page.getByRole('dialog', { name: '确认清洁消毒' })
    await click(page, clean.getByRole('button', { name: '确认完成' }), 'POST', '/staff/slots/' + slotId + '/confirm-cleaning')
    await cleanRow.waitFor({ state: 'hidden' })
    await page.screenshot({ path: 'normal-06-after-cleaning.png' })
    record('WEB-06', '门店离店后 H5 同步，房态进入待清洁，管理员确认后清洁待办消失。')
    await owner.locator('uni-tabbar').getByText('我的', { exact: true }).click()
    await owner.setViewportSize({ width: 360, height: 800 })
    if (await owner.evaluate(() => document.documentElement.scrollWidth > innerWidth)) throw Error('Owner layout overflows the 360px viewport')
    await click(owner, owner.locator('uni-button.logout'), 'POST', '/auth/logout', 204)
    await click(page, page.getByRole('button', { name: '退出', exact: true }), 'POST', '/auth/logout', 204)
  } finally {
    await ctx.close()
  }
  return 'PASS: V30 booking, check-in, photo retry, report publication, checkout and cleaning'
}


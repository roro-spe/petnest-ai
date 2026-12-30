async page => {
 // P7 双端浏览器走查：管理端设备/告警确认处理 + 普通员工无 IoT 权限（不登录）；主人端 390px 房间环境。
 page.setDefaultTimeout(15000)
 await page.setViewportSize({ width: 1366, height: 900 })
 await page.goto('http://127.0.0.1:28083/')
 await page.getByLabel('员工账号').fill('admin')
 await page.getByPlaceholder('密码').fill('admin123')
 await page.getByRole('button', { name: '登录', exact: true }).click()

 await page.getByRole('navigation', { name: '员工菜单' }).getByRole('link', { name: '设备与告警' }).click()
 const iot = page.locator('section.iot')
 await iot.waitFor()
 await iot.locator('article.device-card').first().waitFor()
 const scenarioSelect = iot.locator('#iot-scenario-device')
 await scenarioSelect.locator('option').first().waitFor({ state: 'attached' })

 // 优先种子设备 A01（A01 环境监测 · room-a）；若种子变化则回退到第一台可用的模拟设备。
 let chosenOption = scenarioSelect.locator('option').filter({ hasText: 'A01 环境监测' }).first()
 if (await chosenOption.count() === 0) chosenOption = scenarioSelect.locator('option').first()
 const deviceValue = await chosenOption.getAttribute('value')
 const optionText = (await chosenOption.textContent()).trim()
 const deviceName = optionText.split(' · ')[0].trim()
 const externalId = optionText.includes(' · ') ? optionText.split(' · ').pop().trim() : ''
 await scenarioSelect.selectOption(deviceValue)

 const [scenarioResponse] = await Promise.all([
  page.waitForResponse(r => r.url().endsWith('/staff/demo/scenarios') && r.request().method() === 'POST'),
  iot.locator('button[data-scenario="highTemperature"]').click()
 ])
 if (scenarioResponse.status() !== 200) throw Error('场景切换失败: ' + scenarioResponse.status() + ' ' + await scenarioResponse.text())
 await iot.getByText('场景已切换为“高温”', { exact: false }).waitFor()

 // 等待该设备出现未确认的 OPEN 告警行（页面每 5 秒轮询，告警评估约 0.5 秒一次）。
 const pendingOpen = iot.locator('article.alert-item[data-alert-state="OPEN"]')
  .filter({ hasText: externalId || deviceName })
  .filter({ has: page.locator('textarea[name="ackNote"]') })
 await pendingOpen.first().waitFor({ state: 'visible', timeout: 45000 })
 const row = pendingOpen.first()
 const alertId = await row.getAttribute('data-alert-id')
 if (!alertId) throw Error('告警行缺少 data-alert-id')
 const rowText = await row.innerText()
 if (!rowText.includes('模拟设备') || !rowText.includes(deviceName)) throw Error('告警行未标明模拟来源/设备: ' + rowText)

 // 空说明校验：前端应拦截且不发请求（不依赖旧告警）。
 let emptyNoteRequest = false
 const noteWatch = r => { if (r.url().includes('/ack')) emptyNoteRequest = true }
 page.on('request', noteWatch)
 await row.getByRole('button', { name: '确认处理' }).click()
 await row.getByText('请先填写处理说明', { exact: false }).waitFor()
 await page.waitForTimeout(250)
 page.off('request', noteWatch)
 if (emptyNoteRequest) throw Error('空处理说明不应发出确认请求')

 // 填写处理说明并确认处理。
 const note = '浏览器走查：已核对高温告警并现场处置'
 await row.locator('textarea[name="ackNote"]').fill(note)
 const [ackResponse] = await Promise.all([
  page.waitForResponse(r => r.url().includes('/staff/alerts/') && r.url().endsWith('/ack') && r.request().method() === 'POST'),
  row.getByRole('button', { name: '确认处理' }).click()
 ])
 if (ackResponse.status() !== 200) throw Error('确认处理失败: ' + ackResponse.status() + ' ' + await ackResponse.text())
 await iot.getByText('告警已确认处理。', { exact: true }).waitFor()

 // 确认记录：已确认徽标、确认人、确认时间、处理备注；告警仍为 OPEN（确认不等于恢复）。
 const ackedRow = iot.locator('article.alert-item[data-alert-id="' + alertId + '"]')
 await ackedRow.locator('.ack-info').waitFor()
 const ackInfo = (await ackedRow.locator('.ack-info').innerText()).replace(/\s+/g, ' ')
 const ackRowText = (await ackedRow.innerText()).replace(/\s+/g, ' ')
 if (!ackRowText.includes('已确认') || !ackInfo.includes('确认人：') || !ackInfo.includes(note)) throw Error('确认处理记录未展示: ' + ackInfo)
 if ((await ackedRow.getAttribute('data-alert-state')) !== 'OPEN') throw Error('确认处理不应关闭告警')
 if (await ackedRow.locator('textarea[name="ackNote"]').count() !== 0) throw Error('确认后仍显示处理输入框')
 if ((await ackedRow.locator('textarea[name="ackNote"]').count()) === 0 && ackInfo.includes('处理备注：' + note) === false) throw Error('处理备注未显示: ' + ackInfo)

 // 主人端 H5（390px）：登录 user，进入“寄养照护与日报”，选订单/今天，查看房间环境。
 const ctx = await page.context().browser().newContext({ viewport: { width: 390, height: 844 } })
 try {
  const owner = await ctx.newPage()
  await owner.goto('http://127.0.0.1:28084/')
  await owner.locator('uni-input input').first().fill('user')
  await owner.locator('uni-input input[type=password]').fill('user123')
  // 登录后 Pets/Booking/Care/Chat 会各自加载数据；等订单列表响应到齐，避免 picker 拿到空的 range。
  let orderListResponses = 0
  const countOrders = r => { if (r.url().includes('/owner/orders?') && r.request().method() === 'GET' && r.status() === 200) orderListResponses += 1 }
  owner.on('response', countOrders)
  await owner.getByText('登录本地演示', { exact: true }).click()
  await owner.locator('.owner-nav [data-tab=care]').click()
  const view = owner.locator('.care')
  await view.getByText('寄养照护与日报', { exact: true }).waitFor()
  const orderDeadline = Date.now() + 12000
  while (orderListResponses < 3 && Date.now() < orderDeadline) await owner.waitForTimeout(100)
  owner.off('response', countOrders)
  if (orderListResponses < 3) throw Error('主人订单列表未加载完成（响应数 ' + orderListResponses + '）')
  await owner.waitForTimeout(150)
  // 订单列表按 id 倒序：P7 V28 第二单（CHECKED_IN，含环境样本）是 user 最新订单，选择第一项。
  await view.locator('uni-picker').first().click()
  await owner.locator('.uni-picker-action-confirm:visible').click()
  await view.getByText(/订单：\d+/).waitFor()
  await view.getByText('房间环境', { exact: true }).waitFor()

  const envWaiter = metric => owner.waitForResponse(r => r.url().includes('/environment?') && r.url().includes('metric=' + metric) && r.request().method() === 'GET')
  // 温度：3 个样本 23.5 / 24.5 / 27.5，来源为模拟设备，有趋势线。
  const tempWait = envWaiter('temperature')
  await view.getByText('查看环境', { exact: true }).click()
  const tempResponse = await tempWait
  if (tempResponse.status() !== 200) throw Error('主人环境查询失败: ' + tempResponse.status() + ' ' + await tempResponse.text())
  await owner.waitForFunction(() => {
   const el = document.querySelector('.env-result')
   return !!el && el.innerText.includes('样本数：3 条') && el.innerText.includes('最新温度：27.5 °C')
  })
  const tempText = await view.locator('.env-result').innerText()
  if (!tempText.includes('数据来源：模拟设备')) throw Error('温度环境未显示模拟来源: ' + tempText)
  if (!tempText.includes('27.5 °C') || tempText.includes('暂无数据')) throw Error('温度环境展示异常: ' + tempText)
  await view.locator('svg.trend-chart polyline.trend-line').waitFor({ state: 'visible' })

  // 湿度：两条真实 0 样本，显示为 0.0 %（不是“暂无数据”）。
  const humWait = envWaiter('humidity')
  await view.locator('select[name="envMetric"]').selectOption('humidity')
  await view.getByText('查看环境', { exact: true }).click()
  const humResponse = await humWait
  if (humResponse.status() !== 200) throw Error('主人湿度环境查询失败: ' + humResponse.status() + ' ' + await humResponse.text())
  await owner.waitForFunction(() => {
   const el = document.querySelector('.env-result')
   return !!el && el.innerText.includes('样本数：2 条') && el.innerText.includes('最新湿度：0.0 %')
  })
  const humText = await view.locator('.env-result').innerText()
  if (!humText.includes('数据来源：模拟设备')) throw Error('湿度环境未显示模拟来源: ' + humText)
  if (!humText.includes('0.0 %') || humText.includes('暂无数据')) throw Error('湿度真实 0 未正确展示: ' + humText)
  // 两条 0 值的折线是水平线（points="10,45 290,45"，包围盒高度为 0）；Playwright 的 visible 要求非零包围盒，
  // 因此对 0 值趋势断言“已挂载且 points 非空”，再用圆点可见性证明图表已渲染。
  await view.locator('svg.trend-chart').waitFor({ state: 'visible' })
  const humLine = view.locator('svg.trend-chart polyline.trend-line')
  await humLine.waitFor({ state: 'attached' })
  const humPoints = (await humLine.getAttribute('points') || '').trim()
  if (humPoints.split(/\s+/).length !== 2) throw Error('湿度 0 值趋势线应含 2 个真实抽样点: ' + humPoints)
  await view.locator('svg.trend-chart circle.trend-dot').waitFor({ state: 'visible' })

  // 退出主人端，注销浏览器会话（不触碰 Test-P1Local 的 $staff/$owner 会话）。
  await owner.locator('.owner-nav [data-tab=profile]').click()
  await owner.getByText('退出', { exact: true }).click()
  await owner.getByText('登录本地演示', { exact: true }).waitFor()
 } catch (e) {
  console.error('Owner page:', await (await ctx.pages()[0]).locator('body').innerText())
  throw e
 } finally { await ctx.close() }

 // 退出管理端。
 await page.getByRole('button', { name: '退出', exact: true }).click()
 await page.getByRole('button', { name: '登录', exact: true }).waitFor()
 return 'PASS: IoT alert acknowledged and owner environment shown'
}


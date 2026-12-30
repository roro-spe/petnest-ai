async page => {
  page.setDefaultTimeout(12000)
  await page.setViewportSize({ width: 1366, height: 900 })
  await page.goto('http://127.0.0.1:28083/')
  await page.getByRole('status').getByText('后端服务已连接').waitFor()
  await page.getByLabel('员工账号').fill('admin')
  await page.getByPlaceholder('密码').fill('admin123')
  await page.getByRole('button', { name: '登录', exact: true }).click()
  await page.getByRole('navigation', { name: '员工菜单' }).getByText('工作台', { exact: true }).waitFor()
  await page.getByRole('navigation', { name: '员工菜单' }).getByRole('link', { name: '主人与宠物' }).click()

  const directory = page.getByRole('region', { name: '查询主人' })
  await directory.getByLabel('主人姓名或完整账号').fill('主人')
  await directory.getByRole('button', { name: '搜索主人' }).click()
  await directory.getByRole('listitem').filter({ hasText: '主人二' }).waitFor()
  await directory.getByLabel('主人姓名或完整账号').fill('user')
  await Promise.all([
    page.waitForResponse(r => r.url().includes('keyword=user') && r.status() === 200),
    directory.getByRole('button', { name: '搜索主人' }).click()
  ])
  const primaryOwnerRow = directory.getByRole('listitem').filter({ has: page.locator('strong.owner-name', { hasText: /^主人$/ }) })
  await primaryOwnerRow.getByRole('button', { name: '宠物档案' }).click()
  await directory.getByLabel('名字', { exact: true }).fill('浏览器宠物')
  await directory.getByLabel('物种', { exact: true }).fill('CAT')
  await directory.getByRole('button', { name: '保存', exact: true }).click()
  const staffPet = directory.getByRole('listitem').filter({ hasText: '浏览器宠物' })
  await staffPet.getByRole('button', { name: '编辑', exact: true }).click()

  const ownerContext = await page.context().browser().newContext({ viewport: { width: 390, height: 844 } })
  const owner = await ownerContext.newPage()
  owner.setDefaultTimeout(12000)
  try {
    await owner.goto('http://127.0.0.1:28084/')
    await owner.getByText('服务已连接', { exact: true }).waitFor()
    await owner.screenshot({ path: 'ui-owner-login.png' })
    await owner.locator('uni-input input').first().fill('user')
    const password = owner.locator('uni-input input[type=password]')
    const login = owner.getByText('登录本地演示', { exact: true })
    await password.fill('incorrect-demo-password')
    await login.click()
    await owner.getByText('演示账号或密码错误', { exact: true }).waitFor()
    await password.fill('user123')
    await login.click()
    await owner.getByText('主人', { exact: true }).waitFor()
    await owner.locator('.owner-nav [data-tab=profile]').click()
    const pets = owner.locator('.pets')
    await pets.locator('uni-button').filter({ hasText: '浏览器宠物 · CAT · 编号' }).click()
    await pets.getByText(/宠物详情 · 编号/).waitFor()
    await pets.getByText('编辑', { exact: true }).click()
    const breed = pets.locator('.form uni-input.pet-field-breed input, .form input.pet-field-breed').first()
    await breed.fill('主人补充品种')

    await directory.getByLabel('品种', { exact: true }).fill('店员更新品种')
    const [staffSaved] = await Promise.all([
      page.waitForResponse(r => r.url().includes('/staff/pets/') && r.request().method() === 'PATCH'),
      directory.getByRole('button', { name: '保存', exact: true }).click()
    ])
    if (staffSaved.status() !== 200) throw Error('员工档案编辑失败')

    const [stale] = await Promise.all([
      owner.waitForResponse(r => r.url().includes('/owner/pets/') && r.request().method() === 'PATCH'),
      pets.getByText('保存', { exact: true }).click()
    ])
    if (stale.status() !== 409 || (await stale.json()).code !== 'VERSION_CONFLICT') throw Error('旧版本档案未被拦截')
    await pets.getByText(/最新档案.*店员更新品种/).waitFor()
    if (await breed.inputValue() !== '主人补充品种') throw Error('版本冲突后丢失了主人的输入')
    await pets.getByText('保留我的内容并采用最新版本', { exact: true }).click()
    await pets.getByText('保存', { exact: true }).click()
    await pets.getByText('保存成功', { exact: true }).waitFor()

    await Promise.all([
      page.waitForResponse(r => r.url().includes('/staff/pets?') && r.status() === 200),
      directory.getByRole('button', { name: '刷新档案' }).click()
    ])
    await staffPet.getByRole('button', { name: '查看详情' }).click()
    await directory.getByText(/主人补充品种/).waitFor()

    await owner.getByText('退出', { exact: true }).click()
    await login.waitFor()
    await page.getByRole('button', { name: '退出', exact: true }).click()
    await page.getByRole('button', { name: '登录', exact: true }).waitFor()
  } finally {
    await ownerContext.close()
  }
  return 'PASS: desktop staff and 390px owner H5 login and logout, owner directory and stale pet edits'
}


const fs = require('fs')
const { chromium } = require(process.argv[2])
const scenario = eval('(' + fs.readFileSync(process.argv[3], 'utf8') + ')')
;(async () => {
  const browser = await chromium.launch({ executablePath: process.argv[4], headless: true })
  try {
    const page = await browser.newPage()
    page.on('pageerror', error => console.error('浏览器脚本异常:', error.stack || error.message))
    page.on('console', message => { if (message.type() === 'error') console.error('浏览器控制台异常:', message.text()) })
    await page.addInitScript(() => {
      window.__stateLog = []
      window.addEventListener('resize', () => window.__stateLog.push(new Date().toISOString().slice(11, 23) + ' resize ' + innerWidth + 'x' + innerHeight))
      const record = () => {
        const wrapper = document.querySelector('.app-wrapper')
        if (!wrapper) return
        const state = wrapper.className + ' | ' + location.pathname
        if (window.__lastState !== state) {
          window.__lastState = state
          window.__stateLog.push(new Date().toISOString().slice(11, 23) + ' ' + state.slice(0, 300))
        }
      }
      const start = () => {
        record()
        new MutationObserver(record).observe(document.documentElement, { subtree: true, childList: true, attributes: true, attributeFilter: ['class'] })
      }
      if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start)
      else start()
    })
    try { console.log(await scenario(page)) }
    catch (e) {
      console.error('页面诊断:', (await page.locator('body').innerText()).slice(0, 5000))
      console.error('界面状态变化:', JSON.stringify(await page.evaluate(() => (window.__stateLog || []).slice(-15))))
      throw e
    }
  } finally { await browser.close() }
})().catch(e => { console.error(e); process.exitCode = 1 })

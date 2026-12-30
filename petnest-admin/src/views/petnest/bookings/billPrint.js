/**
 * billPrint —— 订单账单打印页 HTML 构建（纯函数，不发请求）
 *
 * 从 Bookings.vue 的 printBill 原样搬移：逐夜价格 / 服务费 / 流水 / 续住变更
 * 行与打印页样式保持不变；HTML 转义规则与原实现一致。
 */

function escapeHtml(value) {
  return String(value ?? '').replace(/[&<>"']/g, ch => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[ch]))
}

function moneyText(cents) {
  return '¥' + (Number(cents || 0) / 100).toFixed(2)
}

export function buildBillHtml(b) {
  const nightlyRows = (b.nightly || []).map(n => `<tr><td>${escapeHtml(n.night)}</td><td>${moneyText(n.basePriceCents)}</td><td>${escapeHtml(n.ruleNote || '基础价')}</td><td>${moneyText(n.priceCents)}</td></tr>`).join('')
  const feeRows = (b.serviceItems || []).map(f => `<tr><td>${escapeHtml(f.code)}</td><td>${escapeHtml(f.name)}</td><td>${moneyText(f.priceCents)}</td></tr>`).join('')
  const txnRows = (b.transactions || []).map(t => `<tr><td>${escapeHtml(new Date(t.createdAt).toLocaleString())}</td><td>${t.type === 'PAYMENT' ? '支付' : '退款'}</td><td>${moneyText(t.amountCents)}</td><td>${escapeHtml(t.reason || '—')}</td></tr>`).join('')
  const changeRows = (b.changes || []).map(c => `<tr><td>${escapeHtml(c.oldDeparture || '—')} → ${escapeHtml(c.newDeparture || '—')}</td><td>${moneyText(c.amountDeltaCents)}</td><td>${escapeHtml(c.note || '—')}</td><td>${escapeHtml(new Date(c.createdAt).toLocaleString())}</td></tr>`).join('')
  return `<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><title>订单账单 ${escapeHtml(b.orderNo)}</title><style>
    body{font-family:"Microsoft YaHei","PingFang SC",sans-serif;color:#1f2d2a;margin:32px;font-size:14px;line-height:1.6}
    h1{font-size:22px;margin:0 0 4px} h2{font-size:16px;margin:22px 0 8px;border-left:4px solid #94401e;padding-left:8px}
    .meta{color:#605449;margin:0 0 14px} .summary{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:6px 24px;padding:12px 16px;background:#fffaf4;border-radius:8px}
    table{width:100%;border-collapse:collapse;margin-top:6px} th,td{border:1px solid #e5dacf;padding:6px 8px;text-align:left} th{background:#fffaf4;font-weight:600}
    .total{font-size:17px;font-weight:700;margin:12px 0} .foot{margin-top:26px;color:#605449;font-size:12px}
  </style></head><body>
    <h1>宠栖智联 PetNest · 订单账单</h1>
    <p class="meta">${escapeHtml(b.orderNo)} · ${escapeHtml(b.arrival)} 至 ${escapeHtml(b.departure)} · ${escapeHtml(b.nights)} 晚 · ${b.pricingStatus === 'PRICED' ? '已计价' : '历史订单未计价'}</p>
    <div class="summary">
      <div>寄养费：${moneyText(b.roomFeeCents)}</div><div>服务费：${moneyText(b.serviceFeeCents)}</div>
      <div>支付状态：${escapeHtml(b.paymentStatus)}</div><div>已付：${moneyText(b.paidCents)}</div>
      <div>退款：${moneyText(b.refundedCents)}</div><div>待收：${moneyText(b.outstandingCents)}</div>
    </div>
    <p class="total">合计：${moneyText(b.totalCents)}</p>
    ${nightlyRows ? `<h2>逐夜价格</h2><table><thead><tr><th>住宿夜</th><th>基础价</th><th>规则</th><th>本夜价格</th></tr></thead><tbody>${nightlyRows}</tbody></table>` : ''}
    ${feeRows ? `<h2>服务费项目</h2><table><thead><tr><th>项目编码</th><th>项目名称</th><th>金额</th></tr></thead><tbody>${feeRows}</tbody></table>` : ''}
    ${txnRows ? `<h2>支付流水</h2><table><thead><tr><th>时间</th><th>类型</th><th>金额</th><th>说明</th></tr></thead><tbody>${txnRows}</tbody></table>` : ''}
    ${changeRows ? `<h2>续住变更</h2><table><thead><tr><th>离店日期变更</th><th>差额</th><th>说明</th><th>时间</th></tr></thead><tbody>${changeRows}</tbody></table>` : ''}
    ${b.review ? `<h2>评价</h2><p>${escapeHtml(b.review.rating)} 星 · ${escapeHtml(b.review.comment || '无文字')}</p>` : ''}
    <p class="foot">打印时间：${escapeHtml(new Date().toLocaleString())} · 本账单为门店寄养费用明细</p>
  </body></html>`
}

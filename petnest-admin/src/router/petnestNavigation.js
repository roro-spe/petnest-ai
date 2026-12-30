const entry = (section, path, label, icon, tab) => ({ section, path: `/petnest/${path}`, label, icon, tab })

const groups = [
  ['workspace', '工作台', [entry('workspace', 'dashboard', '经营概览', 'side-workspace'), entry('workspace', 'dashboard', '我的待办', 'list', 'todo')]],
  ['boarding', '寄养管理', [entry('booking', 'bookings', '房态看板', 'side-bookings', 'board'), entry('booking', 'bookings', '预订订单', 'list', 'orders')]],
  ['customers', '客户与宠物', [entry('owners', 'owners', '客户档案', 'side-owners'), entry('health', 'health', '健康档案', 'side-health')]],
  ['care', '照护管理', [entry('care', 'care', '照护与日报', 'side-care'), entry('incidents', 'incidents', '异常照护', 'side-incidents')]],
  ['operations', '门店运营', [entry('inventory', 'inventory', '房型与房位', 'side-rooms')]],
  ['ai', 'AI 智能中心', [entry('ai', 'ai', '评估与知识库', 'side-knowledge')]],
  ['iot', '智能物联', [entry('devices', 'devices', '环境监控', 'side-devices', 'monitor'), entry('devices', 'devices', '告警中心', 'message', 'alerts'), entry('devices', 'devices', '设备管理', 'build', 'management'), entry('devices', 'devices', '历史数据', 'time', 'retention')]],
  ['system', '系统管理', [entry('storeConfig', 'store-config', '门店与价格配置', 'money', 'base'), entry('users', 'users', '员工管理', 'user'), entry('roles', 'roles', '角色权限', 'peoples'), entry('menus', 'menus', '菜单管理', 'tree-table')]]
]

export const entryTarget = item => item.tab ? { path: item.path, query: { tab: item.tab } } : { path: item.path }

export function projectNavigation(routes, permissions) {
  const collect = list => list.flatMap(route => route.hidden ? [] : [route, ...collect(route.children || [])])
  const available = new Map(collect(routes).filter(route => route.meta?.petnestSection)
    .map((route, sort) => [route.meta.petnestSection, { title: route.meta.title, sort }]))
  if (permissions.includes('staff:inventory:manage')) available.set('storeConfig', { sort: -1 })
  return groups.map(([key, label, items]) => ({
    key,
    label,
    items: items.filter(item => available.has(item.section)).map(item => ({
      ...item,
      id: `${item.section}:${item.tab || 'default'}`,
      label: !item.tab && item.section !== 'workspace' ? available.get(item.section).title || item.label : item.label
    })).sort((a, b) => available.get(a.section).sort - available.get(b.section).sort)
  })).filter(group => group.items.length)
}

export function activeNavigation(groups, path, tab) {
  const group = groups.find(group => group.items.some(item => item.path === path))
  if (!group) return {}
  const items = group.items.filter(item => item.path === path)
  const normalized = path.endsWith('/store-config') ? 'base' : tab
  return { group, item: items.find(item => item.tab === normalized) || items[0] }
}

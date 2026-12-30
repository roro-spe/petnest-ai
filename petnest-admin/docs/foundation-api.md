# PetNest Admin 基建接口说明（foundation-api.md）

> 管理端的请求、分页和组件约定。演示部署和正式部署均通过后端 API 处理业务请求。参见 [模式和导航](../../docs/03-系统架构/架构与数据流.md)和 [HTTP 接口索引](../../docs/05-接口文档/接口索引.md)。

---

## 1. staffApi 统一请求层

### 1.1 文件与导入

- 文件：`src/utils/staffApi.js`
- 基于 axios 独立封装；**不复用**若依 `utils/request.js`（后者面向若依后台的重复提交 / 弹窗流程）。
- 业务页导入：

```js
import { staffApi, DEFAULT_PAGE_SIZE, idempotencyKey } from '@/utils/staffApi'
```

| 常量 | 值 | 说明 |
| --- | --- | --- |
| `API_PREFIX` | `/api/v1` | 接口前缀，与现有业务页 `/api/v1/...` 一致 |
| `DEFAULT_TIMEOUT` | `15000`（ms） | 默认请求超时 |
| `DEFAULT_PAGE_SIZE` | `20` | 列表默认页大小，分页组件与查询参数统一以此为准 |

### 1.2 方法签名

```js
staffApi.get(url,   { params, signal, headers, timeout })
staffApi.post(url,  body, { idempotencyKey, signal, headers, timeout })
staffApi.put(url,   body, { idempotencyKey, signal, headers, timeout })
staffApi.patch(url, body, { idempotencyKey, signal, headers, timeout })
staffApi.delete(url, { params, signal, headers, timeout })
staffApi.request(config)   // 底层 axios 配置，额外支持 idempotencyKey / signal
```

- `body`：对象，序列化为 JSON（`Content-Type: application/json;charset=utf-8`）。
- `params`：GET 查询参数，由 axios 拼接。
- `idempotencyKey`：写入 `Idempotency-Key` 请求头；写操作（下单 / 取消 / 退款 / 归档等）建议携带，防双击与重试重复入账。可调用 `idempotencyKey()` 生成 UUID v4。
- `signal`：`AbortSignal`，用于页面切走 / 竞态丢弃时中止请求。
- `headers`：追加 / 覆盖请求头。
- `timeout`：单次请求覆盖超时（ms）。
- 成功返回：响应体 JSON；`204` 或空体返回 `null`。

### 1.3 自动携带登录态

- 请求拦截自动从登录态 Cookie 读取 token，写入 `Authorization: Bearer <token>`。
- **业务页不再接收 / 传递 `token` prop**（迁移期旧页面可暂留，但新代码禁止手写 Bearer）。
- 跳过鉴权：`config.headers.isToken === false`（极少使用）。

### 1.4 错误处理行为

所有失败统一 reject 一个**归一化错误对象**（`isNormalized: true`）：

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `message` | `string` | 面向用户的中文文案，可直接上屏 |
| `status` | `number \| null` | HTTP 状态码 |
| `code` | `string \| null` | 后端业务错误码（原始码，**不上屏**） |
| `raw` | `object \| null` | 后端原始响应体 |
| `isNormalized` | `boolean` | 标记已由 staffApi 归一化 |

行为矩阵：

| 场景 | 处理 |
| --- | --- |
| 401 | 清空登录态（`clearSession`）并跳转 `/login`；错误文案"登录状态已失效，请重新登录" |
| 403 | `ElMessage.warning("当前操作没有权限")`；reject 归一化错误 |
| 409 | 命中映射走映射文案，否则"信息已变化或存在冲突，请刷新后核对"（乐观锁 / 版本冲突据此刷新重试） |
| 超时（`ECONNABORTED` / timeout） | "请求超时，请检查网络后重试" |
| 断网 / 无响应 | "无法连接服务，请稍后重试" |
| 业务错误码命中 `CODE_MESSAGES` | 返回映射中文文案 |
| 业务错误码未命中 | 兜底"操作失败，请稍后重试"；**原始错误码与原始响应体上报 `console.warn`**，禁止把英文常量（如 `ORDER_NOT_FOUND`）直出给用户 |

> 401 跳转做了防抖：连续 401 只跳转一次；复位在 1s 后。

### 1.5 内置错误码映射（CODE_MESSAGES）

新增错误码**必须先在 `src/utils/staffApi.js` 的 `CODE_MESSAGES` 登记**，再在业务页使用；未登记的码只走兜底。

| 错误码 | 中文文案 |
| --- | --- |
| `UNAUTHORIZED` / `TOKEN_EXPIRED` | 登录状态已失效，请重新登录 |
| `FORBIDDEN` | 当前操作没有权限 |
| `ORDER_NOT_FOUND` | 订单不存在或已被取消 |
| `ORDER_STATE_CHANGED` | 订单状态已变化，请刷新核对 |
| `VERSION_CONFLICT` | 订单已变化，请刷新核对 |
| `STALE_CLEANING` | 清洁交接已变化，请刷新核对 |
| `CLEANING_REQUIRED` | 请先完成上一单清洁消毒 |
| `SLOT_OCCUPIED` | 上一只宠物仍在住，请先办理离店 |
| `OUTSIDE_STAY_DATES` | 今天不在预约入住区间内 |
| `INVALID_DATE_RANGE` | 离店日期必须晚于门店今天 |
| `PRICE_NOT_CONFIGURED` | 房型尚未配置价格或日期规则 |
| `INVALID_PRICE` | 价格必须大于 0 |
| `INVALID_PRICE_RULE` | 价格规则参数无效 |
| `INVALID_SERVICE_FEE` | 服务费项目信息不符合要求，请核对后重试 |
| `FEE_CODE_CONFLICT` | 服务费项目编码已存在，请更换编码 |
| `FUTURE_BOOKINGS` | 该房位已有尚未结束的预订，不能停用，请先核对订单 |
| `INVENTORY_BUSY` | 当前有库存操作正在进行，请稍后重试 |
| `PET_CONFLICT` | 宠物在新增日期已有其他订单，无法续住 |
| `SLOT_CONFLICT` | 新增日期房位已被占用，无法续住 |
| `SLOT_UNAVAILABLE` | 房位或房型已停用，无法续住 |
| `VALIDATION_FAILED` / `VALIDATION_ERROR` | 请检查填写的内容 |

### 1.6 保留的并发与一致性模式

这些模式在**业务页侧**使用，请求层只提供钩子；重构时不要丢失：

- **幂等键**：同一写操作的重试 / 防双击复用同一签名对应的键（现有 `actionKeys` Map 模式可沿用），通过 `idempotencyKey` 头传给服务端。
- **乐观锁冲突**：业务体继续携带 `version`（现有 `body.version` 模式）；收到 409 / 版本类错误码后，刷新数据并让用户核对，不要直接覆盖。
- **竞态防护（二选一或组合）**：
  1. 请求序号：页面内自增序号，响应回来时比对序号，过期响应直接丢弃（现有 `listSequence` / `calendarSequence` / `loadSeq` 模式）。
  2. `AbortController`：页面切走、依赖条件变更时 `abort()` 上一请求，把 `signal` 传给 staffApi。

### 1.7 迁移对照（裸 fetch → staffApi）

**GET（无竞态）**

```js
// 旧：裸 fetch + 手写 Bearer
const response = await fetch('/api/v1/staff/health/overview?' + params.toString(), {
  headers: { Authorization: 'Bearer ' + props.token }
})
const data = await response.json()

// 新：staffApi
const data = await staffApi.get('/staff/health/overview', { params })
```

**GET（带竞态丢弃 / 中止）**

```js
let controller = null

async function load() {
  controller?.abort()
  controller = new AbortController()
  try {
    const data = await staffApi.get('/staff/orders', {
      params: { page, size: DEFAULT_PAGE_SIZE },
      signal: controller.signal
    })
    // 渲染 data.items / data.total
  } catch (e) {
    if (e.name === 'CanceledError') return   // 主动中止，不提示
    error.value = e.message                  // 归一化中文文案
  }
}
```

**POST（写操作 + 幂等键 + 乐观锁版本）**

```js
// 旧
const response = await fetch('/api/v1/staff/orders/' + order.id + '/cancel', {
  method: 'POST',
  headers: { Authorization: 'Bearer ' + props.token, 'Content-Type': 'application/json' },
  body: JSON.stringify({ version: order.version, reason: '店员取消' })
})

// 新
await staffApi.post('/staff/orders/' + order.id + '/cancel', {
  version: order.version,
  reason: '店员取消'
}, { idempotencyKey: idempotencyKey() })
```

**PATCH（乐观锁）**

```js
await staffApi.patch('/staff/incidents/' + incident.id, {
  version: incident.version,
  status,
  handlingNote: note
})
```

**错误处理约定**：业务页 `catch (e)` 中直接使用 `e.message`（已是中文）；需要区分场景时读 `e.status` / `e.code`，不要重新拼接英文文案。

### 1.8 订单响应字段增补（只读展示，可空）

`GET /staff/orders`（列表）与 `GET /staff/orders/{id}`（详情）的订单对象在原有 `id / orderNo / petId / petName / slotCode / arrival / departure / status / version / ...` 之外新增 3 个**可空**字段。管理端只做展示，不参与请求参数、筛选或分页。

| 字段 | 类型 | 可空 | 数据来源 | 说明与管理端展示约定 |
| --- | --- | --- | --- | --- |
| `ownerName` | `string` | 是 | `pn_account.display_name` | 主人展示名；缺失时 `ownerLabel()` 回退「主人」，不得留空或直出英文 |
| `ownerPhone` | `string` | 是 | `pn_owner.phone` | 主人联系电话；员工需据此联系主人，**原号码展示、不脱敏**。缺失时不拼接「 · 」分隔符（`OrderTable` 由 `ownerLine()` 拼为「主人名 · 号码」或仅「主人名」） |
| `species` | `string` | 是 | `pn_pet.species` | 宠物物种枚举码（如 `DOG` / `CAT`）；展示一律走 `bookings/common.js` 的 `speciesText(code)`（仅返回已登记中文映射，缺失 / 未知码返回空串并整段省略） |

- 展示位置：`OrderTable`「宠物 / 主人」列（`petName` 旁物种小标签 + 主人行含电话）；`BookingBoard`「今日到店 / 离店」条目（`slotCode · 物种 · 日期 入住/离店`，物种缺失时省略该段）。
- `speciesLabel(code)` 对未登记码会原样返回原码，只适用于数据受控的既有位置（如 `BookingDrawer` 宠物下拉）；订单列表等后端新增字段的展示统一用 `speciesText()`，禁止把英文枚举直出上屏。

---

## 2. PnConfirmDialog 统一确认弹窗

### 2.1 文件与导入

- 文件：`src/components/petnest/PnConfirmDialog.vue`
- 替代 `window.confirm`（清洁确认、取消预订、退款、删除价格规则 / 服务费、归档清理、归档恢复等）。
- 迁移由后续业务 Agent 完成；本包交付组件 + 用法。

```js
import PnConfirmDialog from '@/components/petnest/PnConfirmDialog.vue'
```

### 2.2 Props

| 名称 | 类型 | 默认值 | 说明 |
| --- | --- | --- | --- |
| `modelValue` | `boolean` | `false` | 弹窗显隐，`v-model` 双向绑定 |
| `title` | `string` | `'确认操作'` | 弹窗标题 |
| `description` | `string` | `''` | 纯文本正文；自定义内容用默认插槽 |
| `confirmText` | `string` | `'确认'` | 确认按钮文案 |
| `cancelText` | `string` | `'取消'` | 取消按钮文案 |
| `danger` | `boolean` | `false` | 危险操作：确认按钮使用危险色（删除 / 取消退款等） |
| `loading` | `boolean` | `false` | 确认按钮加载态；提交中置灰并禁止重复点击 |
| `refund` | `object \| null` | `null` | 退款明细结构，见 2.4；`null` 为普通确认弹窗 |
| `reason` | `string` | `''` | 退款原因文本，`v-model:reason` 双向绑定，同步主人 |
| `reasonRequired` | `boolean \| undefined` | `undefined` | 覆盖退款原因是否必填；未传时跟随 `refund.reasonRequired`，默认 `true` |

### 2.3 Events

| 事件 | 回调参数 | 说明 |
| --- | --- | --- |
| `update:modelValue` | `boolean` | 显隐变化（配合 `v-model`） |
| `update:reason` | `string` | 原因文本变化（配合 `v-model:reason`） |
| `confirm` | `{ reason: string }` | 点击确认；原因已 `trim()`。父级负责提交、置 `loading`、关闭弹窗 |
| `cancel` | — | 点击取消 / 关闭 |

- 确认禁用条件：`loading`，或退款场景下原因必填且为空。
- 插槽：默认插槽渲染正文自定义内容（优先级高于 `description`）。

### 2.4 退款明细数据结构（`refund`）

| 字段 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `paidCents` | `number` | 是 | 已付金额（分） |
| `refundableCents` | `number` | 是 | 应退金额（分） |
| `retainedCents` | `number` | 是 | 保留金额（分） |
| `ruleNote` | `string` | 否 | 退款规则说明（展示在明细下方） |
| `channel` | `string` | 否 | 退款渠道（如"原路退回"） |
| `arrivalNote` | `string` | 否 | 到账时间说明（如"1–3 个工作日到账"） |
| `reasonRequired` | `boolean` | 否 | 是否必填退款原因，默认 `true` |
| `reasonLabel` | `string` | 否 | 原因输入框标签，默认"退款原因" |
| `reasonPlaceholder` | `string` | 否 | 原因占位文案 |

弹窗内明细固定三行：**已付 / 应退 / 保留**；其后为规则说明、退款渠道与到账时间、必填原因多行文本框（上限 200 字，带字数统计），并提示"该原因将同步告知主人"。金额组件内按 `分 → ¥xx.xx` 格式化。

### 2.5 使用示例

**普通确认（清洁消毒）**

```vue
<PnConfirmDialog
  v-model="cleanDialogVisible"
  title="确认清洁消毒"
  description="确认已完成该房位的清洁消毒？"
  confirm-text="确认完成"
  danger
  @confirm="onConfirmClean"
/>
```

```js
async function onConfirmClean() {
  // 调用 staffApi 提交；组件 loading 由父级控制
}
```

**退款确认（结构化明细）**

```vue
<PnConfirmDialog
  v-model="refundDialogVisible"
  v-model:reason="refundReason"
  title="取消订单并退款"
  danger
  :loading="refunding"
  :refund="refundDetail"
  @confirm="onConfirmRefund"
/>
```

```js
const refundDialogVisible = ref(false)
const refundReason = ref('')
const refunding = ref(false)

const refundDetail = ref({
  paidCents: 32000,          // 已付 ¥320.00
  refundableCents: 28800,   // 应退 ¥288.00
  retainedCents: 3200,       // 保留 ¥32.00
  ruleNote: '已发生的接送 / 陪护费用按规则扣除，剩余金额原路退回。',
  channel: '原路退回',
  arrivalNote: '1–3 个工作日到账',
  reasonRequired: true,
  reasonLabel: '退款原因',
  reasonPlaceholder: '请填写取消 / 退款原因，将同步告知主人'
})

async function onConfirmRefund({ reason }) {
  refunding.value = true
  try {
    await staffApi.post(`/staff/orders/${order.id}/cancel`, {
      version: order.version,
      reason
    }, { idempotencyKey: idempotencyKey() })
    refundDialogVisible.value = false
    refundReason.value = ''   // 成功后清空原因，避免下次回显
    // 刷新列表 / 房态
  } finally {
    refunding.value = false
  }
}
```

### 2.6 window.confirm 迁移指引

- 凡 `if (confirm('...'))` 破坏性操作，替换为 `PnConfirmDialog`；确认动作放到 `@confirm` 回调。
- 退款 / 取消预订类必须传 `refund` 明细，不得只用一句确认文案。
- 提交期间用 `loading` 防重复点击；成功后关闭弹窗并清空原因。
- 概念稿参考：管理端·退款确认弹窗 https://aka.doubaocdn.com/s/ksfkPGM4Om

---

## 3. PnPagination 统一分页组件

### 3.1 文件与导入

- 文件：`src/components/petnest/PnPagination.vue`
- 基于 `el-pagination` 封装：页码 / 总数 / 跳页 / 页大小统一。
- 替代现有三套手写分页样式；默认页大小 **20**（`DEFAULT_PAGE_SIZE`）。

```js
import PnPagination from '@/components/petnest/PnPagination.vue'
```

### 3.2 Props

| 名称 | 类型 | 默认值 | 说明 |
| --- | --- | --- | --- |
| `total` | `number` | 必填 | 数据总条数 |
| `page` | `number` | `1` | 当前页码，`v-model:page`，从 1 开始 |
| `pageSize` | `number` | `DEFAULT_PAGE_SIZE`（20） | 每页条数，`v-model:page-size` |
| `pageSizes` | `number[]` | `[10, 20, 30, 50]` | 可选每页条数 |
| `layout` | `string` | `'total, sizes, prev, pager, next, jumper'` | el-pagination 布局，默认含总数 / 页大小 / 翻页 / 跳页 |
| `background` | `boolean` | `true` | 是否带背景色 |
| `disabled` | `boolean` | `false` | 是否禁用 |
| `pagerCount` | `number` | `7` | 页码按钮数量（移动端建议 5） |
| `hideIfEmpty` | `boolean` | `false` | 总数为 0 时是否隐藏整个分页 |

### 3.3 Events

| 事件 | 回调参数 | 说明 |
| --- | --- | --- |
| `update:page` | `number` | 页码变化（配合 `v-model:page`） |
| `update:page-size` | `number` | 页大小变化（配合 `v-model:page-size`） |
| `change` | `{ page: number, pageSize: number }` | 翻页或切页大小后触发 |
| `size-change` | `number` | 仅页大小变化时触发 |

- 切换页大小后，若当前页超出总页数，自动回到第 1 页。

### 3.4 使用示例

```vue
<PnPagination
  v-model:page="page"
  v-model:page-size="pageSize"
  :total="total"
  @change="loadOrders"
/>
```

```js
import { ref } from 'vue'
import PnPagination from '@/components/petnest/PnPagination.vue'
import { staffApi, DEFAULT_PAGE_SIZE } from '@/utils/staffApi'

const page = ref(1)
const pageSize = ref(DEFAULT_PAGE_SIZE)
const total = ref(0)

async function loadOrders() {
  const data = await staffApi.get('/staff/orders', {
    params: { page: page.value, size: pageSize.value }
  })
  orders.value = data.items
  total.value = data.total
}
```

---

## 4. 上海时区工具（shanghaiTime）

### 4.1 文件与导入

- 文件：`src/utils/shanghaiTime.js`
- 收敛原先散落在各业务页的手写换算（`Date.now()+8*3600000`、Intl sv-SE、`getUTC` 手拼等）。**业务页禁止再自行加减时区偏移**，日期 / 时间展示一律走本工具。

```js
import {
  SHANGHAI_TZ,
  shanghaiDay,
  todayShanghai,
  formatShanghai,
  addShanghaiDays,
  compareShanghaiDay,
  isTodayShanghai,
  toDateInputValue
} from '@/utils/shanghaiTime'
```

### 4.2 函数表

| 函数 | 签名 | 返回 | 说明 |
| --- | --- | --- | --- |
| `SHANGHAI_TZ` | 常量 | `'Asia/Shanghai'` | 时区标识 |
| `shanghaiDay` | `(instant?, offsetDays?) => string` | `YYYY-MM-DD` | 取上海时区日期；`offsetDays` 相对基准日天数偏移（正往后 / 负往前） |
| `todayShanghai` | `() => string` | `YYYY-MM-DD` | 门店今天（上海时区） |
| `formatShanghai` | `(instant, withSeconds?) => string` | `YYYY-MM-DD HH:mm`（或带秒） | 时刻格式化为上海时区展示时间 |
| `addShanghaiDays` | `(dateStr: string, days: number) => string` | `YYYY-MM-DD` | 日期字符串加天数（可负），按上海本地日期解析，不涉 UTC 偏移 |
| `compareShanghaiDay` | `(a: string, b: string) => number` | `-1 / 0 / 1` | 比较两个 `YYYY-MM-DD` 字符串 |
| `isTodayShanghai` | `(dateStr: string) => boolean` | — | 是否门店今天（上海时区） |
| `toDateInputValue` | `(instant) => string` | `YYYY-MM-DD` | 转日期输入框（`<input type="date">`）所需值 |

### 4.3 约定与示例

- 日期型字段（入住 / 离店日期、房态日）只使用 `YYYY-MM-DD` 字符串，以门店上海时区为准。
- 入参 `instant` 可为 `Date`、ISO 字符串或时间戳。

```js
import { todayShanghai, addShanghaiDays, formatShanghai, compareShanghaiDay } from '@/utils/shanghaiTime'

const today = todayShanghai()                 // 例：2026-12-21
const weekLater = addShanghaiDays(today, 7)    // 例：2026-12-28
const openedAt = formatShanghai(order.checkInAt)        // 2026-12-21 14:30
const openedAtSec = formatShanghai(order.checkInAt, true) // 2026-12-21 14:30:05
const isAfter = compareShanghaiDay(a, b) > 0
```

> 注意：现有 Dashboard / Care 把"今天"在 setup 时算一次，跨午夜不刷新；该问题由对应业务 Agent 改造，本工具只提供时区安全的换算。

---

## 5. module.vue 注册与懒加载机制

### 5.1 机制

- 文件：`src/views/petnest/module.vue`
- 原先静态 import 全部 11 个 section，进任一业务页即加载全部业务代码；现已改为 `defineAsyncComponent(() => import('./Xxx.vue'))` 按 section 懒加载，每个页面独立 chunk。
- 当前 section 由路由 `meta.petnestSection` 决定；模板按 section 条件渲染对应异步组件，并透传 `token` 与权限判断结果。

### 5.2 Section 登记表

| `petnestSection` | 异步组件 | 权限（`user.permissions`） | 备注 |
| --- | --- | --- | --- |
| `workspace` | `Dashboard.vue` | `staff:order:manage` / `staff:iot:manage` / `staff:care:manage` 透传 | 工作台首页 |
| `booking` | `Bookings.vue` | — | 预订工作台 |
| `owners` | `OwnerDirectory.vue` | `staff:pet:manage` | 主人名录 |
| `health` | `Health.vue` | `staff:pet:manage` | 健康台账 |
| `inventory` | `Inventory.vue` | — | 库存 / 房型 / 房位 |
| `care` | `Care.vue` | `staff:report:publish` | 照护打卡 |
| `incidents` | `Incidents.vue` | `staff:care:manage` | 事件工单 |
| `ai` | `Ai.vue` | `staff:ai:assess` / `staff:knowledge:manage` | AI 评估 / 知识库 |
| `devices` | `Device.vue` | — | 设备监控 |
| `notifications` | `Notifications.vue` | — | 消息通知 |
| `users` / `roles` / `menus` | `SystemAdmin.vue` | `staff:system:manage` | 系统管理（按 section 切换） |
| `storeConfig` | `StoreConfig.vue` | — | 门店配置页（基础价 / 日期规则 / 服务费） |

### 5.3 新增 Section 步骤

1. 在 `src/views/petnest/` 新建页面组件（或复用既有组件）。
2. 在 `module.vue` 顶部用 `defineAsyncComponent(() => import('./Xxx.vue'))` 注册。
3. 在模板按 section 条件渲染，补齐权限判断与 props。
4. 路由：在 `src/router/index.js` 的 `/petnest` 子路由登记一条记录（见 5.4），或由后端菜单返回 `component: 'petnest/module'` + `meta.petnestSection`。
5. 在本文档 5.2 登记表补一行。

### 5.4 门店配置 Section

| 项 | 值 |
| --- | --- |
| 路由路径 | `/petnest/store-config` |
| 路由 name | `PetNestStoreConfig` |
| `meta.title` | `门店配置` |
| `meta.petnestSection` | `storeConfig` |
| 组件 | `StoreConfig.vue`（懒加载，门店配置页） |
| 权限 | 暂不校验（后续按需要加 `staff:config:manage` 之类权限） |

- 常量路由已在 `src/router/index.js` 登记，深链可直达；侧边栏入口由后端菜单配置返回（菜单接口 `/api/v1/staff/routers`，本包不改后端契约）。
- `StoreConfig.vue` 承载基础价 / 日期覆盖规则 / 服务费项目配置：接口走 `staffApi`，删除确认复用 `PnConfirmDialog`，金额格式化复用 `./bookings/common` 导出的 `money`；页面保留 `token` 入参，登录态由 staffApi 自动携带。

---

## 6. 主题令牌与可复用样式类

### 6.1 设计令牌（单一来源）

令牌定义在 `src/assets/styles/petnest-theme.scss` 的 `:root`，为管理端唯一颜色 / 形状 / 字体来源；业务页使用 CSS 变量引用，**禁止散落裸色值**。与 mini 端品牌值保持一致，但不建跨目录共享包。

**品牌四色（与 mini 端一致）**

| 令牌 | 值 | 用途 |
| --- | --- | --- |
| `--pn-paper` | `#faf6ef` | 暖纸 / 页面底色 |
| `--pn-brand-600` | `#94401e` | 陶土棕（主色 / 主按钮 / 主文字链接） |
| `--pn-accent` | `#f4a93c` | 号牌黄（高亮 / 徽标 / 展示数字底） |
| `--pn-ink-900` | `#30271f` | 墨棕（主要文字） |

**纸面 / 墨色 / 线**

| 令牌 | 值 |
| --- | --- |
| `--pn-surface` | `#ffffff`（票面白：卡片 / 表格 / 弹层） |
| `--pn-surface-soft` | `#fffaf4` |
| `--pn-surface-muted` | `#e7e3d6`（凹槽 / 票根副券） |
| `--pn-bg-page` | `var(--pn-paper)` |
| `--pn-ink-600` | `#605449` |
| `--pn-ink-500` | `#68594b` |
| `--pn-ink-400` | `#756355` |
| `--pn-ink-invert` | `#fffaf4` |
| `--pn-line-soft` | `#e5dacf` |
| `--pn-line-faint` | `#e4e1d5` |
| `--pn-line-control` | `#9c8977` |

**品牌阶梯**

| 令牌 | 值 |
| --- | --- |
| `--pn-brand-900` | `#552812` |
| `--pn-brand-700` | `#793116` |
| `--pn-brand-500` | `#ad5027` |
| `--pn-brand-100` | `#fbdcc4` |
| `--pn-brand-50` | `#fff0e3` |
| `--pn-accent-soft` | `#fce7bf`（其上文字 `#8a4b0b`，对比度 5.60:1） |

**功能色**

| 令牌 | 值 | 备注 |
| --- | --- | --- |
| `--pn-success` | `#1c7a4e` | 回执绿（白字 5.33:1） |
| `--pn-success-deep` | `#16603d` | 淡绿底 6.48:1 |
| `--pn-success-bg` | `#dff2e6` | |
| `--pn-warning` | `#8a4b0b` | 警示文字（黄底 5.60:1 / 纸 6.7:1） |
| `--pn-warning-icon` | `#b26a12` | 非文字图标（白底 4.23:1） |
| `--pn-warning-bg` | `#fce7bf` | |
| `--pn-danger` | `#b8341f` | 邮戳红-文字（纸 5.19:1） |
| `--pn-danger-fill` | `#c93b2a` | 邮戳红-实底（白字 5.07:1） |
| `--pn-danger-deep` | `#8f2417` | |
| `--pn-danger-bg` | `#fbe5df` | 其上文字 `#b8341f`（4.90:1） |
| `--pn-info` | `#44508f` | 信息蓝灰（白 7.53:1 / 淡底 6.29:1） |
| `--pn-info-bg` | `#e8eaf7` | |

**形状 / 层次 / 字体**

| 令牌 | 值 |
| --- | --- |
| `--pn-radius-ticket` | `10px` |
| `--pn-radius-card` | `18px` |
| `--pn-radius-control` | `12px` |
| `--pn-shadow-card` | `0 4px 16px rgba(82, 48, 20, .05)` |
| `--pn-shadow-pop` | `0 18px 48px rgba(21, 26, 45, 0.16)` |
| `--pn-ring` | `0 0 0 3px rgba(148, 64, 30, .22)` |
| `--pn-ring-accent` | `0 0 0 3px rgba(244, 169, 60, 0.6)` |
| `--pn-font-display` | `'ZCOOL QingKe HuangYou', 'PingFang SC', ...` |
| `--pn-font-text` | `'Noto Sans SC', 'MiSans', ...` |
| `--pn-font-mono` | `'JetBrains Mono', 'IBM Plex Mono', Consolas, ...` |

> 对比度注释保留在令牌旁；无障碍 `prefers-reduced-motion` 降级规则已在主题文件末尾提供。

### 6.2 可复用样式类清单

新布局优先复用以下主题类，不要在页面内重复写卡片 / 标题 / 灰色文字样式：

| 类名 | 用途 |
| --- | --- |
| `.pn-card` | 票面白卡片（边框 / 圆角 / 阴影 / 内边距） |
| `.pn-page-head` | 页头容器（标题 + 操作区，两端对齐可换行） |
| `.pn-page-title` | 页面大标题（24px / 700） |
| `.pn-page-desc` | 页头描述文字 |
| `.pn-card-head` | 卡片头（标题 + 操作区） |
| `.pn-card-title` | 卡片标题（18px / 600） |
| `.pn-muted` | 次要说明文字（14px / 墨 600） |
| `.pn-toolbar` | 工具栏容器（表单控件横向排列可换行） |
| `.pn-field` | 表单项（label + 控件网格） |
| `.pn-form-grid` | 双列表单网格（窄屏单列） |
| `.pn-grid-2` / `.pn-grid-3` | 两列 / 三列栅格 |
| `.pn-stack` | 纵向堆叠间距 |
| `.pn-tag` | 圆角标签（`data-tone="success|warning|danger|info"`） |
| `.pn-tabs` / `.pn-tab` | 分段选项卡容器 / 选项项（`.is-active` 选中态） |
| `.pn-empty` | 空状态占位 |
| `.pn-perf` | 展示数字 / 号牌（黄底墨字等宽数字，≥24px 展示位） |
| `.pn-stamp` | 邮戳徽章（`data-tone="recovered"` 恢复态） |
| `.pill-hatch` / `.pill-mute` / `.pill-leaf` / `.pill-info` / `.pill-indigo` / `.pill-indigo-line` / `.pill-stamp` / `.pill-ghost` | 状态胶囊 |
| `.pn-rack` / `.pn-rack__cell--*` | 房态看板格（occupied / cleaning / reserved / mute） |
| `.pn-ledger` | 台账表格（时间 / 编码等宽数字） |

### 6.3 主题清理指引（交业务 Agent 执行）

本包已在主题文件内完成：

- 去除重复的号牌黄别名（`--pn-warm-accent`、`--pn-warm` 已删，统一用 `--pn-accent`）。
- 删除冗余的 `.el-menu` `border-right: 0 !important`（若依基件本就 `border: none`）。
- 补充 `prefers-reduced-motion` 降级规则；保留全部对比度注释。
- 原生 `select` 箭头在主题内只保留一份规范规则（`appearance: none` + 统一 data-URI 箭头）。

**仍属后续 Agent 5 范围（本包未动）**：

- `Bookings.vue` 页面内整段 `!important` 强改原生 select / input 的样式，以及页面内重复的两份箭头 data-URI CSS。清理时应删除页面内覆盖，控件统一走 Element Plus 或主题 `.pn-field` / 原生控件规范规则；不要把第二份箭头 CSS 留在页面里。
- 主题内剩余的 `!important` 多为覆盖若依 `sidebar.scss`（ID 选择器 + `!important`）所必需，注释已说明；非必要不要再新增 `!important`。

---

## 7. 边界、约定与遗留

### 7.1 本包未改动

- 业务页 `Bookings.vue` / `Device.vue` / `Care.vue` / `Health.vue` / `Dashboard.vue` 内容与样式（后续 Agent 独占）。
- `petnest-mini`、`petnest-server` 全部文件；后端 API 契约、错误码、接口路径不变。
- 若依死代码（`views/system` / `monitor` / `tool`、`register.vue`、闲置依赖等）未删除，避免与后续 Agent 7 的路由 / 引用清理冲突。

### 7.2 迁移期约定

- 旧业务页仍通过 `props.token` 调裸 fetch；本包不强制一次性迁移，新代码一律走 staffApi + 基建组件。
- 错误文案统一来自 staffApi 归一化错误；页面内不要再维护英文常量到中文的散装映射（逐步收敛到 `CODE_MESSAGES`）。
- 列表分页一律使用 `PnPagination`，默认页大小 20；页大小可选 `[10, 20, 30, 50]`。

### 7.3 已知遗留

- 工作台 / 照护页"今天"在 setup 时固化、跨午夜不刷新；设备轮询无 `visibilitychange` 暂停。属业务页改造范围（Agent 7 / Agent 6），本基建包不处理。
- 主题内若依壳子（侧栏 / 顶栏）覆盖样式仍带 `!important`，待若依死代码清理后复核是否可下沉为普通选择器。

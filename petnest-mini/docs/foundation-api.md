# petnest-mini 基建接口说明（Foundation API）

> 主人端 H5 与微信小程序的页面、服务、状态和共享组件约定。H5 登录表单依赖演示服务的健康响应，微信授权和订阅还需独立联调。参见[页面与权限](../../docs/02-产品设计/主人端与权限.md)。 后端路径见 [HTTP 接口索引](../../docs/05-接口文档/接口索引.md)。

---

## 1. 目录结构

```
src/
├── App.vue                      # 全局令牌/样式/启动会话恢复/未读轮询
├── main.js
├── manifest.json
├── pages.json                   # 路由表 + 原生 tabBar
├── services/
│   ├── api.js                   # 统一请求层（Bearer/超时/401/错误码兜底）
│   ├── session.js               # 平台会话单例（H5 演示 / MP 微信）
│   ├── demo-owner-session.js    # H5 演示账号会话（持久化 + 恢复）
│   ├── wechat-owner-session.js  # 微信小程序会话（持久化 + 恢复）
│   ├── store.js                 # 轻量 reactive 全局状态 + 本地存储
│   ├── constants.js              # 状态/错误码中文映射收敛
│   ├── time.js                   # 上海时区日期工具
│   ├── guard.js                  # 页面登录态守卫
│   ├── nav.js                    # 跨 tab / 二级页导航封装
│   ├── pet-label.js              # 宠物标签（既有，未改动）
│   └── wx-subscribe.js           # 微信订阅消息配置门控（H5 空实现，仅小程序端授权）
├── pages/
│   ├── home/home.vue            # 首页（tab 0）
│   ├── booking/booking.vue       # 寄养预约（tab 1，包装 Booking.vue）
│   ├── care/care.vue            # 每日照护（tab 2，包装 Care.vue）
│   ├── mine/mine.vue            # 我的（tab 3）
│   ├── chat/chat.vue            # 寄养客服（二级，包装 Chat.vue）
│   ├── notifications/notifications.vue  # 消息通知（二级，包装 Notifications.vue）
│   ├── pets/pets.vue             # 宠物档案（二级，包装 Pets.vue）
│   └── login/login.vue           # 登录（未登录 reLaunch 到此）
├── components/
│   ├── shared/                  # 基建共享组件（新）
│   │   ├── PnFeedback.vue
│   │   ├── PnDatePicker.vue
│   │   └── PnReasonSheet.vue
│   ├── Booking.vue Care.vue Chat.vue Notifications.vue Pets.vue  # 波次 2 独占，基建未改
├── static/                      # 双端共用静态资源（图标、图片）
└── h5-assets/                   # 仅 H5 资源（字体分片，不进小程序包）
    └── fonts/pn/                # 93 个 woff2 + fonts.css
```

---

## 2. 路由表

tabBar 四项见 `pages.json`；二级页通过 `uni.navigateTo` 进入。页面传参优先走 `store`（tabBar 页面无法用 URL query 传参），query 仅作补充。

| 路径 | 页面 | 类型 | 入参 | 包装的旧组件 |
| --- | --- | --- | --- | --- |
| `/pages/home/home` | 首页 | tabBar 0 | 无 | 内置编排（无旧组件） |
| `/pages/booking/booking` | 寄养预约 | tabBar 1 | `mode`：`reserve`（默认）/ `orders`；`orderId`：聚焦订单 | `Booking.vue` |
| `/pages/care/care` | 每日照护 | tabBar 2 | `orderId`：定位照护订单 | `Care.vue` |
| `/pages/mine/mine` | 我的 | tabBar 3 | 无 | 内置编排 |
| `/pages/chat/chat` | 寄养客服 | 二级 `navigateTo` | 无 | `Chat.vue` |
| `/pages/notifications/notifications` | 消息通知 | 二级 `navigateTo` | 无 | `Notifications.vue` |
| `/pages/pets/pets` | 宠物档案 | 二级 `navigateTo` | 无 | `Pets.vue` |
| `/pages/login/login` | 登录 | 未登录 `reLaunch` | 无 | 内置编排 |

### 2.1 导航封装（`services/nav.js`）

tabBar 页面之间跳转用 `switchTab`，参数经 store 暂存；二级页用 `navigateTo`。

```js
import { goTabBooking, goTabCare, goPage } from '@/services/nav.js'

// 跳寄养 tab：mode='reserve' | 'orders'，orderId 可选聚焦订单
goTabBooking('orders', orderId)
// 跳照护 tab：定位订单
goTabCare(orderId)
// 二级页
goPage('/pages/chat/chat')
goPage('/pages/notifications/notifications')
goPage('/pages/pets/pets')
```

store 中被导航写入的字段：

- `store.bookingMode`：`'reserve' | 'orders'`，booking 页 onShow 读取。
- `store.pendingOrderId`：待聚焦/定位的订单 id，booking、care 页读取后保留，下次导航覆盖。

### 2.2 页面登录态守卫（`services/guard.js`）

每个页面 `onShow`（或 `onLoad`）调用 `ensureOwner()`：会话未就绪返回 `false` 等待；未登录 `uni.reLaunch` 到 `/pages/login/login`。

```js
import { onShow } from '@dcloudio/uni-app'
import { ensureOwner } from '@/services/guard.js'
onShow(() => { ensureOwner() })
```

---

## 3. 请求层（`services/api.js`）

### 3.1 函数签名

```js
import { request } from '@/services/api.js'

request(path, options): Promise<{ statusCode: number, data?: any }>
```

- `path`：以 `/` 开头的业务路径，自动拼接 `/api/v1` 前缀（SSE 流式为 `/api/v1/owner/chat/stream`）。
- 返回值结构与既有调用方约定一致：`{ statusCode, data }`，业务代码自行按 `statusCode` 分支。

### 3.2 options

| 字段 | 类型 | 默认 | 说明 |
| --- | --- | --- | --- |
| `token` | string | `store.token` | 覆盖默认令牌；统一附 `Authorization: Bearer <token>` |
| `method` | string | `'GET'` | GET/POST/PATCH/... |
| `data` | object | — | 请求体 |
| `headers` | object | `{}` | 自定义请求头；`Idempotency-Key` 由此透传 |
| `onDelta` | Function | — | 流式回复回调（客服 SSE），传入后走流式通道 |
| `onTask` | Function | — | 流式句柄回调：收到带 `abort()` 的任务句柄，用于中止生成（**仅 `onDelta` 流式通道生效**，普通请求不触发） |
| `responseType` | string | — | `arraybuffer` 等（照片拉取） |
| `skipAuthRedirect` | boolean | `false` | `true` 时 401 不清会话、不跳登录（登录/登出请求用） |
| `timeout` | number | 普通 10000 / 流式 90000 | 自定义超时毫秒 |

### 3.3 统一行为

- **Bearer**：自动携带 store 令牌；`options.token` 可覆盖。
- **超时**：普通请求 10s，流式 90s；超时 reject `Error('请求超时，请稍后重试')`。
- **断网**：reject `Error('无法连接服务，请检查网络后重试')`。
- **401**：清除本地会话（令牌 + 身份 + 内存状态）并 `uni.reLaunch({ url: '/pages/login/login' })`；`skipAuthRedirect: true` 跳过。
- **错误码中文兜底**：`resolveMessage(code, fallback)` 内部走 `constants.messageForCode`；后端业务码未命中返回兜底文案 `'请求失败，请稍后重试'`。
- 微信开发者工具默认使用 `http://127.0.0.1:8080`。可在 `.env.local` 用 `VITE_PUBLIC_API_BASE` 指定 HTTP 或 HTTPS 地址。服务开启演示模式时点击“进入本地演示”即可登录。

### 3.4 中止流式生成（停止生成）

仅流式通道（`onDelta`）支持。传入 `onTask` 回调持有句柄，需要停止时调用 `task.abort()` 真正中止底层网络流：

- H5：句柄为 `{ abort() }`，内部包装 `AbortController`，中止底层 `fetch` 流。
- MP：句柄为 `wx.request` 返回的 `requestTask`，自带 `.abort()`，中止分块请求。
- 中止后 Promise 按流式异常路径 reject；调用方应自行清空在途分片文案，不要把用户主动中止误报为请求失败。
- 普通非流式请求不触发 `onTask`，行为与超时/401 逻辑不变。

**示例**（经 `session.authenticatedRequest` 透传，与客服发送逻辑一致）：

```js
let streamTask = null

const r = await session.authenticatedRequest('/owner/chat/messages', {
  method: 'POST',
  onDelta: part => { /* 增量追加到回复 */ },
  onTask: task => { streamTask = task },
  headers: { 'Idempotency-Key': key },
  data: body
})

// 点击“停止生成”
function stop() {
  if (streamTask) streamTask.abort()
  streamTask = null
}
```

### 3.5 既有能力保留方式（不要在业务层重新实现）

- **幂等键**：调用方在 `headers['Idempotency-Key']` 传入，请求层原样透传；下单/支付/续住/取消的键生成与复用逻辑在各组件内保留。
- **乐观锁冲突恢复**：`version` 字段由调用方放进请求体；409 + `VERSION_CONFLICT` 的最新版本回显与二次确认逻辑保留在组件内。
- **请求序列号防竞态**：组件内部自增序号（如 `quoteSeq` / `orderSeq` / `requestId`）比对丢弃在途旧响应；请求层不干预。
- **流式 SSE**：H5 走 `fetch` ReadableStream；MP 走 `wx.request` `enableChunked`，帧解码逻辑与原有实现一致。

### 3.6 错误码映射辅助

```js
import { resolveMessage, messageForCode } from '@/services/api.js'   // resolveMessage 透传
import { messageForCode } from '@/services/constants.js'

const text = messageForCode(r.data?.code, '操作失败，请重试')
```

---

## 4. 会话模块（`services/session.js`）

### 4.1 单例获取

```js
import { session } from '@/services/session.js'
```

- H5：`createDemoOwnerSession()`；MP-WEIXIN：`createWechatOwnerSession()`。页面/组件统一从 `session.js` 取，保证令牌闭包全局唯一。

### 4.2 方法

| 方法 | 说明 |
| --- | --- |
| `login(username, password)`（H5）/ `login(phoneCode)`（MP） | 登录成功后持久化令牌与身份，返回身份对象；失败抛 `Error(中文文案)` |
| `logout()` | 调 `/auth/logout`（失败不阻断），清除本地会话与内存状态 |
| `authenticatedRequest(path, options)` | 等价于 `request(path, { ...options, token })`，业务页统一用它发请求 |
| `getToken()` | 取当前令牌（一般不用直接调） |

### 4.3 持久化与启动恢复

- 存储键：`pn:owner:token`、`pn:owner:identity`（`uni.setStorageSync`）。
- App 启动 `App.vue onLaunch → bootstrap()`：读本地令牌 → 调 `/auth/me` 校验；有效则回写身份，无效清会话。校验完成后置 `store.authReady = true`，页面守卫据此放行。
- 登录成功后那次 `/auth/me` **显式携带刚签发令牌**（`options.token` 覆盖机制），不依赖此时尚未写入的 `store.token`；避免全新登录裸请求 401。
- 401 由请求层统一 `clearLocal()`；登出同样清理。

### 4.4 业务页典型用法

```js
const result = await session.authenticatedRequest('/owner/orders?size=20&page=1')
if (result.statusCode !== 200) { /* 按 messageForCode 提示 */ }
```

---

## 5. 全局状态（`services/store.js`）

轻量 `reactive`，未引入 pinia。组件内部直接订阅 `store.petsVersion / store.ordersVersion`（`watch`）并按需维护各自列表；页面不再经 props 传递版本号。store 同时保留版本号与共享缓存。

### 5.1 状态字段

```js
import { store } from '@/services/store.js'

store = reactive({
  authReady: false,      // App 启动会话检查是否完成
  owner: null,           // 身份对象（/auth/me 返回），未登录 null
  token: '',             // 当前访问令牌
  pets: [],              // 共享宠物缓存（预留；组件内部列表仍各自维护）
  orders: [],            // 共享订单缓存
  petsVersion: 0,        // 宠物数据版本号，变更自增
  ordersVersion: 0,      // 订单数据版本号，变更自增
  unread: 0,             // 未读通知数
  recentOrder: null,     // 首页近期订单（CHECKED_IN 优先，其次 RESERVED）
  bookingMode: 'reserve',// 寄养 tab 待展示模式
  pendingOrderId: ''     // 跨 tab 待聚焦/定位订单 id
})
```

### 5.2 动作导出

| 函数 | 说明 |
| --- | --- |
| `setOwner(owner)` | 设置身份 |
| `clearSession()` | 清空内存会话状态（不清本地存储） |
| `bumpPets()` | `petsVersion++`，通知宠物数据变更 |
| `bumpOrders()` | `ordersVersion++`，通知订单数据变更 |
| `setUnread(count)` | 写入未读数（非正数归 0） |
| `setRecentOrder(order)` | 写入首页近期订单 |
| `persistLocal(token, owner)` | 持久化令牌/身份并同步内存 |
| `clearLocal()` | 清本地存储 + 内存状态 |
| `readLocal()` | 读本地 `{ token, owner }` |

### 5.3 版本号广播衔接

组件内部直接 `import { store } from '../services/store.js'` 并 `watch(() => store.petsVersion / store.ordersVersion, ...)`（见第 8 节各组件 Props 表；版本号已不再经 props 传递）。业务变更时调 `bumpPets() / bumpOrders()` 自增版本号触发组件刷新，替代旧的 prop 钻透计数器。

---

## 6. 常量映射清单（`services/constants.js`）

收敛此前散落在 Booking / Care / Chat / Notifications / Pets 内的手抄映射。**旧组件暂未改动，仍带本地副本；波次 2 接入时统一替换为下列导出。**

| 导出 | 内容 |
| --- | --- |
| `ORDER_STATUS_MAP` | `RESERVED 待入住 / CHECKED_IN 寄养中 / CHECKED_OUT 已离店 / CANCELLED 已取消` |
| `PAYMENT_STATUS_MAP` | `UNPAID 未支付 / PAID 已支付 / PARTIALLY_PAID 待补款 / PARTIAL_REFUND 部分退款 / REFUNDED 已退款` |
| `NOTIFICATION_KIND_MAP` | 预约/入住/日报/照护/离店/告警/照护到期/异常跟进/健康档案 |
| `HEALTH_STATUS_MAP` | `VALID 有效 / EXPIRED 已过期 / MISSING 未填写` |
| `SPECIES_MAP` | 物种枚举码 → 中文（唯一映射来源）：`DOG 狗狗 / CAT 猫咪 / RABBIT 兔子 / BIRD 鸟类 / HAMSTER 仓鼠 / REPTILE 爬宠 / OTHER 其他` |
| `speciesLabel(code)` | 按物种码取中文文案；未知 / 空码返回空串（禁止英文枚举直出，展示处缺省不渲染） |
| `CHAT_SOURCE_MAP` | 本地规则演示/缺少可核实依据/请补充查询条件/自建 AI 客服/自建数据查询 |
| `BILLING_ERROR_MAP` | 价格未配置/金额不一致/已结清/幂等不一致/版本冲突/宠物冲突/房位冲突/状态已变/已评价/未找到/日期无效/参数无效/标识无效 |
| `CHAT_ERROR_MAP` | AI 鉴权失败/限流/不可用/流中断/路由失败/输出异常/未配置/未找到 |
| `ERROR_CODE_MAP` | 合并账单码 + 客服码 + 通用会话/资源/参数码（401/403/404/422 等） |
| `FALLBACK_REQUEST_MESSAGE` | `'请求失败，请稍后重试'` |
| `messageForCode(code, fallback?)` | 按码取中文文案，未命中返回 fallback |
| `FEEDBACK_TONE` | `success / warning / error / info` 枚举 |

---

## 7. 时区工具（`services/time.js`）

口径：门店时区 Asia/Shanghai（UTC+08:00），客户端仅用于展示与表单校验，服务端最终裁决。收敛手写 `Date.now()+8*3600000`、`getUTC*` 拼接、`Intl sv-SE` 等实现。

| 函数 | 签名 | 说明 |
| --- | --- | --- |
| `shanghaiDateText` | `(offsetDays = 0) => 'YYYY-MM-DD'` | 上海今天（或偏移 n 天）日期文本 |
| `isValidDayText` | `(value: string) => boolean` | 校验合法 `YYYY-MM-DD`（排除 2 月 30 日等） |
| `shanghaiDayRange` | `(dayText: string) => { from, to }` | 上海某日 00:00(+08:00) 到次日 00:00 的 UTC ISO 区间；非法日期抛 `Error('INVALID_DATE')` |
| `formatClock` | `(value) => string` | 时间戳格式化为 `MM-DD HH:mm`（本地时区，列表展示用） |

---

## 8. 旧组件接线契约（页面包装方式）

> 以下五个组件的 props/emits 契约以本表为准。版本号广播已收敛：`Booking / Care / Chat` 组件内部直接订阅 `store.petsVersion / store.ordersVersion`，页面不再传 `pets-version` / `orders-version`；如波次 2 发现契约在新路由下无法工作，做最小接线级修改并在验收报告单列。

### 8.1 Booking.vue（寄养预约）

文件：`src/components/Booking.vue`

**Props**

| prop | 类型 | 来源 | 说明 |
| --- | --- | --- | --- |
| `api` | Function | `session.authenticatedRequest` | 请求函数 |
| `mode` | String | 页面本地 ref（`v-model:mode`） | `reserve` / `orders` |
| `focusOrderId` | String | `store.pendingOrderId`（query 补充） | 聚焦并展开指定订单 |

> 宠物数据变更刷新：组件内部 `watch(() => store.petsVersion, () => loadPets(false))`，无需 `petsVersion` prop。

**Emits**

| 事件 | 接线 |
| --- | --- |
| `profile` | 跳转 `/pages/pets/pets` |
| `orders-changed` | `bumpOrders()` |
| `update:mode` | `v-model:mode` 双向绑定本地 ref |

页面包装参考：

```vue
<Booking
  :api="session.authenticatedRequest"
  v-model:mode="mode"
  :focus-order-id="focusOrderId"
  @profile="onProfile"
  @orders-changed="onOrdersChanged"
/>
```

### 8.2 Care.vue（每日照护）

文件：`src/components/Care.vue`

**Props**

| prop | 类型 | 来源 | 说明 |
| --- | --- | --- | --- |
| `api` | Function | `session.authenticatedRequest` | 请求函数 |
| `initialOrder` | String / Number | `store.pendingOrderId`（query 补充） | 初始定位订单 |

> 订单数据变更刷新：组件内部 `watch(() => store.ordersVersion, () => loadOrders(false))`，无需 `ordersVersion` prop。

**Emits**：无。

```vue
<Care
  :api="session.authenticatedRequest"
  :initial-order="initialOrder"
/>
```

### 8.3 Chat.vue（寄养客服）

文件：`src/components/Chat.vue`

**Props**

| prop | 类型 | 来源 |
| --- | --- | --- |
| `api` | Function | `session.authenticatedRequest` |

> 订单 / 宠物数据变更刷新：组件内部 `watch(() => store.ordersVersion, loadOrders)` 与 `watch(() => store.petsVersion, loadOrders)`，无需 `petsVersion` / `ordersVersion` prop。

**Emits**：无。

```vue
<Chat :api="session.authenticatedRequest" />
```

### 8.4 Notifications.vue（消息通知）

文件：`src/components/Notifications.vue`

**Props**

| prop | 类型 | 来源 | 说明 |
| --- | --- | --- | --- |
| `api` | Function | `session.authenticatedRequest` | 请求函数 |
| `active` | Boolean | `true` | 页面可见即加载（原 v-show 切换语义） |

**Emits**

| 事件 | 接线 |
| --- | --- |
| `open(item)` | `target==='CARE'` → `goTabCare(orderId)`；否则 `goTabBooking('orders', orderId)` |
| `unread(count)` | `setUnread(count)` |

```vue
<Notifications :api="session.authenticatedRequest" :active="true" @open="onOpen" @unread="onUnread" />
```

### 8.5 Pets.vue（宠物档案）

文件：`src/components/Pets.vue`

**Props**

| prop | 类型 | 来源 |
| --- | --- | --- |
| `api` | Function | `session.authenticatedRequest` |

**Emits**

| 事件 | 接线 |
| --- | --- |
| `changed` | `bumpPets()` |

```vue
<Pets :api="session.authenticatedRequest" @changed="bumpPets" />
```

---

## 9. 共享组件（`components/shared/`）

### 9.1 PnFeedback 结构化反馈条

替代“消息文本全等判断样式”的旧做法；用 `tone` 语义决定配色。

**Props**

| prop | 类型 | 默认 | 说明 |
| --- | --- | --- | --- |
| `tone` | `'success' \| 'warning' \| 'error' \| 'info'` | `'info'` | 成功绿 / 警告黄 / 错误红 / 提示靛蓝 |
| `text` | String | `''` | 反馈文本；为空时整条不渲染 |

**插槽**：默认插槽，可放操作按钮等附加内容。

**示例**

```vue
<PnFeedback tone="success" text="预订成功，待支付 ¥128.00" />
<PnFeedback tone="warning" :text="message" />
<PnFeedback tone="error" text="取消失败，请刷新订单后重试" />
<PnFeedback tone="info" text="已全部标为已读" />
```

> 迁移提示：旧 Booking.vue 内 `message === '预订成功'` 判断导致成功/退款误显黄色警告条，该 bug 本体由波次 3 修复；接入时应把反馈改为结构化对象 `{ tone, text }`，不要回到字符串全等判断。

### 9.2 PnDatePicker 页面内日期选择器

基于原生 `picker mode="date"` 封装，支持 min/max 约束。

**Props**

| prop | 类型 | 默认 | 说明 |
| --- | --- | --- | --- |
| `value` | String | `''` | 选中日期 `YYYY-MM-DD`（v-model） |
| `min` | String | `''` | 可选最早日期 |
| `max` | String | `''` | 可选最晚日期 |
| `label` | String | `''` | 前置标签（如“离店日期”） |
| `placeholder` | String | `'请选择日期'` | 空值占位 |
| `disabled` | Boolean | `false` | 禁用 |

**Events**

| 事件 | 载荷 | 说明 |
| --- | --- | --- |
| `update:value` | `string` | v-model 同步 |
| `change` | `string` | 确认选择日期 |

**示例**

```vue
<PnDatePicker v-model="departure" :min="arrival" label="离店日期" placeholder="请选择离店日期" />
```

### 9.3 PnReasonSheet 多行原因弹层

底部抽屉 + 多行 textarea，替代单行 editable modal（取消原因、续住说明等）。

**Props**

| prop | 类型 | 默认 | 说明 |
| --- | --- | --- | --- |
| `visible` | Boolean | `false` | 显隐（v-model:visible） |
| `title` | String | `'请填写原因'` | 标题 |
| `placeholder` | String | `'请填写补充说明'` | 输入占位 |
| `required` | Boolean | `true` | 必填时确认按钮空值禁用 |
| `maxlength` | Number | `200` | 最大字数 |

**Events**

| 事件 | 载荷 | 说明 |
| --- | --- | --- |
| `update:visible` | `boolean` | v-model 同步 |
| `confirm` | `string` | 确认，回过去首尾空白后的原因文本 |
| `cancel` | — | 取消/遮罩关闭 |

**示例**

```vue
<PnReasonSheet
  v-model:visible="reasonOpen"
  title="取消预订原因"
  placeholder="请说明取消原因"
  @confirm="submitCancel"
/>
```

```js
function submitCancel(reason) {
  // reason 为多行文本；调取消接口
}
```

---

## 10. 字体加载机制（不进小程序包）

- 字体源目录：`src/h5-assets/fonts/pn/`（93 个 woff2 分片 + `fonts.css`，站酷庆科黄油体 + JetBrains Mono，仅 H5 使用）。**已移出 `src/static`**。
- **条件加载**：`App.vue` 样式内 `@import url('./h5-assets/fonts/pn/fonts.css')` 包裹在 `/* #ifdef H5 */` 注释中；MP 构建时该块被编译期剔除，小程序产物不含字体引用。
- **Vite 哈希管线**：H5 构建由 Vite 自动把 `fonts.css` 引用的字体分片处理为 `assets/` 下的哈希副本（含少量 data-uri 内嵌字体）；**不做整目录静态拷贝**——整目录拷贝会产生无运行时引用的冗余负载。`vite.config.js` 内无字体拷贝插件。
- **核验口径**：H5 产物 CSS 内字体 URL 均有对应实体文件、无 404 引用；`dist/build/mp-weixin` 内无 `.woff2` 分片、无 `h5-assets` / `fonts` / `woff2` 引用。
- 品牌令牌（暖纸 `#faf6ef` / 陶土棕 `#94401e` / 号牌黄 `#f4a93c` / 墨棕 `#30271f`）、对比度注释、`prefers-reduced-motion`、safe-area 全部保留在 `App.vue` 全局样式。

---

## 11. 构建与验收命令

```bash
npm run build:h5          # H5 产物 dist/build/h5
npm run build:mp-weixin  # 小程序产物 dist/build/mp-weixin
```

验收口径：

- 两端构建均通过。
- MP 主包无字体分片；静态资源仅图标与 `boarding-dog.jpg`。
- 首页之外的页面按需加载：进入寄养/照护/客服等 tab 或二级页才拉取对应订单/宠物数据，消除登录后并发请求风暴。
- 刷新 H5 / 小程序冷启动后保持登录；401 统一清会话回登录页。

---

## 12. 后端同步契约增补（2026-12-21）

- **订单响应新增字段**（`/api/v1/owner/orders*`）：`ownerName`（主人显示名）、`ownerPhone`（主人手机号）、`species`（宠物物种枚举码，如 `DOG` / `CAT`）。主人端仅在 `species` 有中文映射时作为附加片段展示（`constants.speciesLabel`），未知码不显示；我的订单 / 照护订单主文案仍为「宠物名 · 日期区间 · 状态」结构，缺省时与原输出完全一致。
- **环境接口新增 `threshold`**（`GET /api/v1/owner/orders/{id}/environment`）：该指标启用中的告警阈值（number 或 `null`，无启用规则时为 `null`）。`Care.vue` 经 `:threshold-high` 传给 `PnTrendChart`；仅当 `threshold` 为 `null`/缺失时回退图表内置默认值（温度 28°C / 湿度 70%）。切换订单 / 日期 / 指标时随环境响应一起清空，不沿用旧阈值，不新增额外请求。
- **新增 `GET /api/v1/owner/notifications/subscribe-config`**（owner 鉴权）：返回 `{ "enabled": boolean, "templateIds": string[] }`；未配置时为 `{ "enabled": false, "templateIds": [] }`。

---

## 13. 微信订阅消息（`services/wx-subscribe.js`）

配置门控：未配置 / 未启用时完全静默；模板 ID 只来自后端下发，前端不写死；一次性订阅必须由用户手势触发，不自动弹窗。

| 导出 | 签名 | 说明 |
| --- | --- | --- |
| `loadSubscribeConfig(api)` | `(api) => Promise<{ enabled, templateIds }>` | 调 `api('/owner/notifications/subscribe-config')`（即 `session.authenticatedRequest`）；仅当 `statusCode === 200` 且 data 形状正确（`enabled` 为 boolean、`templateIds` 为数组）时缓存并返回；网络失败 / 非 200 / 异常返回 `{ enabled: false, templateIds: [] }`，不抛错、不提示。同一时刻仅保留一个在途请求。 |
| `isSubscribeAvailable(config)` | `(config) => boolean` | 仅当 `enabled === true` 且 `templateIds` 非空时为 `true`。 |
| `requestSubscribe(api)` | `(api) => Promise<{ requested, accepted }>` | 配置未加载先加载；仅当配置可用、平台为 `MP-WEIXIN` 且 `typeof uni.requestSubscribeMessage === 'function'` 时调用 `uni.requestSubscribeMessage({ tmplIds })`，`accepted` 为结果为 `'accept'` 的模板 ID 列表。用户拒绝 / 取消 / 异常不抛错，返回 `{ requested: true, accepted: [] }`（`requested` 表示本次是否实际发起了授权请求）；配置不可用或能力缺失返回 `{ requested: false, accepted: [] }`。H5 端在 `#ifdef H5` 内直接返回 `{ requested: false, accepted: [] }`，不引用订阅授权 API。 |

页面接入（`pages/notifications/notifications.vue`）：`onShow` 内（`#ifdef MP-WEIXIN`）静默加载配置；仅当配置可用时渲染「开启微信提醒」按钮（H5 条件编译剔除、不渲染），点击（用户手势）调用 `requestSubscribe(session.authenticatedRequest)`，接受后经 `PnFeedback` 给出成功提示，拒绝仅中性提示、无破坏性反馈；配置未启用 / 未加载时入口完全隐藏。

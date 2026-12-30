# P7 · 设备遥测、模拟上报与告警

已通过华为云开发环境只读联调，验证了 TLS、AMQP 身份认证和队列浏览。测试时没有可见消息，尚未验证设备数据消费、持久化与告警。

## 统一数据流

```text
本地模拟器 (demo) ─┐
                    ├─> IotEvent（统一事件）─> TelemetryService.ingest
华为云 AMQP (prod) ─┘         │                    │
                              │                    ├─> pn_telemetry（MySQL，按 eventId 去重）
                              │                    └─> Redis 最新值（Lua 比较 sampleAt/receivedAt，不被旧值覆盖）
                              │
                              └─> 订单环境查询：实际在住区间 ∩ 设备绑定区间 ∩ 查询区间
                                      │
                                      └─> 告警评估：按 sample_at 取最新样本，连续 N 次超阈值开启，恢复关闭，冷却防重
```

- **来源明确**：`pn_device.source`、`pn_telemetry.source`、`pn_alert_event.source` 均为 `SIMULATED` 或 `HUAWEI_IOT`；界面分别显示“模拟设备”“华为云真实设备”。演示场景接口只能控制 `SIMULATED` 设备，演示事件注入也只能写入 `SIMULATED`；正式 AMQP 只产生 `HUAWEI_IOT`。
- **去重**：`pn_telemetry` 唯一键 `(device_id,event_id,metric)`。重复事件返回 `duplicate=true`，不累加、不覆盖历史；重投只用于补齐 Redis 缓存。
- **最新值与历史分开**：最新值优先读 Redis（键 `petnest:{namespace}:iot:latest:{内部deviceId}:{metric}`）；Redis 缺失时回查历史库，避免缓存重启后把已有数据误报为缺测。历史与告警评估只读 MySQL。
- **严格时间边界**：在住区间 `[check_in_at, check_out_at 或 now)`、绑定区间 `[valid_from, valid_to 或 ∞)`、查询区间 `[from, to)`。离店时刻及其后不属于上一单，入住时刻之前不属于下一单，交接空档不归属任何一单。房间级绑定若发现同房间其他在住订单覆盖采样时刻，会排除该点。
- **房间归属按入住快照**：房间级样本按订单入住时刻的房间快照 `pn_order.check_in_room_id` 归属，同房其他在住订单也按各自快照判断共享；房位事后改挂房间不会改写旧单快照。缺快照的旧单不做当前房间静默回退，房间级读数保守排除，相关缺口订单列入响应 `roomSnapshotGaps` 待人工核对。房位级样本仍按 `slot_id` 与设备绑定有效期匹配，缺房间快照时保留可核实的房位级读数。
- **告警**：`pn_alert_event.open_marker` 唯一约束保证每个规则/设备最多一个 OPEN；确认处理只写处理人/时间/意见，不关闭异常；恢复读数（`<= 阈值`）关闭并记 `closeReason=RECOVERED`；关闭后在 `cooldownSeconds` 内不重开；设备离线不自动关闭 OPEN 告警，设备状态单独显示 `OFFLINE`。
- **迟到/乱序**：告警与最新值都按 `sample_at` 取最新。旧样本仍可补历史，但不会成为最新样本；开启告警还要求最近 N 条样本都在新鲜窗口（`IOT_ALERT_FRESHNESS_MS`）内，因此迟到旧高温不会触发实时告警。恢复必须由更新（sampleAt 更晚）的低值完成。
- **缺测与零值**：没有遥测行时最新值为 `null`、设备状态为 `NO_DATA`/`OFFLINE`；读数 `0` 是合法值，正常写入并显示 `0.0`。

## 数据库迁移与演示种子

- Flyway `V10__iot_devices_telemetry_alerts.sql` 新增：`pn_device`、`pn_device_binding`、`pn_telemetry`、`pn_alert_rule`、`pn_alert_event`、`pn_device_sim_state`。遥测读数列为 `reading_value`（`value` 在 H2 是保留字；API 字段仍为 `value`）。
- Flyway `V11__stay_room_snapshot.sql` 给 `pn_order` 增加可空 `check_in_room_id`（入住时刻房间快照），外键引用 `pn_room(id)`，并建 `(check_in_room_id, check_in_at)` 索引；迁移只回填可验证的在住单，已离店旧单留空待人工核对。
- demo 种子（`DemoSeed`）幂等预置：
  - 房型 `STANDARD`（标准寄养间，DOG/CAT）、房间 `R1`（A 区）/`R2`（B 区）、房位 `A01`/`B01`。
  - 模拟设备 `room-a`（A01 环境监测，绑定 A01）与 `room-b`（B01 环境监测，绑定 B01），初始绑定自 2020-01-01 起、场景 `normal`。
  - 规则 `temperature-high`（temperature > 28.00，连续 2 次，冷却 5 秒）与 `humidity-high`（humidity > 80.00，连续 2 次，冷却 5 秒）。
  - 权限 `staff:iot:manage` 仅授予店员角色 `store-staff`（账号 `admin`）；`admin2` 为无权限对照。

## 演示场景

`POST /api/v1/staff/demo/scenarios`（仅 demo；需 `staff:iot:manage`）：

| scenario | 模拟器行为（每个 tick，默认 20 秒） |
| --- | --- |
| `normal` | 温度 24.0°C、湿度 55.0% |
| `highTemperature` | 温度 30.5°C、湿度 55.0% |
| `recover` | 恢复正常值 24.0°C / 55.0%，下一 tick 起恢复上报 |
| `stopReporting` | 停止上报（调度心跳仍继续，用于验证离线） |

请求可带内部 `deviceId` 只切一台模拟设备；省略则作用于全部启用的模拟设备。场景写入 `pn_device_sim_state`，重启后继续生效；`stopReporting` 后设备在 `IOT_OFFLINE_AFTER_MS`（默认 60 秒）内无新接收数据即显示 `OFFLINE`。场景切换不会立即注入，等下一次模拟器 tick。

`POST /api/v1/staff/demo/telemetry`（仅 demo）用于确定性验收，可注入正常、重复、乱序、零值、迟到旧值；请求体是统一事件（`deviceId` 为设备 `externalId`），`source` 只能为 `SIMULATED`。它不用于真实数据，正式环境没有这些路由。

## 配置

`.env.example` 只列名称，不含值。

| 变量 | 默认 | 说明 |
| --- | --- | --- |
| `IOT_ALERT_FRESHNESS_MS` | 120000 | 连续命中样本必须落在该新鲜窗口内 |
| `IOT_OFFLINE_AFTER_MS` | 60000 | 最后接收时间超过该值判定设备离线 |
| `IOT_SIMULATOR_INTERVAL_MS` / `IOT_SIMULATOR_INITIAL_DELAY_MS` | 20000 / 3000 | 模拟器上报间隔/首次延迟（仅 demo） |
| `IOT_ALERT_INTERVAL_MS` / `IOT_ALERT_INITIAL_DELAY_MS` | 5000 / 3000 | 告警评估间隔/首次延迟 |
| `IOT_AMQP_ENABLED` | true | prod 是否启用 AMQP 监听；未配置连接参数时只告警跳过，不降级模拟 |
| `IOT_AMQP_URL` | 空 | 例如 `amqps://xxx.iot-amqp.cn-north-4.myhuaweicloud.com:5671` |
| `IOT_AMQP_ACCESS_KEY` / `IOT_AMQP_ACCESS_CODE` | 空 | 华为云 IoTDA 的 AK/SK；只在服务端环境变量中 |
| `IOT_AMQP_QUEUE` | 空 | IoTDA 订阅队列名 |

调度心跳（Redis，用于证明评估/模拟器在推进且重启后继续）：

- `petnest:{namespace}:runtime:iot:alert`
- `petnest:{namespace}:runtime:iot:simulator`

值为 epoch 毫秒。`Test-P7Cases.ps1` 在测试环境会用更短的间隔（1 秒模拟、0.5 秒评估、5 秒离线），默认值保持演示可用。

## 正式华为云 IoTDA AMQP

`IotAmqpListener` 仅在 `prod & !demo` 或 `demo & desktop-iot & !prod` 且 `IOT_AMQP_ENABLED` 非 false 时注册。执行步骤：

1. 在华为云 IoTDA 创建产品/设备，设备 ID（`device_id`）需与 PetNest 登记设备的 `externalId` 一致；在 PetNest 管理端“设备与告警”注册该设备，来源选 `HUAWEI_IOT`，并绑定到房位/房间（绑定自某时刻起有效）。
2. 在 IoTDA 创建 AMQP 订阅并取得队列名、AK/SK 与 AMQP 接入地址，配置 `IOT_AMQP_*` 环境变量。项目不把密钥写入配置模板或前端。
3. 启动 `SPRING_PROFILES_ACTIVE=prod`（桌面版为 `demo` + `desktop-iot`）；监听器使用 Qpid JMS 的 AMQP 1.0 failover 地址（重连延迟 3 秒、最大 30 秒），用户名格式为 `accessKey=<AK>|timestamp=<毫秒>`，密码为 SK。首次连接失败后由受控指数退避重试（3 秒起、最长 60 秒，`destroy()` 取消待执行重试），并用互斥标记保证只建立一个消费者；已连接后的断线继续交给 Qpid failover。管理端“设备与告警”页显示监听状态（已连接/重试中/未启用等）与最近成功 ACK 消息时间，接口字段为 `/api/v1/staff/devices` 的 `amqpListener`，状态中包含 `state`、`attempts`、`lastConnectedAt`、`lastMessageAt`、`nextRetryAt`、`lastError`（不暴露连接串或凭据）。首次失败恢复由 `IotAmqpRetryTest` 使用替身连接器验证，未在共享云环境做断网破坏性演练。
4. 消息转换（`HuaweiIotPayloadMapper`）支持：
   - IoTDA 属性上报：`notify_data.header.device_id`、`notify_data.body.services[].event_time`（紧凑 UTC 如 `20261216T060000Z` 或 ISO-8601）、`services[].properties` 中的 `temperature`/`humidity`（也支持统一事件 JSON，便于网关桥接）。
   - 事件 ID 由设备、服务、事件时间、指标与值确定性生成（`hw-<sha256 前 32 位>`），重连重投相同内容由数据库唯一键去重；`source` 固定 `HUAWEI_IOT`。
   - 未知指标、空消息被忽略并确认；格式非法或设备未登记的 4xx 记录并确认丢弃；缓存/服务端 5xx 不确认，等待重投（重投与去重协同）。
5. 正式阈值规则由管理员通过 `POST /api/v1/staff/alert-rules` 建立；demo 种子规则不会进入 prod 数据库（种子只在 demo 执行）。

**只读验证** 在进程中配置四个 IOT_AMQP_* 变量和 PETNEST_IOT_BROWSE=true，执行 `mvn -s petnest-server/.mvn/settings.xml -f petnest-server/pom.xml -Dtest=IotReadOnlyTest -Dsurefire.failIfNoSpecifiedTests=false test`。测试使用 QueueBrowser，不创建普通消费者。生产消费只能使用 PetNest 专用队列。

## 验收与本地复验

```powershell
pwsh -NoProfile -File scripts\Test-P1Local.ps1 `
  -MySqlBin '<MySQL bin>' `
  -RedisBin '<Redis bin>' `
  -CheckIot -IotOnly
```

- `Test-P7Cases.ps1` 在隔离 MySQL 8、Redis 8 上覆盖 V26（正常/重复/乱序/缺测/零值/迟到不告警）、V27（连续命中、确认、恢复、冷却、停止上报、离线、重启延续）、V28（同一房位首尾两单的环境数据隔离、交接空档、跨主人 404）与权限。
- 浏览器走查：`-CheckIot -Browser`（管理端设备/告警操作，必要时主人端环境趋势），依赖已构建的前端。
- 真实消息验收需要专用队列及已登记的测试设备。

## 已知限制

- 单店演示规模；告警评估为每 5 秒全量遍历启用规则 × 设备，不适合大规模设备。
- 规则只支持“高于阈值”持续命中，不支持低阈值/组合条件/动态阈值；后续可扩展 operator。
- 告警冷却从服务端观察到恢复并关闭的时刻起算；设备离线不自动关闭 OPEN 告警。
- 环境接口范围最长 7 天、最多返回 5000 点（超出 `truncated=true`），不做后端降采样。
- 告警确认暂不支持撤销或追加处理；重复确认返回 409。

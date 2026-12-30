# 房间设备模拟器

独立的本地温湿度模拟工具。打开网页即可控制各房间设备，查看趋势与上报结果。Node.js 22 或更高版本即可运行，无需安装项目依赖。

## 启动

```powershell
npm start
```

浏览器打开 [127.0.0.1:4317](http://127.0.0.1:4317)。两台设备启动时为停报状态，点击“全部启动”后各自每 5 秒采样一次。关闭网页后，服务运行期间仍会继续采样；在终端按 Ctrl+C 可停止服务。

默认设备和间隔保存在 `config.json`。可把配置复制到 `config.local.json`，修改房间、设备名、外部编号、间隔、种子或历史上限，然后设置 `ROOM_SIM_CONFIG` 指向该文件并重启。配置支持 1–32 台设备，ID 与外部编号分别唯一。默认保留每台最近 240 组数据。控制台调整的间隔和场景只在本次运行中生效。模拟历史不跨进程保存。

`ROOM_SIM_PORT` 可覆盖配置中的端口，默认 4317；服务默认仅监听本机回环地址。`ROOM_SIM_CONFIG` 指定配置文件路径，`PETNEST_DEMO_URL` 与 `PETNEST_DEMO_TOKEN` 分别指定可选的 PetNest 测试地址和员工会话。

```powershell
npm run control -- status
npm run control -- start room-a
npm run control -- stop room-a
npm run control -- start
npm run control -- reset
npm test
```

不传设备 ID 的 start、stop 对当前配置中的全部设备生效。reset 会停止采样、关闭发送并清空内存记录；它不改配置文件或清理接收方数据。

## 场景

| 场景 | 样本行为 |
|---|---|
| 正常波动 | 同一设备的两类读数从 24°C、55%RH 附近连续变化 |
| 固定数值 | 按指定温湿度持续生成，下一次采样生效 |
| 高温 | 30.5°C、55%RH |
| 高湿 | 24°C、85%RH |
| 恢复正常 | 24°C、55%RH |
| 停报与恢复 | 停止后保留最后采样时间，恢复生成新样本 |
| 手动采样 | 立即生成一组指定读数，可用于测试 0 值；不改变自动场景 |

以上为测试用数值。温度、湿度各自对应单独的遥测事件。

## 可选 PetNest demo 联调

1. 在独立 PetNest demo 中为模拟器准备专用、启用、已绑定的模拟设备。将模拟器配置的 `externalId` 对应到这台设备。
2. 在 PetNest 将这台专用设备设置为 `stopReporting`，避免两个模拟器产生的数据混在一起。PetNest 场景接口使用内部数字 ID，请明确指定设备。该设置会留在 PetNest。
3. 通过当前进程环境提供测试地址与具有 `staff:iot:manage` 权限的测试员工会话。凭据仅用于服务端。

PetNest 默认演示种子的设备外部编号为 `room-a` 和 `room-b`；本模拟器默认外部编号是 `sim-room-a` 和 `sim-room-b`。如需使用默认演示设备，请在本地配置副本中将两个 `externalId` 分别改成 `room-a` 和 `room-b`，并先完成上述绑定和停报检查。

```powershell
$env:PETNEST_DEMO_URL = 'http://127.0.0.1:18081'
$env:PETNEST_DEMO_TOKEN = Read-Host 'PetNest 测试员工会话' -MaskInput
npm start
```

本机允许 HTTP。其他地址需使用 HTTPS。控制台中可以先检查连接，再选择设备并点击“启用发送”。启用时会核对 demo 标志、设备来源、有效绑定和内置停报状态。检查连接只读取目标，不上报数据。重启模拟器后发送关闭。离开测试时可在终端清理临时环境变量。

每次采样分别显示温度与湿度回执。收到与事件匹配的接收回执后才显示已接收。超时、服务器错误或回执不可确认时显示结果未知。慢请求期间采样继续，跳过新的发送，不排积压队列。收到未授权或权限不足时暂停发送。关闭发送会停发新样本，接收方可能已收到此前发出的请求。

## API

基础地址为 `http://127.0.0.1:4317`。写操作使用 `Content-Type: application/json`，无字段时传空对象。

| 方法与路径 | 请求体或查询 |
|---|---|
| `GET /api/devices` | 全部设备状态和联调状态 |
| `GET /api/devices/:id/readings` | 可选 `limit` |
| `POST /api/devices/:id/start`、`POST /api/devices/:id/stop` | `{}` |
| `POST /api/control` | `{ deviceIds, action }` |
| `POST /api/devices/:id/scenario` | `{ mode }`。fixed 同时要 `temperature`、`humidity` |
| `POST /api/devices/:id/readings` | `{ temperature, humidity }` |
| `PUT /api/devices/:id/interval` | `{ intervalMs }` |
| `POST /api/reset` | `{}` |
| `GET /api/targets`、`POST /api/targets/petnest/test` | 状态查询、连接检查 |
| `PUT /api/targets/petnest` | `{ enabled, deviceIds }`。关闭时仅需 `enabled: false` |

更多验收和边界见[交付记录](docs/INDEX.md)。

# PetNest AIoT · 宠栖智联

面向宠物寄养门店与主人的全栈开源项目：覆盖预约计费、入住核验、照护日报、IoT 环境监测告警、异常工单处置到离店评价，将物联网实时数据融入完整业务闭环。

[![Java](https://img.shields.io/badge/Java-17-ED8B00)](petnest-server/pom.xml) [![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.5-6DB33F)](petnest-server/pom.xml) [![Vue](https://img.shields.io/badge/Vue-3.4-42B883)](petnest-admin/package.json) [![Node](https://img.shields.io/badge/Node-22-339933)](petnest-iot-simulator/package.json) [![License](https://img.shields.io/badge/license-MIT-blue)](LICENSE) [![CI workflow](https://img.shields.io/badge/CI-workflow-blue)](.github/workflows/ci.yml)

## 项目结构

| 模块 | 用途 |
|---|---|
| [petnest-server](petnest-server/) | Java 17、Spring Boot 3.5、MySQL 8、Redis 7.4；核心业务 API、IoT 遥测与告警引擎、自建 AI/RAG |
| [petnest-admin](petnest-admin/) | Vue 3 + Element Plus 门店管理端（直连真实后端，支持 SSE 实时告警刷新） |
| [petnest-mini](petnest-mini/) | uni-app 主人端，支持 H5 与微信小程序双端构建 |
| [petnest-iot-simulator](petnest-iot-simulator/) | 零依赖 Node.js 可视化房间温湿度模拟器，支持离线采样与对接演示后端 |

```mermaid
flowchart LR
  Admin[门店管理端] --> API[Spring Boot API]
  Owner[主人端 H5 / 小程序] --> API
  Sim[温湿度模拟器] --> API
  Cloud[华为云 IoTDA AMQP] --> API
  API --> DB[(MySQL 8)]
  API --> Cache[(Redis 7.4)]
  API --> AI[Spring AI 与 RAG]
```

```mermaid
flowchart LR
  Booking[预约计费与入住核验] --> Care[在住照护与日报]
  Sensor[IoT 环境遥测] --> Alert[告警状态机与 SSE 推送]
  Alert --> Incident[一键转异常照护工单]
  Alert --> Recovery[恢复自动关闭与双端安心通知]
  Sensor --> Care
  Care --> Checkout[离店与房位清洁]
  Checkout --> Review[主人评价]
  Review --> Dashboard[门店经营工作台]
```

## 技术亮点

- **IoT 全链路工程**：华为云 IoTDA AMQP 1.0（Qpid JMS failover + 指数退避重试 + 单消费者保护）与独立模拟器双源统一抽象；MySQL `(device_id, event_id, metric)` 幂等去重 + Redis Lua 防乱序缓存最新值 + 冷热归档；按「实际在住区间 ∩ 设备绑定区间 ∩ 查询区间」与入住房间快照严格隔离订单环境数据；告警连续命中防抖、冷却防重、恢复自动关闭、双端 SSE 实时推送及一键转异常照护工单。
- **高一致性寄养业务模型**：逐夜占房与互斥冲突锁、价格/服务费快照、阶梯退款与续住补差、幂等写入、离店清洁交接状态机、入住前环境与宠物健康核验、含当日环境摘要 `environmentSummary` 的寄养日报，以及离店评价回流工作台。
- **自建 AI 评估与 RAG 流式客服**：基于 Spring AI 与严格权限隔离的只读工具编排（零外部 Dify 依赖），默认零依赖本地关键词/n-gram 检索，可选独立 Redis Vector + Embedding 向量检索，支持 PDF 店规导入与 SSE 流式回答。

## 5 分钟本地体验（Docker Compose）

需要 Docker 与 Docker Compose。从项目根目录执行（自行设置演示库密码，勿将密码或令牌提交到仓库）：

```powershell
# 1. 启动 MySQL、Redis、后端、管理端、主人端 H5 与设备模拟器
$env:DEMO_DB_PASSWORD = Read-Host '设置演示数据库密码'
docker compose up --build -d

# 2. （可选，推荐）一键导入当日业务故事线种子并自动连通 room-a 可视化模拟器
.\scripts\bootstrap-demo.ps1   # Linux / macOS 可执行 ./scripts/bootstrap-demo.sh
```

- **门店管理端**：[http://127.0.0.1:8081](http://127.0.0.1:8081)（演示账号 `admin / admin123`）
- **主人端 H5**：[http://127.0.0.1:8082](http://127.0.0.1:8082)（演示账号 `user / user123`）
- **房间设备模拟器**：[http://127.0.0.1:4317](http://127.0.0.1:4317)

> `bootstrap-demo` 脚本仅面向隔离的 `demo` 环境（自动校验 `demo=true`），会导入当日在住/待入住/待清洁/评价示例数据，将内置 `room-a` 设为停报，并把演示会话注入 `simulator` 容器开启实时上报。如需手工分步联调，见 [本地部署](docs/07-部署运维/本地部署.md) 与 [设备模拟器说明](petnest-iot-simulator/README.md)。停止服务并保留数据：`docker compose down`。

## 五步体验完整业务闭环

1. **入住核验**：登录门店管理端「房态与预订」，查看待入住订单，核对房位清洁状态、实时环境温湿度与宠物健康提醒后办理入住。
2. **升温触发告警与工单联动**：打开设备模拟器将 `room-a` 切换至「高温」场景；管理端「设备与环境」收到 SSE 实时推送并刷新告警，展示受影响在住宠物并支持一键转为 `ENVIRONMENT_ALERT` 异常照护工单。
3. **恢复安心通知**：在模拟器将 `room-a` 切回「恢复正常」；待告警自动关闭后，在门店管理端与对应主人端「消息通知」核对恢复安心通知，并完结异常工单。
4. **含环境摘要的日报与趋势**：在门店照护页与主人端查看已发布日报底部的「当日环境摘要」，点击展开当日实时温湿度趋势曲线。
5. **离店清洁与口碑回流**：办理离店并完成房位清洁确认；主人端提交 1–5 星评价后，在门店「经营概览」工作台查看口碑评分并直达订单账单。

## 演进路线（Roadmap）

- [ ] 接入 EMQX / MQTT 协议适配器，与现有华为云 IoTDA AMQP 复用同一 `IotEvent` 遥测管道。
- [ ] 支持 IoT 下行指令与设备影子（超温自动联动新风/空调降温、智能喂食器投喂回执自动生成照护记录）。
- [ ] 补充交互式 OpenAPI（Swagger UI）文档与更多实机运行截图。

## 开发、验收与协议

- 完整文档导航见 [docs/README.md](docs/README.md)、[开发与构建](docs/06-开发指南/开发与构建.md)、[本地部署](docs/07-部署运维/本地部署.md) 与 [验收状态](docs/09-版本记录/验收状态.md)。
- 本项目采用 [MIT License](LICENSE)。
- `petnest-admin` 基于 RuoYi-Vue3 二次开发，保留其 [MIT 协议与版权声明](petnest-admin/RUOYI-LICENSE)。
- 仓库内嵌字体 `JetBrains Mono` 与 `ZCOOL QingKe HuangYou` 均遵循 SIL OFL 1.1，完整许可文本已随字体收录于 [OFL-JetBrainsMono.txt](petnest-mini/src/h5-assets/fonts/pn/OFL-JetBrainsMono.txt) 与 [OFL-ZCOOLQingKeHuangYou.txt](petnest-mini/src/h5-assets/fonts/pn/OFL-ZCOOLQingKeHuangYou.txt)。

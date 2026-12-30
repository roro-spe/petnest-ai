# 后端构建说明

需要 Java 17 和 Maven 3.9。首次构建需要联网下载依赖：

```powershell
cd petnest-server
mvn -s .mvn/settings.xml -B -ntp verify
```

项目设置使用 HTTPS 阿里云镜像，避免本机旧全局设置中的 HTTP 地址。若网络需要代理，应在用户自己的 Maven settings 中配置代理，避免将代理凭据提交至仓库。Maven 不自动读取 HTTP_PROXY / HTTPS_PROXY。依赖备齐后，可使用 `-o` 离线构建。

源码包含 [Flyway V1–V21](../docs/04-数据库设计/迁移与表.md)。业务包括员工与主人会话、房位预订、在住照护、AI 与设备、账单与评价、健康档案、异常处理（含环境告警联动）、通知和遥测归档。见 [HTTP 接口](../docs/05-接口文档/接口索引.md) 与 [测试边界](../docs/09-版本记录/验收状态.md)。

演示身份初始化仅在 `demo` profile 且数据库名为 `petnest_demo` 时启用；预置虚构账号为店员 `admin`、`admin2`（初始密码 `admin123`，显示名「店员」「店员二」）与主人 `user`、`user2`、`user3`、`user4`、`user5`（初始密码 `user123`，显示名「主人」「主人二」及「林晓雨」「陈嘉豪」「周雅雯」）。演示种子同时预置 STANDARD 房型、R1/R2 房间、A01/B01 房位、模拟设备 `room-a`/`room-b`、告警规则与照护模板；演示数据只能用于隔离环境。演示模式会在 Flyway 执行前检查数据库名称；库名检查无法判断数据库是否已有重要数据，仍须自行确保目标为独立演示库。正式环境应明确使用 `prod` profile，配置独立数据库和 HTTPS；正式微信登录已实现适配器但未经真实联调，正式设备需配置华为云 IoTDA AMQP（见 [iot](../integrations/iot/README.md)）。


## 账号会话

店员向 `POST /api/v1/auth/staff/login` 提交 `username` 和 `password`，仅在演示模式提供 `POST /api/v1/auth/demo/owner`。登录响应的 `token` 通过 `Authorization: Bearer …` 传给 `GET /api/v1/auth/me`、员工菜单和 `POST /api/v1/auth/logout`。令牌固定八小时有效，退出即删除 Redis 会话，账号停用和权限调整会在下次请求生效。

每个部署应使用独立 Redis 实例或设置不同的非空 `PETNEST_SESSION_NAMESPACE`。Quartz 每分钟检查数据库和 Redis，并保存一小时运行状态快照。同一调度时刻使用同一 Redis 键。正式部署使用 HTTPS，正式微信授权留到后续联调。

## P6 自建 AI 客服

- Dify 已按用户决定移除，不再有 `DIFY_*` 配置、Dify 回调或外部智能体工具协议。
- 客服由后端编排：只读工具（库存/本人订单/本人照护/店规）由后端执行；店规回答由 Spring AI 基于后端 citations 与最近历史生成（`SPRING_AI`）；库存/订单/照护结构化结果由后端直接返回（`BACKEND`）；demo 默认使用本地规则，显式配置后可调用模型，无依据 `NO_EVIDENCE`，缺参数 `NEEDS_INPUT`。
- 检索默认本地（`KNOWLEDGE_RETRIEVAL=local`），不需要 Embeddings/向量库；demo 启用向量检索还需 `KNOWLEDGE_VECTOR_ENABLED=true`。仅 `vector` 模式需要 `EMBEDDING_*`、`VECTOR_URL`、`VECTOR_INDEX`。模型配置与验证边界见 [ai](../integrations/ai/README.md)、[chat](../integrations/chat/README.md)。

## P7 IoT

- demo 使用服务端模拟器（默认 20 秒上报、5 秒告警评估）；场景与心跳持久化，重启后继续。可通过 `IOT_SIMULATOR_INTERVAL_MS`、`IOT_ALERT_INTERVAL_MS`、`IOT_OFFLINE_AFTER_MS`、`IOT_ALERT_FRESHNESS_MS` 调整；测试脚本使用更快间隔。
- 正式模式不注册模拟场景与事件注入；配置 `IOT_AMQP_URL`、`IOT_AMQP_ACCESS_KEY`、`IOT_AMQP_ACCESS_CODE`、`IOT_AMQP_QUEUE` 后由 `IotAmqpListener` 订阅；缺配置时仅记录跳过，不降级模拟。消息转换与未验证项见 [iot](../integrations/iot/README.md)。

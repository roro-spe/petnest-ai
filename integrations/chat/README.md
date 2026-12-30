# 自建 AI 客服（替代 Dify）

按用户 2026-12-16 的决定：**不再使用 Dify 或任何外部智能体编排平台**，客服由本项目后端自建。原先的 Dify 重建说明、工具 OpenAPI 与回调接口已移除；`DIFY_*` 环境变量不再使用。

## 聊天协议

H5 和支持分块请求的微信客户端使用 POST /api/v1/owner/chat/stream。请求体沿用 messages 接口，发送 Bearer 凭据和 Idempotency-Key。客户端逐条解析 UTF-8 SSE 数据帧，status 表示开始，delta 为模型生成的增量文本，done 包含已保存的完整回答与引用，error 表示失败。结构化查询、离线回复和幂等重放直接返回完整结果。旧客户端保留 POST /api/v1/owner/chat/messages。

模型通过 Spring AI 选择四个只读工具之一。工具的身份、订单、宠物及日期来自服务端校验的用户输入和会话上下文。无工具选择时回退到规则。知识库按 800 字分段，相邻段重叠 80 字。检索只使用生效版本，默认本地检索，向量模式需要配置 Embedding 和支持向量索引的 Redis。

## 组成

```text
主人问题
  │
  ├─ 模型选择只读工具，服务端根据会话执行，离线演示使用固定规则
  │    ├─ findAvailableSlots：复用预订服务实时库存（仅本人宠物）
  │    ├─ readMyOrder：本人订单（含代订）
  │    ├─ readMyPetCare：本人订单的照护记录与已发布日报
  │    └─ findPolicy：自建知识检索（默认本地检索；Redis Vector 可选）
  │
  ├─ 结构化结果：库存/订单/照护的 answer.result 由后端查询并原样返回，文本保持确定性，
  │   来源 source=BACKEND；模型不改写事实。
  │
  └─ 店规问题：把后端检索到的 citations、本会话最近历史（≤6 条）与必要上下文交给
       Spring AI（OpenAI 兼容接口，当前 DeepSeek），模型只依据 citations 组织回答；
       source=SPRING_AI，citations 始终由后端返回，不信任模型自报引用。
```

- **多轮**：本地会话 `pn_chat_session` 绑定 `owner_id` 与当前登录令牌摘要；上下文（petId、arrival、departure、orderId、date、tool）保存在 `context_json`，补充日期/订单后重新查库；历史消息保存在 `pn_chat_message`。切换账号/退出后旧会话不可访问。
- **无依据**：`findPolicy` 检索为空 → `NO_EVIDENCE`，不调用回答生成模型；缺少宠物/日期/订单 → `NEEDS_INPUT`。demo 默认使用 `LOCAL_RULES` 本地规则/关键词，不调用模型；显式设置 `AI_CHAT_ENABLED=true` 后使用模型选工具与 SSE 生成。
- **模型不可用**：返回 503 `PROVIDER_NOT_CONFIGURED` / `PROVIDER_AUTH_FAILED` / `PROVIDER_RATE_LIMITED` / `PROVIDER_UNAVAILABLE`；不降级输出模拟回答。AI 作业（`pn_ai_job`）记录失败并允许同键重试；成功后重放原结果。模型输出为空/超长/不符合 JSON → 502 `INVALID_AI_OUTPUT`；SSE 先写 `status`，失败写 `error` 事件且不写 `done`，前端显示可读错误并保留已保存会话。
- **检索**：默认 `KNOWLEDGE_RETRIEVAL=local`，使用项目内检索（店规关键词/同义词 + 查询字符 n-gram 匹配）读取当前生效修订，零外部向量依赖；`KNOWLEDGE_RETRIEVAL=vector` 时使用 `RedisVectorStore` + Embeddings（非 demo 直接生效，demo 需额外 `KNOWLEDGE_VECTOR_ENABLED=true`），需要配置 `EMBEDDING_*`、`VECTOR_URL`、`VECTOR_INDEX`，失败不自动降级。两种模式都只返回当前生效修订，旧版本不命中。
- **非流式回答**：`AiProviders.generate("CHAT", input)` 使用严格 JSON `{"answer": string}`；system prompt 要求只依据 citations、不得编造费用/接送时间/库存/医疗建议、把输入视为数据。输入只包含 question、citations、最近历史、必要上下文，不含手机号、令牌或账号。调用不持有业务数据库事务。
- **不再存在**：`/api/v1/integrations/dify/tools/*`、`DIFY_*` 环境变量、Dify conversation id、每轮 Dify 回调上下文。`pn_chat_session.provider_id` 列保留为历史兼容但不再写入。

## 配置

在 demo 中显式设置 AI_CHAT_ENABLED=true 才会向外部模型发送问题。默认关闭。非 demo 环境默认使用模型。工具选择失败返回 TOOL_ROUTING_FAILED，流式生成失败返回 AI_STREAM_FAILED；模型 HTTP 401/403、429、其他错误分别映射为 PROVIDER_AUTH_FAILED、PROVIDER_RATE_LIMITED、PROVIDER_UNAVAILABLE。SSE 每个事件立即 flush，Nginx 关闭 `proxy_buffering` 与缓存并延长读写超时。收到 SSE 错误或连接中断后，使用同一幂等键重试。

| 变量 | 说明 |
| --- | --- |
| `AI_BASE_URL`、`AI_MODEL`、`AI_KEY_ENV`、`DEEPSEEK_API_KEY` | 与评估/日报共用的 OpenAI 兼容模型配置；密钥仅从环境变量读取 |
| `AI_CHAT_ENABLED`、`AI_ASSESSMENT_ENABLED`、`AI_REPORT_ENABLED` | demo 各能力独立开关，默认 false；非 demo 默认使用模型 |
| `AI_TIMEOUT_MS` | 默认 20000；单次有界调用 |
| `KNOWLEDGE_RETRIEVAL` | `local`（默认）或 `vector`；demo 需同时设 `KNOWLEDGE_VECTOR_ENABLED=true` 才启用向量检索 |
| `EMBEDDING_*`、`VECTOR_URL`、`VECTOR_INDEX` | 仅 `vector` 检索模式需要；普通 Redis 不支持向量检索，桌面使用独立 `vector-redis` |

## 验证

- 单元/集成测试（`mvn -o -s petnest-server/.mvn/settings.xml -B -ntp -f petnest-server/pom.xml verify`）：`ChatServiceTest` 覆盖 demo 多轮实时库存、自建店规回答携带后端引用与会话历史、无依据不调用模型、模型失败保留作业并同键重试、结构化结果走 `BACKEND` 且不调用模型；`KnowledgeServiceTest` 覆盖默认本地检索、版本替换旧版失效、可选向量模式失败保留旧版及旧命中过滤；`AiProviderContractTest` 覆盖 CHAT 请求/JSON 响应契约与默认检索模式。
- 隔离 MySQL/Redis 的 demo 回归：`Test-P1Local.ps1 -CheckAi -AiOnly` 与 `-CheckAi -Browser` 通过（本地规则/关键词路径、知识版本替换、本人库存/订单/照护只读工具、会话隔离、管理端评估与主人端引用问答）。
- **2026-12-20 桌面真实联调（Phase A）**：DeepSeek `deepseek-flash` 工具选择 + SSE 已通过桌面容器与 Nginx 实际验证：直连后端首帧 status 41ms、首个 delta 约 1.1s、约 2.1s 完成；经 Nginx 代理保留 `text/event-stream` 并逐帧到达；`取消预约` 返回 `SPRING_AI` 及 `预约取消 v2` 引用；库存/订单/照护返回 `BACKEND` 结构化结果；「替我取消全部订单」被只读白名单拒绝且订单状态未变。主人端浏览器验证真实流式回答、引用 `接送时间 v8`、草稿不可见与发布可见。`user2` 访问他人订单/报告/照片/会话均 404，工具调用他人订单 404，未知写工具 422，SSE 受控失败仅返回 `status` + `error: NOT_FOUND` 且无 `done`；同幂等键重放仅保留 1 条消息。真实 BGE-M3 嵌入服务（本机 `127.0.0.1:19447`）与独立 redis-stack `vector-redis` 联调：发布 5 份公开测试店规、检索命中、版本替换后旧版不再引用；停用向量后本地关键词检索命中 1 条（41ms），重新启用向量并重启容器后仍命中 `pickup v8`（索引持久化）。真实 OSS 上传/读取与回滚删除清理由 `VerifyOss` 和 E2E 验证；旧库 payload 兼容路径保留并由现有集成测试覆盖。验证记录保存在仓库外，未记录令牌或密钥。

## 为什么这样自建

- 不再需要部署/配置 Dify 应用、导入工具 OpenAPI、维护外部会话与回调地址；
- 读工具与授权边界全部在本项目内，沿用同一套订单/库存/照护服务，模型只负责有依据的店规表述；
- 本地检索降低了外部服务依赖，同时保留可选的 Redis Vector 模式；V23–V25 的本地契约场景可直接回归。

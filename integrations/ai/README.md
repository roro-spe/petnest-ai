# P6 · 模型、向量检索与正式验收

## 对话模型

当前用户选定服务根地址 `https://api.deepseek.com`、模型别名 `deepseek-flash`。应用配置默认 `AI_KEY_ENV=DEEPSEEK_API_KEY`，从对应环境变量读取密钥；不会把密钥复制到代码、响应、命令参数或日志。使用其他 OpenAI 兼容服务时同时设置 `AI_BASE_URL`、`AI_MODEL` 和 `AI_KEY_ENV`（例如指向 `AI_API_KEY`）。

正式调用仅在非 demo 提供方中按需构建 Spring AI 1.1.2 客户端；无自动配置 starter，不在 demo 启动时初始化真实客户端。默认读取超时 20 秒，`AI_TIMEOUT_MS` 可设 50–60000 毫秒，连接超时 3 秒，SDK 只尝试一次。DeepSeek 使用 JSON Object 输出，并关闭 thinking；业务层仍验证返回结构，不把模型字段当作指令。

```powershell
$env:AI_BASE_URL='https://api.deepseek.com'
$env:AI_MODEL='deepseek-flash'
$env:AI_KEY_ENV='DEEPSEEK_API_KEY'
# DEEPSEEK_API_KEY 应已存在于运行 Java 进程的环境中，不在命令中写入真实值。
```

服务器正式运行还须设置 `SPRING_PROFILES_ACTIVE=prod`，并配置独立业务 MySQL、会话 Redis 和已授权账号；不要将演示库直接切换成正式业务库。

评估只发送当前宠物物种、品种、体重、生日、习惯、禁忌、备注及计划，不发送手机号、微信身份或其他主人的档案。模型结果只是草稿；人工核对保存也不会自动入住或修改照护计划。资料变化后旧草稿拒绝采用，须重新生成。服务不可用时可保存 MANUAL 草稿并按同样流程审核。

正式日报的模型返回结构为 `{summary:string, entries:[{taskId,label,note}]}`，服务端逐条与本单本日真实执行记录比对 `entries`，禁止添加、遗漏、改写或使用未执行任务；`summary` 是基于真实记录和未完成项生成的日报文本并保存为草稿内容，另列服务端计算的未完成项。保存 SPRING_AI 来源及请求的模型别名。模型调用在事务外完成，返回后再次校验资料/证据哈希。发布仍需 P5 人工审核，失败保留已有记录，也可手写 MANUAL 日报。demo 需显式设置 `AI_REPORT_ENABLED=true` 才调用模型，否则仍生成本地模板草稿；能力面板与日报修订标题分别显示 LOCAL_TEMPLATE / SPRING_AI 及模型别名。

## 自建检索与可选 Redis 向量库

**默认检索方式为自建本地检索**（`KNOWLEDGE_RETRIEVAL=local`，默认值）：对当前生效店规做关键词/同义词与字符 n-gram 匹配，不依赖 Embeddings 或向量库；demo 与 prod 默认都可用。仅当显式设置 `KNOWLEDGE_RETRIEVAL=vector` 时才使用 Spring AI RedisVectorStore；非 demo 直接生效，demo 桌面需额外显式设置 `KNOWLEDGE_VECTOR_ENABLED=true`，默认仍保持本地隔离。它显式对齐其要求的 Jedis 6.0.0（普通会话仍使用默认 Lettuce），依赖具有 Search/JSON 能力的独立 Redis（桌面使用仅内网 `vector-redis`，不使用现有会话/设备 Redis）与支持 Embeddings 的服务；不能将普通会话 Redis 可用视为向量能力通过。向量模式分别配置：

| 环境变量 | 用途 |
| --- | --- |
| EMBEDDING_BASE_URL / EMBEDDING_API_KEY / EMBEDDING_MODEL | 独立的 OpenAI 兼容 Embeddings 服务根地址、凭据与模型 |
| EMBEDDING_DIMENSIONS | 该模型实际输出维度，不可凭对话模型名猜测 |
| EMBEDDING_TIMEOUT_MS | 默认 20000 毫秒，单次调用 |
| VECTOR_URL | 专用向量 Redis 的 redis:// 或 rediss:// 连接串，凭据仅保存在环境中 |
| VECTOR_INDEX | 专用索引名，默认 petnest-prod-knowledge；按环境、模型及维度区分 |

只将管理员提交的公开店规按 800 字分段入库，附文档修订 ID。示例店规标为 LOCAL_ONLY / LOCAL_KEYWORD，不宣称已进入向量索引。本地检索读取当前生效修订（含初始 LOCAL_ONLY 与替换后的 ACTIVE）；向量模式只接收 ACTIVE / REDIS_VECTOR 修订。导入时先写 INDEXING，向量模式全部向量成功后才切换当前版本；失败保留之前版本，显示 FAILED 索引状态。检索先按当前修订过滤，再回查数据库确认，过期修订不会作为引用返回。

索引记录模型、地址与维度的配置校验值；发生变化须选择新 VECTOR_INDEX 并重新导入，禁止默默复用旧向量。普通 Redis 不支持相关命令时返回 VECTOR_UNAVAILABLE，维度不符返回 VECTOR_DIMENSION_MISMATCH，显式向量模式但尚无 ACTIVE/REDIS_VECTOR 修订时返回 KNOWLEDGE_NOT_INDEXED，无结果才返回空引用，不降级冒充成功。本地检索支持“取消/退订/撤销”等店规同义词，不调用 Embeddings；切换检索模式后旧修订的 `index_source` 可能需要重新发布才会进入向量索引。demo 下三种 AI 开关与向量开关均按能力独立判断，`/api/v1/ai/capabilities` 与后台页头同步显示实际来源。

## 自建客服（Dify 已移除）

按用户 2026-12-16 的决定，Dify 及其重建说明、工具 OpenAPI、回调接口和 `DIFY_*` 配置已移除。客服由后端自建：后端执行只读工具、检索店规并组织 citations；店规回答由 Spring AI 在严格 JSON `{answer:string}` 约束下生成，来源 `SPRING_AI`；库存/订单/照护的结构化结果由后端直接返回，来源 `BACKEND`；demo 仍为 `LOCAL_RULES`。完整架构、配置与验证边界见 [自建客服说明](../chat/README.md)。

## 复验

常规 `mvn verify` 不调用收费模型。真实模型检查必须显式启用：

```powershell
$env:PETNEST_LIVE_AI='true'
mvn -o -B -ntp -f petnest-server/pom.xml '-Dtest=AiLiveTest' '-Dsurefire.failIfNoSpecifiedTests=false' test
Remove-Item Env:PETNEST_LIVE_AI
```

`AiLiveTest` 使用隔离 H2、固定时钟和虚构宠物，实际调用模型生成评估并人工复核，再由一条加水记录生成、保存并发布日报；验证没有把未执行活动写进已完成摘要。它不是生产数据库或微信真机验收。

2026-12-16 已通过 DeepSeek 真实调用及上述服务持久化流程；初次通用 AI_API_KEY 返回 401，改用已存在的专用 DEEPSEEK_API_KEY。2026-12-20 桌面 A 阶段真实联调：DeepSeek（`deepseek-flash`）评估、日报与 SSE 客服均返回 `SPRING_AI` 并保留真实模型别名；工具调用返回 `BACKEND` 结构化结果；本机 BGE-M3 + 独立 redis-stack 向量检索完成发布、检索、引用与版本替换；切换 `KNOWLEDGE_RETRIEVAL=local` 回退本地关键词后恢复 vector 并重启复验通过。桌面部署的 AI/OSS 开关与凭据仅保存在本机 `deploy.env`，不写入仓库，未输出任何密钥。真实联调边界与脱敏记录见 [自建客服说明](../chat/README.md)。

参考：[DeepSeek 官方接口说明](https://api-docs.deepseek.com/)、[Spring AI OpenAI 兼容客户端](https://docs.spring.io/spring-ai/reference/1.1/api/chat/openai-chat.html)、[Redis 向量存储](https://docs.spring.io/spring-ai/reference/api/vectordbs/redis.html)。

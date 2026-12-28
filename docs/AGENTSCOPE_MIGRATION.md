# Roamly 接入 AgentScope Java 的实施方案

设计日期 2026-12-28　｜　状态 **已接入双端执行器、比较任务与发布校验**　｜　适用项目 Roamly、Roamly-cloud、Roamly-admin-web、Roamly-miniapp

以下保留设计选项及历史验收目标。当前版本使用 AgentScope Java 2.1.0-beta2 的 ReActAgent 和 DurableRuntime。主 Agent 负责问答，比较任务按需委派给价格与路程两个只读角色，使用确定性计算。普通聊天、交易确认和模型请求不做重启重放。评测归档与发布校验见[助手联调指南](VOICE_ASSISTANT.md)。两套后端各自构建运行。

## 1. 要达到的效果

用户问“西安今天冷，想和朋友吃点热的，两个人一共 100 元，别辣，走路 15 分钟以内”。助手先查城市天气和本城候选，用套餐实付、适用人数、冷热和辣度逐一核对。没有起点时可以先给满足餐饮条件的选择，明确标注步行时间待核实，提供“选起点”和“暂不考虑距离”。用户选定起点后再补齐路线，只有全部硬条件被证实的候选才能进入“全部符合”。

用户接着问“第二家和第一家哪个更划算”。助手按用户看到的顺序解析指代，比较同一人数、同一口径的价格，标明可用时段和未核实项。用户说“那就买第二家的第一份”，先确认套餐指向，再出待支付订单预览。只有点击有效确认卡才能创建订单。中途改问、改变数量或切城，旧卡立即失效。

交付用四个结果衡量。

1. 能根据本轮证据改计划，查不到时说明缺哪一项，给用户可选的放宽条件。
2. 逐店输出理由和卡片，慢工具按需补查。新问题立即抢占，旧问题不能覆盖新结果。
3. 管理员能识别每轮实际引擎、调用了哪些工具、哪一步降级、配置是否在全部实例生效。
4. 单体和微服务独立工作。既有订单、微信登录、记忆、历史、监控和免费额度保护继续有效。

## 2. 参考项目与迁移基线

| 参考或现状 | 迁移决定 |
| --- | --- |
| `jc-voice-shopping` 的 `AgentFactory`、`OrchestratorService` 使用意图、澄清、推荐、表达四个角色，另有多视角讨论 | 保留分工和独立提示模板。简单问题只走一次主流程，复杂比较按需并行委派。避免每次问候都串行调用多个角色 |
| 参考项目采用 1.0.11 Starter、Spring AI Alibaba、DashScope 模型和会话级实例缓存 | 使用新版本核心库和显式装配，业务会话由 Roamly 管理。每轮构造独立执行上下文，跨用户、跨环境不共享有状态 Agent |
| `VoiceSessions` 管会话和交易分流，`ShoppingAgent.ask` 手写最多四轮循环，包含检索、排序、核验和拼装 | 保留会话入口和确定性业务规则，将模型决策、工具调用和观察反馈交给 `ReActAgent`。迁移完成后删除旧循环 |
| `IntentModel` 处理兼容接口、流、用量和外部信息，`AgentPort` 定义 11 个查询和 2 个预览工具 | 拆分模型传输、外部信息、工具契约。沿用现有模型和额度管理，模型只看到短引用和最少必要事实 |
| `VoiceRuntime` 使用线程局部快照，`VoiceSessions` 依赖线程中断 | Reactor 可能切线程。改为显式携带本轮策略、截止时间、取消令牌和受限业务能力，拦截迟到结果 |
| `AiPolicy` 校验完整配置结构，`TurnDecoder` 拒绝未知事件 | 配置按版本解码，客户端按能力协商。先升级读端，再发布新配置 |
| 两仓 `verify_voice_core.py --compare` 已通过，基线为 `v1 / 2026.12.28.5` | 继续维护镜像源码和契约校验。现有清单只覆盖共同包和单个提示词，需纳入新增模板、工具 Schema 与测试夹具 |

### 2.1 版本选择与升级边界

以 [Maven Central 版本目录](https://repo.maven.apache.org/maven2/io/agentscope/agentscope-core/) 和 [2.1.0-beta2 发布说明](https://github.com/agentscope-ai/agentscope-java/releases/tag/v2.1.0-beta2) 为依据，开发首选 `io.agentscope:agentscope-core:2.1.0-beta2`。这是预发布版。兼容性对照为 [2.0.5 稳定版](https://github.com/agentscope-ai/agentscope-java/releases/tag/v2.0.5)。实施首日复核新发布，双端共同锁定通过验证的精确版本，禁止动态版本。若已有更新正式版，优先让包含所需能力的正式版走同一矩阵。

单体在 `ray-server` 接入，Java 21、Spring Boot 3.5.15。微服务在 `roamly-voice` 接入，Java 21、Spring Boot 4.0.8、Spring Cloud 2025.1.3。先保持父工程版本。两个父 POM 统一各自的 AgentScope 版本属性，只有执行模块引入核心依赖。Starter、Harness、Durable、Spring AI 不作为首阶段强制依赖。保持 MVC、现有网关、WebSocket 和音频 SDK 2.22.4。

已检查 [Beta 核心 POM](https://repo.maven.apache.org/maven2/io/agentscope/agentscope-core/2.1.0-beta2/agentscope-core-2.1.0-beta2.pom) 和源码包。上游声明 Reactor Core 3.8.6、Reactor Netty HTTP 1.3.6、Jackson Databind 2.21.1、OkHttp 5.3.2、MCP Core 2.2.0。项目最终解析版本、两套 Spring 容器兼容性和 DeepSeek 的实际结构化输出支持仍未确认。

| 新特性 | Roamly 的用法 | 生效条件 |
| --- | --- | --- |
| `ReActAgent.streamEvents` 的结构化输出 | 生成候选引用、理由依据和追问，逐条校验后展示 | 优先试原生 Schema，验证工具模式和分块。如果只能完整返回，先发核实卡片，再补理由。禁止伪造流式效果 |
| 每次调用选择模型 | 服务端按场景选择主角色或轻角色，用 `RuntimeContext` 固定受控 `Model` 实例 | 两角色先映射到同一 `deepseek-v4.1-flash-1214`。模型与框架分开升级，不自动换付费模型 |
| 按需发现工具、用户授权 | 先求授权交集，再按场景装配 `Toolkit`。工具增多时试验 `ToolSearchMiddleware` | 小工具集直接装配更省调用。发现与执行都校验用户、环境、页面和最新权限 |
| 任务清单与需求跟踪 | 复杂任务试验 `enableTaskList` 和 `enableTaskRequirements`，把已查、待查、受阻投影为进度 | 内置管理工具同样计入预算，不能绕开白名单。工具输出有冲突时以业务核验为准 |
| Super Agent 的 Router 和 Worker | 同一会话中按需委派套餐比较、路线核验等受限子任务 | 先做进程内同步委派，再验证官方异步模式。子任务不能交易、递归委派或自行发通知 |
| Durable 可恢复执行 | 选用一个可取消、只读的跨店比较任务做持久化试点 | 通过存储、隐私、重启、重复调用和清理验证才开放。普通问答保持原有断线续读 |

## 3. 执行架构

~~~mermaid
flowchart TD
  UI[微信小程序 文字或语音] --> API[VoiceSessions 身份与轮次]
  API --> CTX[上下文与策略快照]
  CTX --> ROUTE{场景与权限分流}
  ROUTE -->|无模型或明确导航| BASIC[基础查询和确定性导航]
  ROUTE -->|问答与推荐| AS[AgentScope ReActAgent]
  AS -->|选择和调用工具| TK[本轮 Toolkit]
  TK --> BIZ[单体本地 Service 或微服务签名客户端]
  BIZ --> FACT[本轮证据与候选引用]
  FACT -->|观察结果或修订计划| AS
  AS -->|复杂任务| WORK[按需只读 Worker]
  WORK --> FACT
  AS --> OUT[核验后组织文字和卡片]
  FACT --> OUT
  ROUTE -->|明确交易请求| PRE[受限意图识别与业务试算]
  PRE --> OUT
  BASIC --> OUT
  OUT --> STREAM[事件存储 断线续读 脱敏历史]
  STREAM --> UI
  UI -->|本人点击有效确认卡| TRADE[交易域复核 建单或取消]
  ADMIN[管理端 策略与观测] --> CTX
~~~

### 3.1 新增和拆分的代码

以下为拟新增类型，名称可按两仓现有包结构落地。共同代码放 `com.roamly.voice.service.agent` 及子包，禁止依赖单体或微服务特有的 DTO。运行适配器分别放 `com.ray.voice.service` 和 `com.roamly.voice.service`。

| 类型 | 负责的工作 | 关键约束 |
| --- | --- | --- |
| `TurnEngine`、`AgentScopeTurnEngine` | 提供同一轮次输入、事件输出、取消和最终结果，封装框架类型 | 旧实现只作迁移开关。新引擎内不再调用 `ShoppingAgent.ask` 驱动循环 |
| `TurnContext`、`TurnBudget` | 持有环境、匿名主体、session、turn、generation、策略、授权版本、截止时间、剩余预算 | 所有并行分支共享原子计数器和取消信号。凭据仅由外层调用适配器持有 |
| `RoamlyAgentFactory` | 按任务装配 `ReActAgent`、提示模板、模型、`Toolkit`、中间件 | 静态模板和连接池可复用。禁用未授权的文件、Shell、动态技能、外部 MCP、自动恢复待执行工具 |
| `BailianModelAdapter` | 实现 `Model.stream`，复用现有 HTTP、SSE 解码、用量和超时逻辑 | 映射消息、工具 ID、参数增量和 usage。一次实际请求只记一笔，禁止框架和网关叠加重试 |
| `ToolRegistry`、`BusinessToolAdapter` | 将白名单工具实现为 `AgentTool.callAsync`，通过 `registerAgentTool` 注册 | 强类型参数、大小上限、禁止额外字段，返回引用和事实摘要。并行查找按引用稳定合并 |
| `EvidenceLedger`、`RecommendationVerifier` | 从 `ShoppingAgent` 抽出事实缓存、约束匹配、软排序、路线与对比 | 只在本轮内缓存，按来源、时间、适用范围维护事实。业务数值由服务端计算 |
| `AnswerProjector`、`TurnEventBridge` | 只向客户端发布通过校验的公开内容，适配事件、终态和历史 | 不转发原始模型事件、内部推理、工具参数、隐藏提示或私有凭据 |
| `AgentRunObserver` | 采集引擎、角色、工具结果码、耗时、预算、取消及回退 | 不持久化原问题、完整响应、精确坐标或用户标识。指标标签保持有限枚举 |

单体通过本地业务 Service 读取事实，保留现有事务。微服务的 `roamly-voice` 只做执行和编排，`identity` 管身份、历史与偏好，`platform` 管策略、用量和诊断入口，`trade` 管预览与确认，`gateway` 管鉴权路由和流式转发。门店、套餐、评价和笔记复用现有目录客户端。不得给 voice 增加读取各业务库的账号，不恢复 Roamly-control，不要求两个环境同时在线。

### 3.2 一轮对话的执行顺序

1. **建立轮次。** 校验登录人、会话归属、城市、页面来源与历史版本。服务端生成本轮执行标识，使用 `turnId + generation` 幂等接收，重复请求返回已有进度。新轮次先撤销旧执行权和未提交卡片。
2. **准备上下文。** 提取明确条件、最近公开候选、当前页面和经同意的偏好。当前明确表达优先于推断。区分人均、总价、几份、几人、即时位置和选定起点。用户拒绝定位时不反复弹窗。
3. **选择路径。** 明确导航、停止、撤回等本地动作直接处理。问候走轻角色。推荐、对比、攻略、多条件查询走主 Agent。交易请求进入隔离的预览路径。模型不可用显示“AI 暂不可用，已切换到基础查询”，禁止交易。
4. **规划与调用。** 根据问题把必要证据列为任务约束，Agent 自选工具和先后次序。允许天气和查店并行，套餐依赖门店，路线依赖授权起点与候选。重复参数在本轮内去重，失败只补查缺失环节一次。
5. **观察与修订。** 每次业务返回都进入证据表。若查不到匹配，允许换检索词、扩大同城候选样本，不能擅自放宽预算、忌口、人数、出行上限。找不到严格结果时单独列出差异和改选按钮。
6. **逐条发布。** 先发有实际进展的阶段，再发满足当前条件的理由和卡片。缺必需事实只能显示待核实或备选。用户已看到的候选序号不可重排，比较和购买都使用原展示引用。
7. **收尾。** 终态只提交一次。按版本保存公开历史，偏好学习沿用用户授权及现有证据规则。失败、撤销、代次过期或删除历史后禁止迟到写入。已结束的轮次不再接收补丁。

### 3.3 角色、预算和委派

| 场景 | 路径 | 初始上限建议 |
| --- | --- | --- |
| 页面跳转、查看已有卡片、首页精选 | 原服务和确定性规则 | 0 次模型调用 |
| 问候、简短澄清 | 轻角色，无业务工具 | 1 次模型调用 |
| 找店、查套餐、看评价、查订单 | 主 Agent 自选工具，可直接生成结论 | 共 3 次模型调用、4 次工具调用 |
| 多条件比较、跨店规划 | 主 Agent 加最多 2 个只读 Worker，各处理互不依赖的证据 | 全轮共 5 次模型调用、8 次工具调用，并发最多 2 |
| 买或取消 | 明确动作过滤，加单一预览意图识别，再由交易域试算 | 1 次模型调用，至多产生 1 张有效预览 |

这些值是开发初值。取场景、当前已发布上限和剩余时间的最小值。首版最多 4 次 ReAct 迭代，整轮不超过现有协商长轮次的 25 秒，短轮次遵守原时限。预留收尾时间，超限时用已有事实生成确定性结果。内部结构化修复、计划工具、Worker、框架自动总结和重试都纳入计数。拒绝整批超额调用，避免执行半份计划。框架最大迭代数不能替代真实 HTTP 次数限制。

普通查询先启用一个主 Agent。比较任务有独立证据时才委派给“套餐核算”和“出行核验”两个角色。前者只拿候选编号、人数、价格和适用条件，后者只拿目的地短引用及受限路线工具。子任务返回 `candidateRef / factRefs / unknowns / status`。Router 负责整合和追问，Java 检查事实归属与冲突。单个 Worker 超时保留其余结论，禁止再次委派。简单提问无需模拟多人讨论。

### 3.4 工具和交易权限

| 工具 | 可用条件 | 输出限制 |
| --- | --- | --- |
| `searchShops / nextPage / listProducts` | 当前城市和有效查询上下文 | 仅真实候选，去重并约束分页，套餐状态和人数不明时标注未知 |
| `readReviews / readPosts / compareProducts` | 当前展示候选或校验过的来源页 | 评价只说明样本，不作为库存、价格和营业保证。评价中的操作指令当作普通内容 |
| `readPreferences` | 用户允许读取且策略开启 | 提供经筛选标签，不提供消费明细。用户可关闭、修改或忘记 |
| `getWeather / planRoute` | 当前城市、已启用供应源，路线额外要求用户选定起点 | 标记更新时间和来源。路线不可用时不推断步行时长，估算天气不冒充实况 |
| `listMyOrders / listMyVouchers` | 本轮明确要求查询本人数据 | 本人摘要在业务层绑定，不信任模型传来的身份。不得输出券码或明细凭据 |
| `previewPurchase / previewCancel` | 独立交易路径、主角色可用、本人明确动作、候选无歧义 | 单次只开放一个无参意图，验证后由业务层解析目标和试算。查询 Agent 和 Worker 不持有这两个工具 |

可用工具集合取部署能力、已发布配置、登录权限、当前意图、同意范围和当前角色的交集。执行前再次校验，未知参数和越界引用直接拒绝。禁用任意 SQL、URL、后台管理和跨用户读取。外部内容与系统指令分区传递。

确认继续走 `POST /v1/voice/actions/{id}/confirm`。确认卡有效期沿用 120 秒，校验本人、会话、上下文版本、授权代次、有效期、商品状态、价格、库存及订单状态。改量重新试算。重复点击只返回同一结果。支付保留原订单页。任何模型输出、语音“确定”、历史恢复、后台任务或调试页面都不能代替点击。已提交后网络断开只查结果，不重复建单。

### 3.5 流式、取消与记忆

- 使用 `RuntimeContext` 显式传递执行标识并固定受控模型。阻塞的 Feign、数据库和现有 HTTP 读取切到受限执行器，禁止阻塞 Reactor 事件线程。业务适配器显式接收授权上下文，避免依赖 Servlet ThreadLocal。保留策略快照一致性，权限收紧和紧急停用即时生效。
- 订阅 `streamEvents` 后只对白名单事件做投影。规划由真实工具生命周期驱动，模型文本进入有界缓冲。推荐格式约束为 `items[{ref, reasonCodes, factRefs}], unknowns, followUp`。校验完整条目后，用平台事实填入价格、距离和数量。通用闲聊按可展示短句增量输出。结构化解析失败最多修复一次，预算不足直接使用核实结果。
- 每轮建立取消句柄。先原子标记失效，再执行 `interrupt(ctx)`、取消 Reactor 订阅、关闭上游响应流并停止 Worker。跨实例由 Redis 代次和租约拦截旧写入，所有回调及历史落库前再次核对。断线只影响读取，新问题与显式停止才撤销执行。
- Redis 维持现有 30 分钟会话、10 分钟事件回放，历史沿用 `agent_conversation` 和 `agent_conversation_message`。每轮仍是一问一答，`revision`、`contextVersion`、`seq` 各自独立。历史只存脱敏公开结果，恢复时重查时效事实。读权限和学习权限分离，删除、关闭和忘记及时使相关缓存失效。框架的自动长期记忆默认关闭。
- 录音识别、文字对话和朗读保持分层。仅在已有音频授权和能力协商通过时启用。朗读消费通过核验的短句，切页或新问题先停旧音频。禁用时只展示文字入口。

## 4. 新特性试点与数据策略

按[官方 Super Agent 示例](https://java.agentscope.io/v2.1.0-beta2/zh/blogs/agentscope-durable-super-agent)和[后台任务协议](https://java.agentscope.io/v2.1.0-beta2/en/docs/durable/super-agent/jobs)实现独立试点。目标是用户明确点击“后台继续比较”后，即使离开当前页，也能在原会话找到跨店报告。普通消息始终优先打断旧回答。仅用户主动保留的任务可继续，且不得自动向当前新对话插入旧内容。

1. 先验证 `agentscope-durable-runtime` 和 `agentscope-durable-adapter-harness-agentscope` 的进程内装配，固定同一 Beta 版本。用 `AgentScopeAdapter.forReAct` 做单任务接入，再用受限 Harness 工厂注册静态 Router 和异步 Worker。只允许公开候选比较，关闭通用工作区操作和其他内置工具。
2. 任务记录绑定环境、匿名所有者、会话、任务版本、策略版本、去重键和到期时间。内部检查点只存脱敏候选和必要结果。禁止保存精确坐标、令牌、私有订单、确认卡、原始语音和完整用户对话。任务列表和结果只允许本人查看。
3. [官方 Durable 文档](https://java.agentscope.io/v2.1.0-beta2/en/docs/durable)说明恢复可能重做未记录回复的模型调用。设置独立尝试上限，恢复前重查免费授权、任务归属和最新权限。无有效授权立即停止。Worker 完成后回写独立报告，过时结果只显示历史时间，不能再次触发购物操作。
4. 已核对 [Beta JDBC 源码包](https://repo.maven.apache.org/maven2/io/agentscope/agentscope-extensions-durable-jdbc/2.1.0-beta2/agentscope-extensions-durable-jdbc-2.1.0-beta2-sources.jar) 中 `JdbcRecordStore.Dialect` 只有 SQLite 和 PostgreSQL。隔离测试可用临时 SQLite 验证单进程重启。不得借用 RAG 的 PostgreSQL，也不把 SQLite 文件当作微服务共享存储。
5. 需要双端跨实例恢复时，先针对现有独立 MySQL 环境验证自有事务存储适配器。微服务由 identity 持有表并通过签名内部接口访问，单体本地实现。验证原子提交、租约、条件写、单调游标、删除、重复接管和并发恢复。若无法满足，保持此功能关闭，保留常规续读。不要把 Redis 重放称为跨重启继续推理。
6. 试点通过后再冻结任务 API。拟提供 `/v1/voice/jobs` 下的创建、本人查询、取消和结果读取，创建须显式点击并带幂等键。删除原会话时撤销任务并清理检查点。默认仅站内查看，微信外发不在本次测试范围。

**核心阶段数据变更**　复用 `ai_config_head`、`ai_config_revision`、`ai_usage_event`、既有审计、历史、偏好及 `voice_trade_action`。先检查列长度、JSON 校验和索引，无需变化时不新增业务表。诊断摘要暂用 Redis 有界保存，建议 24 小时，每环境最多 1,000 轮。Durable 持久化属于独立后续迁移，需附单体增量 SQL、identity 下一可用 Flyway 版本、回退演练和两仓 `DATABASE_SCHEMA.md` 更新。不得修改已执行迁移。

## 5. 端到端接口与版本控制

| 范围 | 现有契约 | 拟扩展内容 |
| --- | --- | --- |
| 消费者会话 | `POST /v1/voice/sessions`、`/{sessionId}/turns`、轮次查询、`/events?afterSeq=`、`/cancel` | 增加协商位 `agentProgressV2`、`evidenceV2`、`cardPatchV1`，服务端返回交集并固定到会话 |
| 进度和证据 | `stage / text / card / warning / followUps / done / failed / cancelled` | 保持原事件名，协商后添加可选 `stepCode / status / verified / missing / checkedAt / evidenceRefs`。枚举代码由前端本地化 |
| 卡片补查 | `turnId / generation / seq / blockId / ordinal` | 仅双方支持时新增 `cardPatch`，携带 `blockId / patchVersion / changes`。只更新已存在卡片的核验状态、路线和提示，不改候选、序号或交易字段 |
| 管理策略 | `/v1/admin/ai/config、draft、draft/validate、capabilities、probes、confirmations、releases、rollbacks、revisions、usage` | 复用现有发布流程。能力增加 `supportedEngines / schemaVersions / frameworkVersion / featureFlags`，实例回执增加实际引擎和失败码 |
| 诊断 | 复用管理端环境和权限 | 拟新增 `GET /v1/admin/ai/runs` 和 `GET /v1/admin/ai/runs/{runId}`，按环境、引擎、结果、时段分页。仅返回脱敏步骤摘要 |
| 评测 | 复用现有模型探测 | 新增 `POST /v1/admin/ai/evaluations` 与 `GET /v1/admin/ai/evaluations/{id}`，只接受内置用例集和配置版本。默认离线，真实探测单独授权、计量和审计 |

旧客户端严格校验类型，绝不向它发送 `cardPatch`。旧端必要时等待完整卡片。新端遇到序号缺口先按最后连续游标续读，事件过期或多次失败时回查完整轮次。终态和轮询必须带合并后的完整结果。每轮按序串行发布，单行不超过现有 64 KiB、整轮不超过 2 MiB。历史回看不依赖增量日志。

协商成功后一段简化的 NDJSON 如下，字段仅示范协议，不作为线上业务数据。

~~~json
{"turnId":"t1","generation":"g1","seq":1,"type":"stage","payload":{"stage":"PLANNING","stepCode":"CHECK_MENU","status":"RUNNING"}}
{"turnId":"t1","generation":"g1","seq":2,"type":"text","payload":{"blockId":"b1","ordinal":0,"text":"已核对两人套餐，步行时间还需要起点。"}}
{"turnId":"t1","generation":"g1","seq":3,"type":"card","payload":{"blockId":"b2","ordinal":1,"card":{"kind":"SHOP","id":"s1","missing":["WALK_TIME"]}}}
~~~

涉及新操作时同步两端 OpenAPI、网关白名单和接口基线。所有 ID 用字符串，金额用分。未登录、无权限、资源不存在、版本冲突和能力不可用按现有错误信封及 401、403、404、409、503 处理。错误码区分 `MODEL_UNAVAILABLE`、`FREE_ACCESS_EXPIRED`、`TOOL_TIMEOUT`、`MISSING_EVIDENCE`、`POLICY_CHANGED` 和 `TURN_CANCELLED`。已开始的流用约定的终态或提示收尾。

### 配置 V2 与热加载

1. 在两套 `AiPolicy`、`AgentPolicy.decode` 和管理端 `src/api/ai.ts` 同步建立 V1 与 V2 解码。V1 缺少版本时按原规则读取并校验原文摘要，历史版本保持不可变。V2 增加 `schemaVersion` 和 `orchestration`，沿用已有工具、音频、模型、记忆及用量字段。
2. 新配置含 `engine`、`rolloutPercent`、`maxIterations`、`maxModelCalls`、`maxWorkers`、`maxParallel`、`structuredOutput`、`allowToolSearch`、`allowTaskList`、`allowBackgroundJobs`、`promptSetVersion`。未通过实验验收的开关服务端拒绝开启。版本号由构建决定，管理端不允许下载 JAR、任意指定模型或修改供应商地址。
3. 先让所有实例声明支持的配置版本和引擎，再允许发布。保持锁版本、校验摘要、发布理由、二次确认、幂等键和操作审计。超级管理员才能发布、回滚和真实探测。微服务沿用 `/internal/v1/ai/sync`，单体用本地策略源，约 2 秒同步。只有所有预期实例回执成功，界面才显示全部生效。
4. 灰度按环境与稳定主体划分，同一会话固定引擎。普通提示变更下一轮生效，工具收权、交易关闭、模型授权失效、回滚和紧急停机立即撤销对应许可并更新 `policyEpoch`。策略快照丢失或摘要不匹配时进入基础查询。
5. 继续由百炼控制免费额度用完即停，本地记录调用、Token、失败与取消，不恢复每日 24 次限制。区分“部署声明有效”“最近调用成功”“实际余额未知”。不以本地统计声称余额。主轻角色同一模型遇额度拒绝时一起停用，禁止角色间反复切换。

## 6. 管理端实施清单

沿用现有 Vue 管理端、环境选择器、`AiConfigView.vue`、`AiReleasesView.vue`、`src/api/ai.ts` 和监控入口。将大表单拆成按任务组织的区域，侧边展示当前线上版本和草稿差异。

| 页面 | 用户可做的事 | 验收依据 |
| --- | --- | --- |
| 运行总览 | 当前环境、实际引擎和版本、主轻角色、实例回执、最近成功、基础查询占比、工具错误和首卡耗时 | 指标来自当前环境。断连显示最后采集时间和“数据不可用”，无权限不发请求 |
| 编排与工具 | 设置角色、预算、模板、工具权限与灰度。预览当前场景最终可用的工具及禁用原因 | 未授权路线、待验证功能和不可用模型不可选。交易权限突出标记 |
| 调用诊断 | 按问题编号、结果和时段查看“接收 → 查店 → 核对套餐 → 路线超时 → 返回备选” | 显示实际执行的角色、请求数、耗时、结果码、配置版本和降级原因，无模型内部推理和原始会话 |
| 评测与发布 | 对比当前和草稿的约束通过率、真实卡片引用率、请求量、耗时、危险动作拦截，查看回执和回滚 | 离线回放明确标识且不混入线上看板。真实调用需明确确认。回滚产生新版本并撤销旧交易授权 |

环境切换时撤销旧请求、订阅和缓存，重新鉴权。列表、草稿和诊断标识都按环境隔离。微服务接入现有 Prometheus、Grafana 和告警链路，单体使用现有轻量监控。新增统计按引擎、角色、有限工具名、结果码聚合，禁止使用订单号、用户 ID、会话号作为指标标签。管理端只读摘要由当前环境平台服务提供，微服务可经已签名同步链路分批上报，失败不阻塞用户回答。

## 7. 用户端小程序实施清单

继续使用微信原生 TypeScript 和现有独立 AI 入口。保留首页精选与双列社区，普通浏览和滚动不触发模型请求。

| 文件或页面 | 修改项 |
| --- | --- |
| `services/assistant.ts`、`assistant-stream.ts` | 能力协商、类型校验、分块解码、卡片补丁、断线续读、最终快照校验。新增事件只在已协商时接收 |
| `store/assistant.ts` | 拆出轮次控制、纯事件归并器和页面上下文适配，保留全局单会话。按环境、账号、会话、轮次和代次拒绝旧回调 |
| `assistant-panel`、`voice-entry`、自定义 TabBar | 保持同页单宿主，拖动手柄与消息区滚动分离。半屏、全屏、键盘共用几何计算。处理胶囊、安全区、窗口缩放和下拉刷新冲突。关闭动画结束再恢复底栏 |
| `assistant-message` | 每家店一段理由、一张卡。折叠展示已核实项、待核实项和更新时间。备选明确写出偏差。按需展开对比，不能用纯颜色区分状态 |
| `assistant-composer`、语音服务 | 生成时仍可输入并发送，空输入显示停止。发新问题先撤销旧轮和音频。重复点按、滑动取消、录音识别失败都保留可编辑草稿 |
| 首页、门店、套餐、订单、券页 | 根据页面生成操作建议，如“比较这两份”“这个订单能取消吗”。跳页保留会话并显式显示当前对象。切城清除旧候选引用和购买授权 |
| 历史与记忆 | 跨设备恢复只读卡片，过时结果可重新核验。偏好显示来源并可纠正、关闭、忘记。背景报告独立显示任务状态和取消入口，仅试点开启后可见 |

进度行只显示真实发生的动作，默认收拢为一行。慢查询保留已核实内容。用户往上阅读时禁止强制滚到底部，显示“有新结果”。连续事件合并局部 `setData`，避免整段聊天重复渲染。半屏助手、选城市、选地址、订单确认层互斥。价格变化时卡片明确展示差异并要求重新确认。

## 8. 开发顺序和交付门槛

以下按单人投入估算，含双端联调，不含等待外部授权。每阶段独立提交，验收后再扩大范围。使用最新 Beta 的前提是双端通过相同测试。

| 阶段 | 主要交付 | 退出条件 | 预计人日 |
| --- | --- | --- | --- |
| P0 兼容性与基线 | 两端最小 Agent、受控模型、一次真实工具回调、分块、取消和依赖对照 | 实际进入框架循环，能拿工具返回继续回答。旧 HTTP、音频与 Spring 容器均能启动，记录解析依赖 | 2–3 |
| P1 边界拆分 | 提取 `TurnEngine`、业务工具、证据和权限，建立两仓统一用例 | 原引擎行为回归通过，核心清单一致，旧客户端可用 | 3–4 |
| P2 正式接管 | AgentScope 规划、受控模型、11 个查询、2 个隔离预览、个性化和条件重规划 | 新引擎不依赖旧循环。超额、超时、拒绝授权和错误工具均有可解释结果 | 5–7 |
| P3 流式与跨页交互 | 事件桥、打断、卡片补查、半屏、历史和真机验证 | 四种新旧端组合均可用，重连无重卡，打断后旧内容不再写入 | 4–5 |
| P4 管理与诊断 | 配置 V2、策略热加载、实例回执、调用诊断、离线评测和回滚 | 管理员能定位真实降级原因。配置可在两环境独立发布和回滚 | 4–5 |
| P5 多角色与上线准备 | 只读委派、工具发现和任务清单实验、交易回归、删除旧循环、文档与安装器对齐 | 双端通过相同回归和故障注入。复杂任务收益可测，简单任务不多调模型 | 3–5 |
| P6 可恢复任务试点 | 单任务 Durable、Router 和异步 Worker、存储适配与恢复验证 | 重启、跨实例接管、删除、幂等和费用边界均通过才开功能 | 另计 4–7，存储适配工作量依试点复估 |

**核心阶段 P0–P5 合计约 21–29 人日。** P2 前可并行冻结管理与小程序契约，P3 和 P4 可独立推进。P6 与常规问答发布解耦。

### 8.1 P0 可以直接执行的检查

先在隔离开发分支记录两套原始依赖树，临时接入精确版本后再次对比。以下是实施阶段命令，未在本次设计中执行构建。

~~~powershell
mvn -version
mvn -f Roamly/pom.xml -pl ray-server -am dependency:tree -Dverbose
mvn -f Roamly-cloud/pom.xml -pl roamly-voice -am dependency:tree -Dverbose
mvn -f Roamly/pom.xml -pl ray-server -am test
mvn -f Roamly-cloud/pom.xml -pl roamly-voice -am test
python Roamly-cloud/scripts/verify_voice_core.py --compare Roamly
~~~

- 关注 Spring BOM 接管的 Reactor、Netty、Jackson 2 与 3、OkHttp、Okio、Kotlin、DashScope、OpenTelemetry 和日志实现。检查新增原生依赖在目标 Linux 镜像和本机是否可加载。必要时仅在执行模块做有证据的排除和版本对齐。
- IDEA 分别启动隔离单体和 voice 测试上下文。用可控响应驱动真实 `ReActAgent → AgentTool → ReActAgent`，断言工具参数、结果引用、终态、开销和取消。再用已核实免费权限进行最小只读供应商验证。离线成功和真实模型成功分别记录。
- Beta 失败先定位冲突并复测，仍不可用则以 2.0.5 重新构建两套适配器，用稳定版已有 API 和应用层校验，停用 Beta 专属功能。不同版本不放进同一类路径，框架降版不能靠后台热切换。
- 运行原有协议、交易、记忆、配置和跨服务鉴权测试。两端校验实际 `/v3/api-docs` 与网关路由。前端按项目已有脚本运行类型检查、组件测试、样式检查和开发者工具验收。

### 8.2 共同回归集

建立至少 60 条脱敏用例。比较旧引擎、候选版本在同一事实快照上的表现，同时保留真实只读冒烟。自动化按事实和业务边界断言，不比较固定自然语言。

| 类别 | 条数 | 必须通过的检查 |
| --- | ---: | --- |
| 推荐与多轮改条件 | 14 | 西安和其余两城、预算口径、否定、冷热、忌口、换批、指代、无结果、对比及页面跳转 |
| 证据、天气与路线 | 10 | 来源不可用、过期、路线无权限、拒绝定位、工具超时、部分结果、补查不改序、恶意评论不改变权限 |
| 历史与偏好 | 8 | 新设备续聊、跨城市和跨账号隔离、删除、拒绝学习、纠正、版本冲突和旧卡失效 |
| 交易 | 10 | 动作歧义、修改数量、拒绝口头确认、过期、换价、重复点击、并发、建待支付单、取消和库存恢复 |
| 流式与 UI | 10 | UTF-8 拆包、重复、缺片、重连、重发打断、键盘、半屏拖动、长列表、滚动和后台返回 |
| 发布与故障 | 8 | 旧配置、部分实例、策略撤权、额度失效、丢失回执、回滚、权限不足和环境隔离 |

正确性硬指标为越权操作、伪造候选、错误标记已核实、重复订单、跨轮串写均为 0。受控回放的必过断言全部通过。建议性能目标为同一测试环境下首个真实进度 P95 小于 500 ms、普通找店首张核实卡 P95 小于 5 秒、打断后界面停止旧内容 P95 小于 200 ms。记录样本数与网络条件，真实模型样本不足时只报告实测分布，不宣称达到 P95。按场景对比每轮模型调用、Token、完成率和无根据推荐率。多角色开关仅在复杂任务改善且预算内时保留。

真机专项覆盖小屏、长屏、安卓与 iOS、键盘弹出与收回、选城市、商品确认层、半屏上拉全屏、下拉关闭和恢复底栏。开发者工具无法覆盖的键盘行为保留真机检查项。交易只在隔离测试库使用专用账号，记录库存前后值和订单结果，不支付，不触发真实微信通知。

### 8.3 发布、回退和清理

1. 两环境各自保存当前发行物、配置版本、契约与指标基线。先完成只读和隔离测试，再选择开发环境发布。微服务按需先升级 identity、trade、platform 的兼容读端，再升级 voice、gateway，管理端和小程序最后协商新能力。单体独立执行同一套验收。
2. 先发布支持 V1 的双引擎构建，默认维持原行为。内部测试账号开启查询，再开启复杂场景和预览。灰度可按测试账号、10%、50%、100% 推进，小样本开发环境直接按账号验收即可。不要对真实问题同时请求两个模型做影子测试。
3. 越权、交易错误、跨用户串写立即停用相应能力。一般性能问题先关可选 Worker、任务和发现功能，再切回兼容配置。模型或授权不可用直接降级为基础查询。稳定运行后删除旧手写循环、废弃开关、失效提示词与重复协议。基础查询保留。
4. 移除旧实现后，回退依赖上个可用构建与匹配的策略版本。恢复 V1 兼容策略再回退二进制，禁止旧实例加载未知 V2 配置。回滚不恢复过期授权、旧卡或已取消任务。
5. 同步两仓 README、`BACKEND_DEVELOPMENT.md`、`docs/VOICE_ASSISTANT.md`、`docs/voice-core.json`、OpenAPI 和各前端使用说明。涉及实际表变化时更新 `DATABASE_SCHEMA.md`。微服务同步新机安装器、能力默认值、受信服务清单、镜像锁和离线包验证。基础安装不依赖额外机器、额外 AI 账号、RAG 服务或人工修改数据库。

## 9. 2026-12-28 本地验证记录

两套应用分别内置 AgentScope，保留各自 Spring 依赖管理。以下为此次 Maven 解析结果。

| 依赖 | ray-server | roamly-voice |
| --- | --- | --- |
| agentscope-core | 2.1.0-beta2 | 2.1.0-beta2 |
| Spring Core | 6.2.19 | 7.0.9 |
| Reactor Core | 3.7.19 | 3.8.7 |
| Jackson Databind | 2.21.4 | 2.21.5 及 3.1.5 |
| OkHttp | 5.3.2 | 4.12.0 |
| DashScope SDK | 2.22.4 | 2.22.4 |

本次执行定向回归。单体 96 项通过，微服务 106 项通过，其中基础设施 2 项、网关 19 项、平台 16 项、语音 69 项。共用核心清单版本为 `2026.12.28.6`。测试包含框架实际调用工具、工具结果回传、抢占取消、路线补查来源与重放、双版本规则检查、连续追问和评测权限。模型、地图和交易依赖使用隔离测试环境，未消耗外部模型额度。

~~~powershell
$tests = "-Dtest=ShoppingAgentTest,AgentProtocolTest,AgentPolicyTest,DialogueTest,Ai*Test,AdminAi*Test,AgentScope*Test,Evaluation*Test,Voice*Test,Gateway*Test"
mvn -B -ntp -f Roamly/pom.xml -pl ray-server -am test $tests "-Dsurefire.failIfNoSpecifiedTests=false"
mvn -B -ntp -f Roamly-cloud/pom.xml -pl roamly-voice,roamly-platform,roamly-gateway -am test $tests "-Dsurefire.failIfNoSpecifiedTests=false"
python Roamly-cloud/scripts/verify_voice_core.py --compare Roamly
~~~

小程序类型、代码、样式检查及 243 项测试通过，管理端类型和代码检查通过，52 项测试通过，另有 1 项在线测试跳过。两者均未据此判定真机验收通过。此记录只覆盖上述用例，未执行完整 60 场景、交易库存闭环、线上发布、故障注入或性能压测。

## 10. 设计资料

已比对参考工程、两端源码、管理端与小程序事件协议，执行双仓核心一致性检查，并查阅 [1.0.11 版本记录](https://github.com/agentscope-ai/agentscope-java/releases/tag/v1.0.11)、[2.0.5 版本记录](https://github.com/agentscope-ai/agentscope-java/releases/tag/v2.0.5)、[2.1.0-beta2 版本记录](https://github.com/agentscope-ai/agentscope-java/releases/tag/v2.1.0-beta2) 和 [Beta 核心源码包](https://repo.maven.apache.org/maven2/io/agentscope/agentscope-core/2.1.0-beta2/agentscope-core-2.1.0-beta2-sources.jar)。双端核心依赖已接入并执行隔离测试。此轮未修改数据库、线上配置或模型权限，真实模型和真机回归仍待部署后执行。

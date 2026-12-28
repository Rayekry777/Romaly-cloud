# 消费者语音助手联调指南

新增 [V2 交易、诊断和验收规范](ASSISTANT_V2.md)。V2 仍使用 /v1 路径，通过会话能力协商。

## AgentScope

`io.agentscope:agentscope-core:2.1.0-beta2` 随执行模块发布。每轮创建 `ReActAgent`、`Toolkit` 和单次 `AgentRun`，模型及业务调用回到持有当前授权的轮次线程。模型提供商、免费额度核验、偏好、候选事实与交易校验沿用平台实现。普通问答最多 4 轮模型决策，框架不自动重试。收起窗口只断开客户端流，主动停止或新问题抢占才取消原任务。普通问答重启后不自动重发模型请求。

**路线补查**　创建会话协商 `routePatchV1` 与 `turnEventsV1`。仅在服务端具备地图能力时启用。通过原有 turns 接口携带新 turnId、原 contextVersion、routeSourceTurnId、起点和固定文本“补查上轮推荐的路线”。历史会话同时传 conversationId 和 expectedRevision。不得携带页面、条件删除或抢占参数。仅允许同一会话最新的已完成 AI 门店或套餐结果，存在确认卡时拒绝。按门店去重，最多并行查询三家。NDJSON 的 `routePatch` 事件包含 sourceTurnId 及 patches，更新路线后再返回总结。用时由已核验的数据计算，模型只选后续建议，不接收精确起点。旧客户端继续使用原协议。

**套餐比较**　开发版新建会话协商 `comparisonV1`。当最新 AI 轮次有至少两张无交易动作的套餐卡，点击“比较价格和路程”。对 `/v1/voice/sessions/{sessionId}/comparisons/{turnId}` 使用 POST 启动或回读、GET 轮询、DELETE 停止。响应包含 turnId、status 和 summaries。状态为 RUNNING、COMPLETED 或 CANCELLED。会话、来源轮次或配置已变化时重新查询套餐。

执行器使用 `agentscope-durable-runtime`，价格与路程角色逐个提交检查点。只处理序号、实付分、人数和已经核验的路线耗时与方式。相同人数条件下比较卡面实付，不推断折扣后的整餐总价。缺少可比较路线时请用户选择起点。Redis 任务在 10 分钟内有效，扫描间隔 2.5 秒，恢复时跳过已提交角色。退出、删除或旧版状态失效后不可再读取结果。未完成的纯计算允许重做，不重放付费调用、订单或付款。

**发布前回归**　在调试工作台选择草稿或双版本，载入默认三题，执行离线检查。预算、步行条件应通过，取消订单应被拦截。开启主模型或轻模型的普通发布，在确认和提交时都校验该草稿、基准版本、摘要和规则对应的最新有效报告。草稿改动、报告超期或失败后重新执行。文本发布还必须通过当前候选的真实验收。回滚到启用文本的版本也要复查目标证据，紧急停用可独立执行。

**管理端评测**　首发默认选择草稿 CHECK。满足权限与免费资格后可隔离试评草稿。平台管理员使用下列路径，公共前缀为 `/v1/admin/ai`。所有请求都应携带当前环境的管理端身份。

| 方法与路径 | 用途 | 约束 |
| --- | --- | --- |
| POST /evaluations/preview | 绑定城市、目标、版本号、草稿、锁版本和最多三题 | CHECK 需编辑权限，LIVE 需发布权限和已核验的免费凭据 |
| POST /evaluations | 传 previewId、digest、confirmLive 和 Idempotency-Key 请求头 | 预览有效期 120 秒，同键重试读取原任务 |
| GET /evaluations | 本人最近 30 份报告 | 仅限本环境、未过期记录 |
| GET /evaluations/{id} | 查询本人的状态、证据和用量 | latest 返回本人最近报告，Redis 缓存 24 小时，数据库归档 30 天 |
| POST /evaluations/{id}/cancel | 停止本人任务的后续调度，双版本可用 side 参数指定 ACTIVE 或 DRAFT | 已发出的外部请求仍可能产生用量 |

队列只允许一次领取，20 秒未领取显示超时，执行窗口最长 120 秒。版本变化或凭据失效时停止后续真实调用。报告不回传原始问题、用户历史或内部票据。离线检查只对内置问题判定固定断言，自定义问题只解析。真实评测支持 chained=true 的按行多轮追问，生效版和草稿各自保存展示顺序。评测不读取私有业务，不写入记忆，不创建订单，不自动发布。每题每个版本最多 4 次模型请求。两版按同一问题复用参数相同的公开查询结果，不保证不同查询命中同一批数据。

微服务先部署 platform 与 voice，再更新网关和管理端。评测调度复用已签名的内部通道，新增 `POST /internal/v1/ai/evaluation`，不经过公网网关。运行 `python scripts/generate_gateway_routes.py`，发布后采集最新 OpenAPI 并运行 `python scripts/verify_public_api_inventory.py`。核对五个评测接口及三个比较接口。

微服务通过网关接入消费者小程序。默认关闭助手、音频和交易。未核实免费额度时可先联调平台只读查询，两个角色不可用时助手不出交易卡，也不接受原卡提交。

## 逐店输出与跨设备续聊

### 首页精选与页面上下文

首页用登录态请求 `GET /v1/voice/home-picks?cityCode=610100`，传六位城市编码。服务按当前时段、可用的天气缓存及用户授权偏好筛选平台门店，最多返回两家不同门店，不触发模型推理或额外天气请求。`mode` 为 `CITY` 或 `PERSONALIZED`，`items` 包含 `shopId`、`name`、`cover`、`category`、`score`、`avgPriceCents`、`voucherTitle`、`voucherPriceCents` 和 `reason`。游客走公开门店列表。精选失败不影响社区内容加载。

半屏和全屏助手复用同一个 `sessionId`。每次提问可附 `pageContext`，例如 `{"sourceType":"SHOP","sourceId":"123"}`。支持 `SHOP`、`PRODUCT`、`ORDER` 和 `VOUCHER`，业务数据仍按本人权限查询。通过 `removedConditions` 指定要移除的条件，可选 `budget`、`people`、`mildOnly`、`origin`、`source`、`keyword`、`sort`。

### 小程序接收事件

1. 创建会话时在 `clientCapabilities` 中声明 `turnEventsV1`、`interruptV1`、`historyV1`、`routePatchV1`，逐项检查返回的 `capabilities`。打断和历史依赖事件能力。缺少事件能力时使用原同步回复或 `turnProgress` 轮询。
2. 向 `/v1/voice/sessions/{sessionId}/turns` 提交 `turnId`、`text` 和 `contextVersion`。收到运行中回执后，用微信 `wx.request` 开启 `enableChunked`，GET 本轮 `/events?afterSeq=0`。流为 `application/x-ndjson`，每行一个 UTF-8 JSON 对象。网络分块可能截断汉字或合并多行，需要增量解码，保留未结束的一行。代理应关闭缓冲和转换。
3. 每行包含 `turnId`、`generation`、`seq`、`type`、`payload`。只渲染当前轮及当前代次，从 1 起连续消费。`stage` 更新进度，逐店推荐用 `blockId`、`ordinal` 将 `text` 与 `card` 配对，`followUps` 展示追问，`warning` 展示限制。服务校验候选和文案后输出，部分回答只在结束时补齐整段文字和卡片。
4. 断开时以最后连续展示的 `seq` 作为 `afterSeq` 重连，忽略重复事件，发现空缺时从缺口前重读。每轮最多 128 条事件，Redis 中事件和完整回复保留约 10 分钟，临时会话约 30 分钟。流结束但没有终态时先查原轮次，不重复提交问题。
5. 终态为 `done`、`cancelled` 或 `failed`。同步 `payload` 中的 `status`、`mode`、`contextVersion` 和已绑定的 `conversationId`、`revision`，按原轮次 GET 完整回复。流内不下发可执行交易卡。只有完整回复允许交易、操作编号与当前有效卡匹配且本人点击后才能发起确认。

生成中直接追问时，用新 `turnId` 提交新问题，同时携带 `supersedesTurnId` 和 `seenSeq`。`seenSeq` 表示旧轮已连续展示的最大序号，尚未展示时为 0。新轮只继承可见前缀中的选择，迟到旧事件不追加。单独停止用旧轮 `/cancel` 传 `generation` 和 `seenSeq`。停止回答不撤销已提交的交易。

### 同一账号跨设备继续

首次提问时创建历史记录，重试沿用同一 `createRequestId`。空记录不会进入列表。创建临时会话或绑定首轮时传 `conversationId`、`expectedRevision`，以后使用服务返回的新版本。临时上下文用 `contextVersion`，历史用 `revision`。接受问题和改名会推进历史版本，接收事件不会推进版本。

另一台设备在同一环境登录后，从列表选择会话，读取消息及最新版本，用原城市与会话编号新建临时会话。恢复经清洗的文本、公开卡片引用和筛选条件。确认凭证、精确位置、原始音频及私有订单操作不随历史恢复。单体与微服务之间不复制聊天记录。

删除临时会话只结束当前对话并撤回未提交的提议。删除历史会清除对应消息和标题，旧会话不能继续写入。历史、助手偏好与订单分别管理，删除聊天不会撤销订单或清空记忆。历史过期后立即不可读，后台按批次清理，去重标记保留一天。

## 双角色运行时与发布

部署只负责提供可信凭据、服务地址和能力上限。后台把模型、推理参数、模板、工具、记忆、音频与额度限制保存为一份完整配置，通过版本页发布、查看回执和回滚。会话服务每隔约 2 秒读取本环境快照，核对版本、代次、摘要及参数范围，再替换只读策略。读取失败、摘要不符或 7 秒未刷新时停止签发交易许可。发布成功和真实模型健康分开显示。回滚必须生成更高版本。

主角色 `PLUS` 处理复杂问题、受限工具和交易预览。轻量角色 `FLASH` 仅处理简单对话与偏好提取。两个角色固定使用 [百炼 DeepSeek 快照](https://help.aliyun.com/zh/model-studio/deepseek-v4-1-flash) `deepseek-v4.1-flash-1214`。两者共享故障状态与文本预算。无日期别名和其他日期快照均不能复用此模型的赠额。模型使用兼容的 Chat Completions 接口。流式路径发送 `stream=true`、`stream_options.include_usage=true`，关闭思考输出，按授权选择 `auto` 或 `none`。服务解析供应商 SSE，保留代码内的安全校验，小程序只接收校验后的业务事件。模板可引用 `{{city}}`、`{{people}}`、`{{budget}}`、`{{taste}}`。推理超过本轮时间、结果截断或工具参数不符合协议时回到基础查询。

[百炼公告](https://help.aliyun.com/zh/model-studio/removed-free-quotas)记载该快照于 2026 年 11 月 15 日停止向新人发放额度，已领取的额度在有效期内仍可使用。上线前逐项核对主账号、北京地域、工作空间、精确模型、实际余量、过期时刻与[用完即停](https://help.aliyun.com/zh/model-studio/new-free-quota)生效状态。只有日期时把该日北京时间零点作为保守停止时刻。无法核实时保留基础查询。

**文本推理与费用**　主、轻角色均使用百炼的 `deepseek-v4.1-flash-1214`。必须先在百炼核对这把 Key 所属账号的免费额度、有效期和用完即停。将 `ROAMLY_DEEPSEEK_FREE_ONLY` 设为精确模型名，`ROAMLY_DEEPSEEK_VERIFIED_UNTIL` 设为 UTC 截止时间。应用校验部署声明，无法读取百炼余额。模型资格过期、密钥缺失、供应商拒绝时回到基础查询并禁用交易。音频和地图仍有各自的资格与请求数限制。

**兼容与停用**　不改写历史快照。`quota.dailyLimit` 为 0 时关闭文本，-1 和原有效正数表示启用，`reserveTokens` 仅用于兼容。管理端只写 0 或 -1。文本停用无需文本凭据，仍启用的音频要独立检查。发布、回滚要求有相应权限的平台管理员核对差异并二次确认。

**用量口径**　`GET /v1/admin/ai/usage` 返回本环境累计和北京时间今日统计。每次外发调用一条，实际 Token 缺失存 NULL，失败与取消单列。旧预留记录不导入。进程内队列最多 4096 条，经策略心跳每批最多 16 条，平台用环境和调用 ID 去重，成功确认后移出队列。统计故障不阻止推理。异常退出可能丢失未同步的记录，统计不能用来对账。`complete` 反映当前实例上报及已入库记录的完整程度。

只改提示词或推理参数时，新轮次使用新值，进行中的轮次保留原快照。变更角色、工具、音频、记忆、交易权限或额度，以及执行回滚时，进行中的任务复查授权，旧音频票据和旧确认卡失效。确认时交易域检查 Redis 服务心跳、策略代次、本人和会话，在订单事务内再核验库存、金额和状态。成功结果可重复查询。管理端禁用学习或用户本人暂停后，禁止写入助手提取的偏好。缩短偏好保留时间只缩小偏好读取范围，聊天历史按独立规则清理。

监控通过内部 Micrometer 采集。整体 `roamly.voice.model.status` 为 -1 表示当前策略尚未成功探测，0 表示调用失败或已降级，1 表示最近一次真实调用成功。另有 `roamly.voice.policy.revision`、`roamly.voice.policy.reload`、`roamly.voice.policy.ack.errors`、`roamly.voice.requests`、`roamly.voice.tokens` 与 `roamly.voice.request.duration`。标签只包含角色及结果类别，不记录提交文字、身份、位置或密钥。验证时比较两端版本、回执及角色用量，再用西安两人预算 100 元、不辣的多轮问题观察工具和模板。失联时验证旧卡拒绝、语音降级与原订单结果仍能查询。

**旧环境迁移**　移除 `VOICE_MODEL`、`VOICE_FLASH_MODEL`、`VOICE_ASR_MODEL`、`VOICE_TTS_MODEL`、`VOICE_SPEAKER`。模型和语音参数改为后台发布。不要把旧模型的授权、有效期和日上限抄给新模型。先在基础模式核实实例与版本回执，再逐项核实授权。

## 2.1.0 版历史验证记录

微服务定向测试共 80 项通过，包含 identity 6 项、platform 12 项、trade 13 项和 voice 49 项。 两版 `voice-core` 清单比对通过，小程序 `npm run verify` 的 45 个文件共 195 项用例通过。覆盖提示词更新保持本轮快照、权限回滚拒绝旧票、握手中途换版、模型停用与共享额度耗尽。外部服务由测试替身模拟，未连接真实模型、远程业务库或微信真机。

## 2.0 版历史验证记录

| 范围 | 环境、版本与结果 |
|---|---|
| 离线替身、接口与交易边界 | 本地工作树 2.0.0，Java 21，网关 8、身份 9、商品 9、交易 19、语音 33 项，共 78 项通过。网关校验 15 个助手操作的归属和兼容前缀。共享协议与另一后端清单比对一致 |
| 隔离环境数据库迁移 | 本地 MySQL 8.0.45 临时库，按序执行 identity V1–V4、trade V1–V8、product V1–V3 的 SQL。未在目标机运行 Flyway。连续执行两次套餐演示脚本，最终 31 条，未覆盖现有开发库 |
| 小程序与运行环境 | 本地 `npm run verify` 45 个文件共 194 项通过。开发网关仍是旧版，新记忆接口返回 404。发布和端到端复测待完成 |
| 已核实免费能力后的真实模型、天气、路线与真机语音 | 待验证，逐项记录，未核实不调用 |

### 2.0 版验收范围

网关 15 项操作、内部签名和 57 张业务表归属已单独校验。`scripts/test_configure_agent129.py` 验证空白配置、信任范围和额度限制。服务间真实调用、故障恢复及交易库存闭环须在隔离部署后验证。离线模型和高德用例输入固定，测试结果不代表线上回答质量。

| 方案场景 | 自动化证据 | 还需实测 |
|---|---|---|
| A01–A02 天气、偏好 | `ShoppingAgentTest` 验证西安天气依据、天气失败提示、偏好重排与指令隔离 | 真实天气变化、冷启动及不同偏好下的建议质量 |
| A03–A05 人数、金额、路线与指代 | 总额与人均、未知辣度排除、第二家路线、起点不符、评价追问、城市切换 | 高德实测步行与驾车，多页实际目录重复情况 |
| A06–A08 个人范围与记忆 | `VoiceTradeServiceTest`、`AgentMemoryServiceTest` 验证本人券包、冲正、手动优先、删除后迟到事件和暂停。模型工具拒绝未知参数与操作 | 真实核销和退款全流程，模型提取准确性 |
| A09–A10 确认及回滚 | 交易单测覆盖版本、改价、旧表、并发、过期与撤销。小程序对未决操作只回查 | 目标环境网络中断、订单与库存最终一致性 |
| A11–A12 模型与弱网 | `AgentProtocolTest` 校验配额、轻量角色不可用时简单对话、两个角色关闭、同轮回放、异步轮询，重复查询不调用模型 | 真实供应商拒绝、端到端耗时和熔断恢复 |
| A13–A14 音频与兼容 | 客户端用例覆盖能力协商、转写去重和拒绝操作处理，服务端校验票据与会话归属 | 微信开发者工具、真机和新旧版本组合 |
| A15 休闲娱乐 | 多轮测试切换意图、重置用餐约束与人数，商品卡显示已有预约信息 | 实际娱乐套餐和预约规则，不能凭在售状态推断余位 |

### 旧版验证记录

下表保留升级前的联调结果。新版助手交易须通过下文的模型可用性及授权校验。

| 已验证 | 仍待验证 |
|---|---|
| 登录后文字找店、套餐查价、订单查询、购买预览和撤回。96 元套餐的确认卡生成约两秒后剩余 118 秒，撤回后测试库仍为 52 单 | 模型调用、WSS 录音及播报、真机权限、微服务确认提交与取消的完整链路、Seata 故障回滚 |

[开发机配置及验收记录](DEV_VM_129.md) · [网关操作归属](baseline/voice-operations.json) · [配置参考](CONFIGURATION.md#roamly-voice)

## 在 IDEA 启动

使用 JDK 21，按根 pom 导入 Maven，使用项目现有本地配置。不要在仓库提交密钥。

使用 `com.roamly.voice.VoiceApplication` 启动助手，无独立 MySQL 库。依次核对各服务迁移、Redis、签名信任、服务发现和网关路由。先在隔离环境升级，保留现有数据及迁移历史。

| 所属服务 | 数据迁移及用途 |
|---|---|
| platform | [V8](../roamly-platform/src/main/resources/db/migration/V8__ai_config.sql) 建立助手配置版本、发布与回执记录，[V9](../roamly-platform/src/main/resources/db/migration/V9__ai_usage_event.sql) 记录调用用量，[V10](../roamly-platform/src/main/resources/db/migration/V10__ops_alert.sql) 保存告警和已读记录 |
| identity | [V4](../roamly-identity/src/main/resources/db/migration/V4__private_agent_memory.sql) 建立本人设置、记忆、学习信号和门店收藏 |
| identity | [V5](../roamly-identity/src/main/resources/db/migration/V5__agent_conversation_history.sql) 新增本人会话和消息表。voice 只存临时状态，不直接读写 identity 库 |
| product | [V3](../roamly-product/src/main/resources/db/migration/V3__product_dining_fact.sql) 建立套餐属性表。仅三城演示库在原种子导入后可选用 [agent-product-demo.sql](agent-product-demo.sql)，只在 product 库执行 |
| trade | [V7](../roamly-trade/src/main/resources/db/migration/V7__voice_trade_action.sql) 建立确认卡表，再由 [V8](../roamly-trade/src/main/resources/db/migration/V8__voice_assistant_lease.sql) 增加 `assistant_epoch`。缺少有效授权版本的历史卡不能提交 |

- voice 设置 `SERVER_PORT`、`REDIS_HOST`、`REDIS_PORT`、`REDIS_PASSWORD`。voice 与 trade 须能访问同一 Redis 的助手授权数据。启用 `discovery` profile 时沿用 Nacos 连接参数、`roamly-dev` 命名空间及 `ROAMLY` 分组。网关默认按 `lb://roamly-voice` 寻址。
- voice 同步配置使用独立的 `RAY_INTERNAL_AI_KEY_ID`、`RAY_INTERNAL_AI_PRIVATE_KEY`，仅授权 `platform.ai.sync`。将公钥和调用范围加入 platform 的 `ROAMLY_AI_TRUSTED_KEYS`。以下其余签名配置对应的公钥和权限追加到目标服务的 `INTERNAL_TRUSTED_KEYS_JSON`。保留既有信任项。私钥只注入调用方。内部接口不向小程序或网关暴露。

| 调用关系 | 调用方配置 | 目标端允许的范围 |
|---|---|---|
| roamly-voice → identity | `RAY_INTERNAL_KEY_ID`、`RAY_INTERNAL_PRIVATE_KEY` | `identity.consumer.verify`、`identity.memory.read`、`identity.memory.express`、`identity.history.read`、`identity.history.write` |
| roamly-voice → trade | `VOICE_TRADE_KEY_ID`、`VOICE_TRADE_PRIVATE_KEY` | `trade.voice.propose` |
| roamly-identity → trade | `RAY_INTERNAL_LEARNING_KEY_ID`、`RAY_INTERNAL_LEARNING_PRIVATE_KEY` | `trade.learning.read`，仅获取有效消费摘要 |

网关支持原路径与 `/api` 前缀。214 项冻结操作中保留 206 项，另有 17 项微信与存储操作和 14 项别名。另在 [voice-operations.json](baseline/voice-operations.json) 注册 26 项助手 HTTP 操作，其中首页精选、会话、轮次和对比 10 项归 voice，确认与回查 2 项归 trade，记忆、收藏、信号和历史 14 项归 identity。变更后用 `scripts/generate_gateway_routes.py` 生成路由。音频 WS 独立匹配 Upgrade，代理需透传握手头。测试文档聚合须开启 `GATEWAY_DOCS_ENABLED` 与 `VOICE_DOCS_ENABLED`。

### .129 开发机部署准备

本机 `.runtime/apps129.py` 在 Git 忽略目录中，单独交付。目标机须同步 [configure_agent129.py](../scripts/configure_agent129.py) 到其 `build/scripts` 目录，并在签名对准备好之后、序列化信任表之前调用 `configure(E, pair, overrides)`。生成器从受限配置目录读取可选的 `voice-agent.env`，参考[空白模板](../deploy/voice-agent129.env.example)。不要提交实际凭据。先备份数据库并在隔离环境试迁移。保留旧版信任项，先发布 platform、identity、product、trade，再发布 voice、gateway。核对 trade 的 `VOICE_LEASE_DATABASE` 指向 voice 所用 Redis 库，独立于交易主库。

`voice-identity-v3` 在消费者校验和记忆授权之外增加 `identity.history.read` 与 `identity.history.write`。滚动升级期间保留 v2 原有权限。先确认 identity 与 voice 连接相同 Redis 实例和逻辑库，开发机生成脚本使用库 0。trade 业务 Redis 仍独立。`POST /internal/v1/agent-history/lookup`、`/begin`、`/save` 只允许内部签名调用，校验当前消费者与对应读写权限，禁止通过网关暴露。

### 从文字查询开始

1. 在 `roamly-voice` 设置 `VOICE_ENABLED=true`，保持 `VOICE_AUDIO_ENABLED=false`，暂不注入模型密钥。在 `roamly-trade` 保持 `VOICE_ACTIONS_ENABLED=false`。即使仅做查询，也要按上文配置内部身份。
2. 在小程序开发版「我的 → 开发调试中心」选择微服务并重新登录。API 使用 `http://192.168.126.129:18080/api`，媒体根地址为 `http://192.168.126.129:18080`。登录消费者账号，在西安首页问“附近有什么好吃的”。检查门店卡，进入套餐页再问“这个套餐多少钱”。
3. 此时输入“买第一个”应得到只读提示。仅在隔离环境用健康的测试替身或已核实免费且可用的主角色，开启 trade 交易开关后再测预览、撤回与点击。预览和撤回不改变库存。

## 配置和启用顺序

助手、模型、地图与音频由 `roamly-voice` 配置，交易开关在 `roamly-trade` 生效。完整清单见[配置参考](CONFIGURATION.md#roamly-voice)。更新运行环境后让相应进程重新加载配置。

**开发环境只使用已核实的免费额度。** 在供应商侧逐项核对账号、地域、模型、免费剩余额度、有效期及超额停用条件。不能排除额外付费时保持该能力关闭，改用测试替身。应用不会代查供应商余额，也无法通过本地请求计数保证账单为零。

| 变量 | 生效条件与默认行为 |
|---|---|
| `RAY_AGENT_HISTORY_RETENTION_DAYS` | 在 identity 配置，默认 30 天，可设 1 至 365。每次接受新问题时重算，独立于偏好保留期 |
| `ROAMLY_AI_INSTANCE_ID` | 默认 `default`，多副本时逐个配置，与后台预期实例清单保持一致 |
| `VOICE_ENABLED` | 默认 `false`。开启消费者助手会话后可先用文字做基础查询 |
| `VOICE_VERIFIED_FREE_FEATURES` | 仅可单独授权 `WEATHER`、`ROUTE`、`ASR`、`TTS`。旧的 `PLUS` 与 `FLASH` 授权不会开启 DeepSeek |
| `VOICE_FREE_DAILY_REQUESTS` | 仅适用于地图和音频，默认 `0`，必须为正数。Redis 按能力分别计数，以 UTC+8 的自然日为界。一次对话可能发起多次请求 |
| `VOICE_FREE_UNTIL` | 仅适用于地图和音频，默认空，填 ISO 8601 UTC 截止时刻，末尾用 `Z`。服务端要求剩余时间超过 60 秒 |
| `DASHSCOPE_API_KEY` | 服务端百炼凭据，适用于主角色、轻量角色、识别及合成。只有凭据不能启用外部调用 |
| `ROAMLY_DEEPSEEK_FREE_ONLY` | 默认空，人工核验后须精确填写 `deepseek-v4.1-flash-1214`。旧文本模型变量不再决定模型选择 |
| `ROAMLY_DEEPSEEK_VERIFIED_UNTIL` | 默认空，UTC 核验有效截止时刻，距到期不足 60 秒即拒绝 |
| `VOICE_MODEL_ENDPOINT` | 默认空。推荐使用 `https://{WorkspaceId}.cn-beijing.maas.aliyuncs.com/compatible-mode/v1/chat/completions`。北京公共兼容和试用入口的手工设置见下方 |
| `AMAP_WEB_KEY` | 高德 Web 服务凭据，天气与步行、驾车路线分别由 `WEATHER`、`ROUTE` 授权 |
| `VOICE_DEV_OPEN_METEO_ENABLED` | 默认关闭。仅在个人非商业开发环境显式设为 `true` 时启用[三城天气估算](#个人开发环境的三城天气估算)，不改变路线、模型及其他外呼开关 |
| `VOICE_AUDIO_ENABLED`、`VOICE_ORIGIN` | 音频默认关闭。开启后按能力签发票据，默认 WS 来源为 `https://servicewechat.com` |
| 后台音频参数 | 当前通过白名单的组合为 `paraformer-realtime-v2`、`cosyvoice-v2`、`longwan_v2`。启停和超时由已发布版本控制 |
| `VOICE_ACTIONS_ENABLED` | 默认 `false`。控制交易预览及确认，不能替代模型可用性、本人权限和动态授权校验 |

地图与音频外呼仍需核对能力登记、独立日限、免费期限与凭据。两个环境的用量不合并，实际免费余额以百炼为准。

### 个人开发环境的三城天气估算

仅在符合 [Open-Meteo 免费服务条款](https://open-meteo.com/en/terms)的个人非商业测试中使用。显式设置 `VOICE_DEV_OPEN_METEO_ENABLED=true`，激活 `dev` 或 `dev,discovery` 并重新加载服务。其他 profile 组合忽略此选项，继续使用原有高德授权规则。必须同时开启 `VOICE_ENABLED`、发布启用的助手策略并允许 `getWeather`。没有高德授权时保持 `VOICE_VERIFIED_FREE_FEATURES` 中的 `WEATHER` 关闭，不填写高德凭据。此选项不授予模型、路线或语音调用权限。

开发天气源使用固定的西安、杭州、西宁市中心坐标请求 [Open-Meteo 天气 API](https://open-meteo.com/en/docs)，不传用户坐标、原话、账号或凭据。按北京时间展示当前模型估算与含今日在内的四天预报。时间指模型数据对应的时刻。天气码按 WMO 表中文转述，数据来自 [Open-Meteo](https://open-meteo.com/)，采用 [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)。展示天气时保留来源和许可链接。

请求固定 HTTPS 地址，禁止重定向，超时取剩余轮次时间与 2.5 秒的较小值。每个进程每城最多五分钟请求一次，首次成功后缓存十分钟，命中缓存仍检查新鲜度。数据超过三十分钟、比当前时间晚两分钟以上、城市或日期不符时不采用。失败时提示天气不可用，保留平台查询，不再请求高德。运行 `DevWeatherTest` 可离线检查开关、权限、缓存、新鲜度和超时。

### 临时使用北京兼容入口

尚未启用业务空间专属域名时，可以将 `VOICE_MODEL_ENDPOINT` 手工设为 `https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions`。若需单独验证试用入口，可改为 `https://trial.cn-beijing.maas.aliyuncs.com/compatible-mode/v1/chat/completions`。两者均须精确匹配完整地址，包括大小写，不得添加端口、查询参数、片段或末尾斜杠。修改环境变量后重新加载进程。程序只调用配置的地址，失败不会换域名重试。

[百炼地域说明](https://help.aliyun.com/zh/model-studio/regions)将公共域名列为存量兼容入口，自 2026 年 9 月 30 日起不再支持新特性。使用前逐一核对该入口的快照访问权限、免费余额、有效期及用完即停。允许使用域名不会开启助手、发布模型策略或跳过免费资格核验。未授权的试调只检查本地配置。

## 对话和交易如何衔接

1. **先建议再追问**　在西安问“最近天气推荐吃什么”。主角色可请求城市天气、平台门店、评价和套餐工具，获得执行结果后再决定下一步。先给有依据的建议，人数、预算等信息有价值时再追问。天气查询使用城市编码，路线需要合法起点与门店坐标。天气或路线不可用时保留平台查询，不编造实时信息。
2. **延续条件**　补充“两人共 100 元，不吃辣”。人均只是估算，套餐价和交易报价以平台数据为准。人数、辣度和冷热仅使用有依据的商品属性。用“买第二个”时必须能定位到本次已展示的套餐，门店序号不能代替商品编号。
3. **管理记忆**　轻量角色负责简单问答和受限偏好提取。本人稳定表达、收藏、浏览与有效消费可用于个性化。临时预算和同行者要求只留在本次任务。支持查看来源、修改、删除、清空或暂停学习。删除记忆保留原始订单和收藏，旧信号不得重新填回。
4. **按轮次区分模式**　`AI` 表示智能回答，`BASIC` 表示规则与平台查询。缺少主角色时不允许助手交易，短对话可以由仍可用的轻量角色处理。两个角色不可用时只读。天气、路线、识别、播报的故障分别处理。
5. **点击确认**　明确的购买或取消请求由主角色选择预览工具，服务端解析本人已展示的目标和数量并重新报价。只有有效的 `ORDER_PREVIEW` 或 `CANCEL_PREVIEW` 卡、`canTrade=true` 且 `activeActionId` 匹配时才开放点击。数据库时钟判定 120 秒有效期。改量、撤回、模型降级或授权版本失效后不得重新启用旧卡。口头确认不会提交，支付仍需前往订单页手动发起。

## v1 协议

以下 HTTP 操作沿用消费者 Bearer，ID 使用字符串，金额使用分。除成功的事件流按行返回 JSON 外，普通接口沿用统一结果信封。原有 `turnProgress`、`evidenceCards`、`memory`、`audioCapabilities` 可与 `turnEventsV1`、`interruptV1`、`historyV1` 一起协商。只使用服务返回的能力，旧客户端可保留同步回复结构。

| 方法与路径 | 数据及行为 |
|---|---|
| GET /v1/voice/home-picks | `cityCode` 指定城市，返回精选模式、生成时间和门店列表 |
| POST /v1/voice/conversations | `createRequestId` 与 `cityCode` 幂等创建本人历史 |
| GET /v1/voice/conversations | 默认 `limit=20`，下一页传 `cursor`，返回 `items` 与 `nextCursor` |
| GET /v1/voice/conversations/{conversationId}/messages | 默认 `limit=30`，往前翻传 `before`，返回 `conversation`、按序排列的 `items` 与 `nextBefore`。两处 `limit` 均为 1 至 50 |
| PUT /v1/voice/conversations/{conversationId} | 用 `title`（1 至 60 字）和 `expectedRevision` 改名 |
| DELETE /v1/voice/conversations/{conversationId} | 查询参数 `expectedRevision` 校验后删除本人历史 |
| GET /v1/voice/sessions/{sessionId}/turns/{turnId}/events | `afterSeq` 为已显示游标，按行读取后续事件，首次传 0 |
| POST /v1/voice/sessions/{sessionId}/turns/{turnId}/cancel | 传 `generation`、`seenSeq` 停止本轮生成 |
| POST /v1/voice/sessions | 传 `cityCode`、可选真实定位和 `sourceType`、`sourceId`。来源为 SHOP、PRODUCT、ORDER、VOUCHER。重连传原 `sessionId`。返回上下文版本、协商能力、`mode`、`audio`、`asr`、`tts` 和可选票据 |
| POST /v1/voice/sessions/{sessionId}/turns | 传 `turnId`、`text` 和 `contextVersion`。可附自选起点 `originLongitude`、`originLatitude` 与 `originLabel`，或用 `clearOrigin=true` 清除。一次提问使用同一编号，禁止变更内容后复用 |
| GET /v1/voice/sessions/{sessionId}/turns/{turnId} | 只读查询原轮次。收到 `RUNNING` 后按 `pollAfterMs` 继续查询，用 `stage` 更新进度。完成后才更新版本，失败或取消时停止。断网不重复启动模型或工具 |
| DELETE /v1/voice/sessions/{sessionId} | 结束会话并撤回未提交提议 |
| POST /v1/voice/actions/{actionId}/confirm | 点击后仅传 `sessionId`。服务端重新校验归属、金额、授权版本和操作状态 |
| GET /v1/voice/actions/{actionId} | 只读回查本人结果。提交结果未知或 `PENDING` 时只查询原操作。仅 `SUCCEEDED` 且返回 `orderId` 才显示成功 |
| GET /v1/voice/memories | 获取本人记忆、可编辑选项、来源、更新时间、学习开关及顶层版本号 |
| PUT /v1/voice/memories/{id}、DELETE /v1/voice/memories/{id} | 修改传 `version`、`value`，删除用查询参数 `version`。使用顶层版本，冲突后重新读取 |
| PUT /v1/voice/memory-settings、DELETE /v1/voice/memories | 设置传 `version` 与 `learningEnabled`。清空使用查询参数 `version`，界面先确认 |
| GET /v1/voice/favorites、PUT /v1/voice/favorites/{shopId}、DELETE /v1/voice/favorites/{shopId} | 查看、收藏或取消收藏，返回 `shopIds` |
| POST /v1/voice/signals | 主动浏览的稳定 `eventId`、`targetType`（SHOP 或 PRODUCT）和 `targetId`。客户端不提供偏好分值 |
| WS /v1/voice/ws | 握手携带 `Authorization` 与 30 秒有效的一次性 `X-Voice-Ticket`。收到 `ready` 后发送 `turn.start`、16 kHz 单声道 16 位 PCM、`turn.end`。只有 `asr.final` 触发 HTTP 提问。`speak` 引用已完成轮次，`interrupt` 打断播报 |

完成时读取 `status=COMPLETED`、`mode`、`caption`、`cards`、`warnings`、`evidence`、`followUps` 及交易许可。会话空闲约 30 分钟过期，回复缓存 10 分钟，重放要求上下文版本仍匹配。同一操作超时后使用原编号查结果。

**数据范围**　不要把登录凭据放进 URL、模型消息或日志。模型可能收到处理后的用户文字、偏好维度与候选摘要。仅按授权向高德发送天气城市或路线起终点。启用音频后录音会发给识别服务，播报文本会发给合成服务。上线前检查 HTTPS/WSS、合法域名、麦克风与位置信息授权。

### 最小文字查询示例

在受信任的开发网络中使用独立的演示账号。将以下代码保存为 Python 3 脚本，安装 `requests` 后从终端运行。账号和密码交互输入。脚本只查询西安的门店，完成后关闭助手会话并退出本次登录。此例不声明新能力，用于验证兼容旧版的同步回复。测试前检查外部能力保持关闭。

```python
import getpass
import uuid
import requests

base = "http://192.168.126.129:18080/api/v1"
http = requests.Session()

def call(method, path, body=None):
    r = http.request(method, base + path, json=body, timeout=20)
    r.raise_for_status()
    if r.status_code == 204:
        return None
    result = r.json()
    if result["code"] != "OK":
        raise RuntimeError(result["code"])
    return result["data"]

auth = call("POST", "/auth/password-sessions", {
    "phone": input("测试账号手机号：").strip(),
    "password": getpass.getpass("测试账号密码："),
})
http.headers["Authorization"] = "Bearer " + auth["accessToken"]
try:
    session = call("POST", "/voice/sessions", {"cityCode": "610100"})
    path = "/voice/sessions/" + session["sessionId"]
    try:
        reply = call("POST", path + "/turns", {
            "turnId": uuid.uuid4().hex,
            "contextVersion": session["contextVersion"],
            "text": "附近有什么好吃的",
        })
        print(reply["caption"], len(reply["cards"]))
    finally:
        call("DELETE", path)
finally:
    call("DELETE", "/auth/session")
```

未传定位时按城市推荐。若要继续问“第一家评价怎么样”，在关闭会话前沿用 `path`，为新问题生成新的 `turnId`，并取上一轮的 `reply["contextVersion"]`。

## 排查顺序

| 现象 | 检查项 |
|---|---|
| `VOICE_DISABLED` 或无法出卡 | 检查助手与交易开关、主角色可用性、迁移和 Redis 授权版本。基础查询模式下拒绝助手交易是预期行为 |
| `VOICE_STALE` | 同步会话的 `contextVersion`。会话已关闭或过期时新建会话，交易结果未明时先按原操作编号回查 |
| `CONVERSATION_CONFLICT`（409） | 保留未发草稿，重读列表与最新消息后用新版本继续，不自动覆盖另一台设备的更新 |
| `CONVERSATION_NOT_FOUND`（404）或 `CONVERSATION_CITY_CHANGED` | 已删除、已过期或无权访问时退出历史。城市不匹配时切回会话城市或新开对话 |
| `HISTORY_UNAVAILABLE` | 核对历史迁移、Redis 和服务授权，重读历史确认写入状态。需要临时对话时明确提示用户 |
| 回答一次性出现或缺块 | 运行 VoiceStreamHttpTest 核对每行刷新 Servlet 响应，运行 GatewayRoutingTest 验证网关转发 NDJSON。再核对能力协商、分块解码和已显示游标，并与整轮回复对照 |
| 可以打字，无法录音 | 确认会话响应的 `audio` 和 `ticket`。有票据时检查握手请求头、来源、代理升级配置和麦克风权限。重连要换新票据 |
| `VOICE_QUOTE_CHANGED` | 重新查看当前套餐和应付金额，请用户核对新卡，不自动提交 |
| 卡片刚生成就过期 | 对比设备时间、响应的 `expiresAt` 和数据库会话时区。数据库判定是最终依据 |
| 签名校验失败或查询套餐报错 | 核对上文三条服务调用关系的签名权限、请求编号与 `traceparent`。开发机只在 voice 关闭 Feign 的自动 Micrometer 注入，详见[验收记录](DEV_VM_129.md) |

## 离线回归和上线复测

1. 运行 `mvn -o -ntp -pl roamly-identity,roamly-platform,roamly-product,roamly-trade,roamly-voice,roamly-gateway -am test "-Dtest=AgentProtocolTest,AgentHistoryServiceTest,HomePicksServiceTest,ModelStreamTest,AgentHistoryContractTest,ConversationHistoryTest,VoiceRuntimeTest,TextQuotaTest,AgentPolicyTest,AudioSocketTest,AiReleaseServiceTest,AiReleaseMonitorTest,AdminAiConfigControllerTest,AiSyncControllerTest,ShoppingAgentTest,DialogueTest,VoiceSessionsTest,VoiceTradeServiceTest,AgentMemoryServiceTest,LearningHistoryRepositoryTest,AssistantLeaseTest,BusinessToolsTest,VoiceApplicationTest,GatewayRoutingTest,VoucherProductServiceImplTest,VoucherProductMapperSqlTest,VoucherProductServiceWiringTest,VoiceActionOpenApiTest,VoucherOrderTransactionTest,AgentMemoryContractTest,AgentMemoryScopeTest" "-Dsurefire.failIfNoSpecifiedTests=false"`。离线运行需要本地 Maven 已缓存依赖。对模型、高德请求使用测试替身。
2. 运行 `python scripts/verify_voice_core.py --compare ../Roamly`。跨仓共享清单覆盖行为核心，不校验独立的鉴权、存储和部署适配。
3. 真机联调时记录实际环境、模型、外呼次数、首个进度与最终答复耗时、失败原因和降级次数。禁止记录令牌、券码或精确起点。

## 待复测场景与回退

新版联调单独记录环境、模型可用性、首段文字和首卡耗时，以及微信开发者工具与真机的差异。依次覆盖精选空结果、页面切换、断开续读、生成中追问、显式停止、双设备改名冲突、删除后旧会话写入和历史卡片只读。回退客户端可停报新增能力，恢复轮询，保留历史表。下文及旧版验收记录不代表本轮联调结果。

1. 先在基础模式查询西安门店和本人订单，验证“买第一个”不能出卡。再使用离线替身或已核实免费的能力，连续问“最近天气推荐吃什么”“两个人共 100 元，不吃辣”“第二家步行多久”。核对天气依据、预算口径、口味和实际起点。再试“换一批”。门店人均由元转换为分，券价和订单金额已经是分。
2. 在已授权交易的隔离环境问“第二家评价怎么样”“看看套餐”“对比套餐”“买第一个”“改成两份”。旧卡应失效。试说“确认下单”，再说“算了”，均不得生成订单。重新发起并点击卡片，订单应为待支付，支付必须到原订单页手动发起。
3. 改价、售罄、限购、切换用户、过期、并发点击以及断线时核对订单和库存。测试“查待支付订单”“取消第一单”，只允许取消本人待支付订单。在测试环境核对取消与支付竞争时的最终库存和状态。
4. 券包仅显示摘要，快过期为未来七天内。用多门店、已退款、过期和其他账号的券验证过滤。没有定位或麦克风权限时核对城市推荐和文字兜底。
5. 在助手记忆中测试修改、删除、清空、暂停与恢复，检查同一用户删除前的行为不会重新生成旧偏好。切换账号时应隔离对话、记忆和收藏。
6. 紧急停用先关闭所有交易实例的 VOICE_ACTIONS_ENABLED，保留结果查询和常规订单功能。隐藏入口，再停音频与会话，等旧卡两分钟有效期结束再回退接口。保留表和订单，核对结果未明的操作。紧急停用同时关闭交易总开关，并核对旧卡已被拒绝。

## 独立构建和同步

本仓可单独运行 `mvn -B -ntp test` 和 `python scripts/verify_voice_core.py`。对照版本时加 `--compare 另一后端根路径`。清单涵盖 `dialogue`、`agent` 两个包、共同用例和提示词。审查变更后用 `--refresh 版本号 --source 来源提交号` 更新清单。初次本地实现无提交号，标记为 working-tree。框架、鉴权、交易适配与部署配置分别维护。

## 2026-12-28 开发验收

开发机 .129 更新了 gateway、identity、platform、voice，平台库 V12 已执行。四项健康检查及发布包校验通过。三个服务的实际 OpenAPI 与采集文件相符，公共契约严格检查通过。测试按模块去重统计，gateway 19 项、identity 6 项、platform 17 项、voice 60 项、公共模块 2 项。跨 JVM 恢复用独立 Java 进程加载已提交的 Durable 检查点，未在运行中的集群强制停机。真实推理使用已配置的百炼兼容入口，管理端评测回报 AgentScope。微信开发者工具在套餐 57190 上点击确认创建一份待支付订单，点击该笔订单的取消卡后状态为 CANCELED，库存 51 → 50 → 51，付款时间为空。未发起支付或微信订阅推送。

# 后端开发与设计契约

> 2026-12-28 · [助手 V2 候选](docs/ASSISTANT_V2.md)已完成本地定向验证，尚未发布。交易使用登录态快照异步报价。管理端诊断需发布权限。当前候选未满足真实联合验收条件。

## AgentScope 运行契约

平台库由 Flyway 执行 `V12__ai_evaluation_report.sql`，先升级 platform，再更新 voice、identity 和 gateway。 运行 `AiReleaseServiceTest` 验证确认和提交时的双重校验，`EvaluationWorkerTest` 验证交易隔离，`DurableComparisonTest` 验证独立 JVM 恢复。两端比较任务使用相同 SDK 版本和协议，各自保存执行状态。更改角色版本、计价含义或评测规则时同步调整检查点版本或评测标识。详见[小程序与管理端验收步骤](docs/VOICE_ASSISTANT.md#agentscope)。

[微信登录、助手核验与存储管理](docs/AGENT_STORAGE.md) · 消费者仅使用微信登录。升级已有开发库前请先阅读增量迁移步骤。

[AgentScope Java 迁移方案](docs/AGENTSCOPE_MIGRATION.md)覆盖 2.1.0-beta2 兼容性验证、双端编排、工具与交易授权、管理端和小程序联调。当前运行方式仍见[助手指南](docs/VOICE_ASSISTANT.md)。

scope: Roamly Cloud 当前实现与维护
reviewStatus: confirmed
implementationStatus: 已实现

本文件维护当前开发约束，运行 OpenAPI 是接口真源，各服务有序 Flyway 迁移是数据库真源。架构见 [README](README.md)，数据摘要见 [数据库结构](DATABASE_SCHEMA.md)，操作文档见 [导航](docs/README.md)。

## 模块与数据边界

Gateway、无独立业务库的 roamly-voice 和九个有库服务共同组成当前源码。identity、merchant、platform、content、product、trade、finance、support、discovery 分别使用独立库与账号。计入 identity V5、platform V10 后有 64 张业务事实表、36 张通用技术表、7 张服务专用技术表和 3 张发现投影，共 110 张非 Flyway 表。已部署基线另计。

每表只有一个服务可写，禁止跨库SQL、共享Entity/Mapper、业务模块互相Maven依赖。跨域使用最小DTO、签名内部HTTP与已提交事件，共享模块仅提供协议、客户端和基础设施。静态边界门禁与真实账号隔离共同验证。

## Java包结构整理

implementationStatus: 已实现

微服务已消除com.ray与服务根包混放。业务代码统一为com.roamly.<service>，Application保留服务根包；按controller、service、repository、mapper、entity、dto、vo、config、security、client、event、job、transaction、storage等职责组织，测试与主要被测类的包对应。公共API保留现有领域分组，基础设施保留event/security/observability，Feign客户端按目标领域分组。Service实现放service.impl，内部Controller放controller.internal，不为未使用的职责创建空目录。

包重构只调整源码位置、包名、导入、必要可见性、扫描与配套工具引用；不修改公开HTTP、业务规则、依赖版本、数据库或已执行迁移。单体和历史机器证据保留原命名；ray.*配置键与RAY_*变量保留。历史源导入脚本在现有identity实现存在时拒绝运行，避免重建旧包；固定旧SHA的验收探针保留历史类名。

以下计数来自接入语音服务前的包结构重构。结构门禁为scripts/verify_java_layout.py，与verify_service_boundaries.py共同检查目录、扫描与数据边界。源码保持1070个主Java文件、389个测试Java文件，1332个路径完成迁移。18模块Maven test通过：1379项中1329通过、50项外部集成测试因环境条件跳过，零失败；Python 211项通过。1470个Java文件完成重构前后token对比，差异限定为命名空间、导入、必要可见性、扫描范围及测试源码路径。该次重构未重新部署 VM。后续语音服务联调见下文。

## HTTP 与权限

- 外部保持 `/api/v1/**`，精确方法路径路由与已审查导出别名不能用宽前缀替代。
- Long内部使用Long、HTTP输出字符串。金额为分、费率为基点，禁止浮点重算。
- 保留Sa-Token opaque Bearer，消费者、商户、管理员登录域隔离，不改为JWT。
- Gateway清理伪造内部头；服务自行检查当前账号、角色、资源归属及门店范围。
- 内部身份使用独立签名、公钥scope与重放保护；用户Token不是服务身份。
- 库存、资金、权限、履约依赖失败返回明确错误，不降级成功。
- 查询不隐式发券、过期、核销或退款，投影不覆盖历史快照。
- OpenAPI维护稳定operationId、真实状态码、Validation和Schema。Knife4j为唯一UI，生产入口关闭文档。

## 编码、配置与依赖

使用SLF4J占位符和既有场景标签，禁止日志输出密码、原始Token、密钥及完整身份证明。Service、Repository与公开方法保持职责和关键约束JavaDoc；简单DTO/VO优先record，持久化Entity按框架约束使用class。

Controller负责绑定、校验和协议，Service负责状态机与编排，Repository/Mapper只访问本域数据库。保持现有错误码，不将业务失败兜底成功。

公共配置放application.yml，Profile只保存差异。当前discovery Profile接入Nacos；不是每个模块都存在dev/prod配置。真实值由受限环境文件提供，配置键见[配置参考](docs/CONFIGURATION.md)。

版本由根POM及Boot/Cloud/Alibaba BOM管理。升级要检查依赖树和最小运行时；Knife4j使用纯UI，Jackson 3与组件所需Jackson 2可共存，不按名称相近盲目排除。

## 事务与事件

短数据库操作可以进入Seata；上传、第三方渠道、消息发送、导出与实时连接不能进入全局事务。每个业务动作有唯一编排服务，被调用服务只修改自有事实。

业务与Outbox同事务；明确全局提交才发布。UNKNOWN/NOT_FOUND/Finished不能自行解释为成功。CONFIRMED只证明Broker接受，不证明消费完成。

Inbox与效果同本地事务提交后ACK；重放沿用原eventId；投影按聚合版本和时间防旧覆盖。退款/结算租约由数据库时钟裁决，结果回写满足owner与lease围栏。

流程见[交易一致性](docs/solutions/TRANSACTION_CONSISTENCY.md)与[可靠消息](docs/solutions/RELIABLE_EVENTS.md)。

## 数据演进与初始化

只新增Flyway版本，不修改已执行迁移、不清库、不用repair掩盖漂移。各账号仅有自身库权限，无跨库物理外键。字典迁移与演示数据分开；不能把演示订单、退款或账本加入通用迁移。

## 验证要求

| 变更 | 最低验证 |
|---|---|
| 文档 | 链接、引用、代码块、事实与命令核对 |
| Java逻辑 | 对应模块测试与compile |
| Controller/DTO/权限 | 实际OpenAPI、唯一UI、认证与适用错误码 |
| 依赖 | dependency:tree、编译和运行时 |
| Flyway | 空库迁移、当前库校验、索引唯一约束和表归属 |
| 消息/事务/资金 | 成功、回滚、未知、重复乱序、并发与幂等 |
| 部署 | 渲染、健康、接口、镜像清单及兼容回滚 |

常规本地命令：

```powershell
mvn -B --no-transfer-progress test
.venv/Scripts/python.exe -m unittest discover -s scripts -p "test_*.py"
.venv/Scripts/python.exe scripts/verify_service_boundaries.py
.venv/Scripts/python.exe scripts/verify_java_layout.py
```

VM脚本可能修改夹具、任务、容器及证据，不能把所有verify命令当成只读检查。

## 文档与提交

README介绍项目；本契约维护开发规则；数据库文档描述当前结构；解决方案解释取舍；手册说明如何使用。变更同步对应入口，不追加日期流水或互相矛盾的阶段结论。

使用 `type(scope): 中文简述`，正文记录变化、文档、实际验证和限制。代码、工具、纯文档按逻辑拆分；用户修改未经审查不纳入提交。

## 当前边界

早期单 VM Mock 基线已验收 214 项公开操作。TLS、真实渠道、多节点HA和生产切换另建。新环境请使用 [首装指南](docs/FRESH_VM.md) 和受版本控制的部署清单。

## 用户端小程序与助手交互升级（已实现）

首页精选只读平台门店。保留旧版轮询，按客户端能力开放逐店事件流、断线续读、主动打断与跨设备历史。临时轮次使用 `contextVersion`，本人历史用 `revision` 校验并发更新。偏好和历史独立，回看记录不能执行交易。协议、迁移与回退见[助手指南](docs/VOICE_ASSISTANT.md)。

此处记录源码实现。联调记录单独维护，真实模型额度、真机交互和实际部署状态以对应环境的验证记录为准。

## 消费者 AI 语音助手（已实现）

roamly-voice 负责身份校验、首页精选、对话、事件流和语音处理，由 identity 持久化本人会话。trade 持有确认卡和操作确认接口，voice 仅能通过签名内部接口读取本人摘要、试算和撤回提议。网关在 206 项保留基线、17 项微信与存储操作和 14 项别名外提供 26 项助手 HTTP 操作、19 项 AI 管理操作、3 项告警操作和独立音频 WebSocket。

语音和文字共用 HTTP 轮次，WebSocket 只转写与合成。语音识别、合成沿用 DashScope SDK，文本推理使用配置允许的百炼 HTTPS 兼容入口。Java 限制工具、参数与候选引用。Redis 保存临时上下文，确认卡点击才允许建待支付订单或取消本人待支付订单。支付由原订单页处理。

旧版开发机已通过微信开发者工具验证文字找店、套餐查询、购买预览与撤回。未验证微服务实际提交、Seata 故障回滚或真机音频。参见[开发机验收](docs/DEV_VM_129.md)。 接口、开关、故障排查及验证边界见[助手联调指南](docs/VOICE_ASSISTANT.md)。

## 三城精品测试数据

商户服务 V6 仅写城市和区县。单体清单生成的独立样本库用作跨域验收输入。使用与单体相同的 DB_HOST、DB_PORT、DB_USERNAME、DB_PASSWORD 进程变量，在微服务仓库执行以下命令，$source 是单体 pilot.py 输出的纯样本库名。

```powershell
python scripts/curated_snapshot.py --source $source --batch curated57
```

脚本只创建 roamly_test_<批次>_<领域> 独立库。九个领域按归属加载，店铺和商品附近页投影在验收库单独构建。重复运行仅校验，发现差异即停止。若导入中断，请核对已创建的数据库，使用新批次演练。快照按版本读取 SQL，不写 Flyway 历史，禁止设置为运行中服务的数据源。开发服务上线还需通过 Flyway、对象存储与服务正式引导流程核验网关结果。

## 新微服务开发机

新机使用独立的运行库和对象存储。参见[部署与验收记录](docs/DEV_VM_129.md)，其中列出了网关入口、启停命令、语音跨服务调用配置、备份和磁盘扩容步骤。

## 个性化消费智能体（已实现）

主角色与轻量角色均使用 `deepseek-v4.1-flash-1214`，支持角色分工、事实查询、本人记忆、收藏、路线和天气。新客户端通过 `clientCapabilities` 协商异步进度，旧客户端沿用同步请求。一次对话最多 4 次前台模型请求、8 次工具调用。模型和高德默认无可用配额，共享快照不可用时仅允许基础查询。敏感操作需要可用的主角色、交易开关和本人点击。支付仍由订单页完成。

identity V4 管理记忆和收藏，V5 管理历史会话和消息，product V3 管理套餐事实，trade V8 为确认卡补充授权版本。内部调用分别校验记忆读写、历史读写及有效消费记录范围。先升级接收方并同步信任配置，再升级 voice 和 gateway。
本仓独立维护 `docs/voice-core.json` 2.2.2。修改 `agent`、`dialogue`、共同用例或提示词后双端复测并比对清单。运行配置、实测范围及回退步骤见[助手指南](docs/VOICE_ASSISTANT.md)。真实供应商、部署和真机验收需单独记录。

## 独立管理与智能助手发布

本环境验证管理员身份。切换前撤销当前登录并终止旧请求和 SSE，再用目标环境的账号登录。保留策略版本、草稿、差异预览、发布确认、热加载、回滚以及操作审计。启用平台环境变量 `ROAMLY_MONITOR_CLOUD=true` 后从 Docker 内网的 alertmanager:9093 拉取活动指纹。配置、告警和用量归 platform，语音通过已签名心跳上报。

每 30 秒采样 JVM 堆、磁盘和 Redis。`GET /v1/admin/ai/ops/alerts` 展示本环境告警，`POST /v1/admin/ai/ops/alerts/{id}/read` 标记本人已读，`POST /v1/admin/ai/ops/alerts/{id}/ack` 需要告警确认权限及原因。告警已恢复或已确认会返回冲突。健康检查不能替代实际业务连通性测试。

**文本推理与费用**　主、轻角色均使用百炼的 `deepseek-v4.1-flash-1214`。必须先在百炼核对这把 Key 所属账号的免费额度、有效期和用完即停。将 `ROAMLY_DEEPSEEK_FREE_ONLY` 设为精确模型名，`ROAMLY_DEEPSEEK_VERIFIED_UNTIL` 设为 UTC 截止时间。应用校验部署声明，无法读取百炼余额。模型资格过期、密钥缺失、供应商拒绝时回到基础查询并禁用交易。音频和地图仍有各自的资格与请求数限制。

**兼容与停用**　不改写历史快照。`quota.dailyLimit` 为 0 时关闭文本，-1 和原有效正数表示启用，`reserveTokens` 仅用于兼容。管理端只写 0 或 -1。文本停用无需文本凭据，仍启用的音频要独立检查。发布、回滚要求有相应权限的平台管理员核对差异并二次确认。

**用量口径**　`GET /v1/admin/ai/usage` 返回本环境累计和北京时间今日统计。每次外发调用一条，实际 Token 缺失存 NULL，失败与取消单列。旧预留记录不导入。进程内队列最多 4096 条，经策略心跳每批最多 16 条，平台用环境和调用 ID 去重，成功确认后移出队列。统计故障不阻止推理。异常退出可能丢失未同步的记录，统计不能用来对账。`complete` 反映当前实例上报及已入库记录的完整程度。


### 管理端环境隔离与授权（2026-12-28）

已实现。管理员在目标环境独立登录。旧换票接口与告警渠道管理权限已废弃。监控读取、诊断和站内告警确认分别授权，确认时记录操作原因。


## 微信一次性订阅

参见 [接口、密钥分配和诊断](docs/WECHAT_SUBSCRIPTIONS.md)。新增 7 个公开操作，归属 identity。业务查询限定在 trade、finance、support 的验签端点。运行 GatewayRoutingTest、SubscriptionTopicTest 和 scripts 下的 test_verify_public_api_inventory、test_verify_parity_final。真实投递验收还需要本人在微信内同意指定主题，并触发相应业务事件。

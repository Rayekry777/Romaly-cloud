# XXL-JOB调度基础对齐

updatedAt: 2026-11-17
status: 本期单VM测试版的Admin、20个业务任务、调度互斥与OpenTelemetry终验均已实现

2026-11-17统一终验以源码20个`@XxlJob`处理器和运行库20个已启用任务进行集合对齐；19个处理器文件全部使用`XxlJobTrace`，每项运行定义均为首节点、串行有界执行并具有成功记录。6个业务本地`@Scheduled`仅在`ray.job.enabled=false`时存在，开启XXL后不重复执行；唯一额外`@Scheduled`是无业务持久化的SSE心跳。24个容器运行、0不健康且仅Gateway发布18080，证据见`docs/verification/observability-final.json`。外部通知、TLS和多节点调度高可用不属于本期阻塞范围；下方早期“阶段20开发中”描述只保留历史过程意义。

2026-11-16调度终审新增`productGlobalOutcomeRecovery`处理器并完成VM验收：开启Seata但未开启XXL-JOB时保留兼容`@Scheduled`，开启XXL-JOB后本地Bean不再创建，改由同一Product执行器按5秒CRON、首节点、串行、60秒超时和两次失败重试唤醒。恢复算法、1秒最小年龄、20条上限和只信任TC明确终态的规则不变；HELD保留原Outbox并使任务失败。`4a53604`完成19组检查、旧镜像失败和当前恢复，证据见`docs/verification/product-audit-job.json`，本子项标记“已实现”。

## 版本与运行边界

- 使用XXL-JOB 3.4.2，版本依据为官方GitHub发布记录；仓库固定官方Admin镜像摘要和官方数据库脚本SHA-256。
- Admin从官方镜像提取应用，在已验证的Java 21运行时中启动。容器使用非root用户、只读根文件系统和有限`/tmp`，不映射主机端口。
- 调度中心只通过`roamly-cloud_default`访问独立`roamly_xxl_job`系统库和执行器端口。Gateway不转发Admin或执行器路径。
- 调度中心数据库账号只拥有系统库权限。系统库不属于51张业务表，也不建立跨业务库关系。

## 凭据与配置

部署脚本首次运行时分别生成数据库密码、执行器共享令牌和Admin登录密码，真实值只写VM权限0600文件及本地忽略的`.runtime`恢复文件。Admin只获得系统库密码和共享令牌；platform只获得共享令牌、内网Admin地址和自身执行器地址。证据、日志、镜像和仓库不保存真实值。

## 首个任务

系统库预置`roamly-platform`执行器组和`platformMediaCleanup` Bean任务；执行器注册并完成故障验收后已启用整点调度。任务采用首节点路由、串行阻塞、300秒超时和两次失败重试；处理器自身每轮对两类媒体各有限处理100条。

## 当前验收边界

提交`32e6e2b`已在VM按固定摘要构建并运行Admin。官方系统库8张表、Java 21、非root、只读根文件系统、0600凭据、无主机端口和容器重建持久化均已验证，仍只有Gateway公开18080。platform镜像`02ac3d9`已注册内网执行器并运行V4；14项任务检查覆盖成功、存储中断失败、重试标记保留、恢复补偿、重复触发空批次、实际S3对象终态和调度持续启用。该段记录首个任务落地历史；当前全部20个任务与统一观测状态以上方2026-11-17终验为准。证据见`docs/verification/xxl-job-deployment.json`、`platform-media-cleanup.json`与`observability-final.json`。

identity第二个执行器固定内网地址`http://identity:9998`，使用独立0600执行器环境文件和同一Admin访问令牌。`identityAuditDelivery`按5秒CRON、首节点、串行、60秒超时和两次失败重试运行，单轮最多投递20条；启用后关闭原本地轮询。VM的13项检查已证明任务停用时旧轮询不领取、启用后正常确认、Broker中断失败与原事件保留、恢复后同eventId确认、日志凭据隔离和仅Gateway公开。本任务标记“已实现”，证据见`docs/verification/identity-xxl-job.json`。

merchant第三个执行器固定内网地址`http://merchant:9997`，任务名`merchantRealtimeDelivery`，采用5秒CRON、首节点、串行、60秒超时和两次失败重试，单轮最多领取20条`MERCHANT_REVIEWED`。启用执行器时旧本地轮询不创建；发布器保持原Outbox租约、eventId、Topic、ACL和5秒失败重试。镜像`dc3f0b0`已注册执行器，15项VM检查覆盖停用门控、正常确认、platform Inbox单次消费、Broker中断失败、原事件保留和恢复后继续确认、日志凭据隔离及仅Gateway公开。本任务标记“已实现”，证据见`docs/verification/merchant-xxl-job.json`。

同一merchant执行器增加`merchantReviewMediaRecovery`，按30秒CRON、首节点、串行、60秒超时和两次失败重试运行，单轮最多恢复20个超过30秒的最新点评媒体变更。任务只根据merchant已提交Outbox和platform权威状态向前确认，不回滚或重写点评事实。源码与9项定向测试通过；镜像`90e1330`的15项VM检查验证任务停用不推进、启用后确认原事件、platform中断时任务失败且无成功回执、恢复后同一事件收敛，以及媒体终态、容器、凭据日志和端口隔离。本任务标记“已实现”，证据见`docs/verification/merchant-review-media-xxl-job.json`。

merchant新增`merchantApplicationSubmissionRecovery`，按错开点评任务的30秒CRON、首节点、串行、60秒超时和两次失败重试运行，单轮最多处理20个入驻提交意图。任务只会提交仍处于原版本`DRAFT`且账号仍为`NOT_APPLIED`的申请；草稿、账号或媒体集合变化时取消旧意图，platform不可用时保留重试。镜像`40ee4d0`的14项VM检查验证远端先成功窗口、原意图单一回执、公开幂等重放、platform停机失败关闭及恢复后续办；本任务标记“已实现”，证据见`docs/verification/merchant-application-recovery-xxl-job.json`。

同一merchant执行器新增`merchantDiscoveryDelivery`，CRON固定`0/5 * * * * ? *`，首节点、串行、60秒超时和两次失败重试。任务只领取`producer_service=roamly-merchant`且`event_type=ShopDiscoveryChanged`的专属Outbox，不与实时通知或点评媒体恢复混领；发布账号只允许向`roamly-domain-event`写入。`08ba94b`的VM门禁验证任务注册并保持启用、正常事件确认、Discovery停机积压追平、Broker停机时同eventId保留且attempts增长/租约释放、恢复后确认，以及只读根、唯一Gateway端口和旧版本回退/当前恢复。本任务标记“已实现”，证据见`docs/verification/discovery-shop-events.json`。

Discovery独立执行器与`discoveryProjectionBootstrap`已实现并通过VM：内网地址`http://discovery:9992`，每日`03:30`运行，首节点、串行、900秒超时和一次失败重试。两个接收端分别信任独立Ed25519公钥和精确`merchant.discovery.reference-read`、`product.discovery.snapshot-read`范围，Discovery仅持有对应私钥。当前`e70259d`真实完成52页门店与2页商品校准、Product中断失败关闭、原runId续跑、JVM DNS恢复窗口、并发投影保护、旧源清理、旧Discovery回滚和当前恢复；验收工具经认证内网管理接口手动触发且固定空地址覆盖，正式任务仍保持启用并由CRON计算下次时间。本任务标记“已实现”，证据见`docs/verification/discovery-bootstrap.json`。

## OpenTelemetry任务Trace（已实现）

identity、platform和merchant的五个现有处理器已统一接入`XxlJobTrace`。每次执行创建独立根Span，名称固定为`execute <handler>`，仅附带调度系统和处理器名两个低基数字段；任务报告保留待重试、媒体删除失败或抛出异常时标记错误。XXL-JOB Admin不传递W3C上下文，因此不把该Span描述为Admin请求的子Span。

VM运行`286c8b1`的三个服务，五个处理器的成功根Span均已从Tempo查询；SeaweedFS中断期间`platformMediaCleanup`同时产生错误状态，恢复后的任务成功且媒体事实与对象状态收敛。Trace无受限属性、测试对象名或凭据，Prometheus六目标、运行错误和唯一Gateway 18080端口门禁通过。证据见`docs/verification/xxl-job-tracing.json`。

## finance T+1结算任务（已实现）

finance执行器新增`financeSettlementGeneration`，CRON固定`0 0 2 * * ? *`，首节点路由、串行阻塞、300秒超时和一次调度重试。默认参数为空时使用`Asia/Shanghai`当前日期；受控验收可传ISO日期重放指定结算日，但门店/日期及账本唯一约束阻止重复建批和重复出款。任务单轮最多生成100个门店并扫描100个可运行/过期租约尝试。VM已验证Admin任务ID、固定CRON与串行策略、指定日期真实执行日志、重复触发、过期租约恢复以及Broker故障期间Outbox任务失败/恢复；任务最终保持启用且参数清空。证据见`docs/verification/finance-settlement-generation.json`。

## support审计Outbox任务（已实现）

既有support执行器增加`supportAuditDelivery`，CRON固定`0/5 * * * * ? *`，首节点路由、串行阻塞、60秒超时和两次失败重试。单轮最多投递20条，遇到首条保留事件即停止并报告失败；启用执行器时关闭旧本地轮询。本地190项聚合测试通过；VM已验证真实注册、停用门控、platform中断失败、原事件保留、恢复后同eventId确认、旧镜像处理器缺失失败与当前恢复。证据见`docs/verification/support-audit-job.json`。

## product审计Outbox任务（已实现）

product新增固定内网地址`http://product:9993`的执行器和`productAuditDelivery`，CRON为`0/5 * * * * ? *`，首节点、串行、60秒超时及两次重试。单轮最多投递20条，保留事件不阻断同批其他事件但会使本次任务失败；启用时关闭旧本地轮询。本地194项聚合测试通过；VM已验证注册、停用门控、成功与Broker中断失败日志、原事件恢复、platform Inbox去重、旧镜像失败与当前恢复。证据见`docs/verification/product-audit-job.json`。

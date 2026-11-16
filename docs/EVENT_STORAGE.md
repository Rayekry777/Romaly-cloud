# 事件与命令持久化子项

阶段6开发中。`roamly-api` 只存放不可变事件信封；`roamly-infrastructure` 提供每个服务本地使用的Jdbc组件和 RocketMQ 传输适配器，不含业务Entity或跨服务Mapper。

## 已实现并在真实InnoDB验证

- Outbox必须加入相同DataSource的业务事务；业务回滚时事件一并消失。全局XID非空时初始结果为UNKNOWN，不能领取发送。
- 只有可信事务适配器提供明确提交或回滚证据才解除UNKNOWN；UNKNOWN、超时、查无记录都不能当成功。回滚事件变CANCELLED。
- 发布领取使用短事务行锁与SKIP LOCKED。领取后为SENT，Broker调用应在事务外；确认后为CONFIRMED。发送后进程崩溃允许同eventId再次投递。
- 发布租约包含随机令牌和到期时间。过期持有者无法确认或延后新租约；重试保留eventId。CONFIRMED仅表示Broker已接受，不表示消费者已处理。
- Inbox自主管理本地事务，拒绝加入外层事务，保证方法成功返回后才能ACK。去重记录和消费副作用一起提交或回滚。
- 命令按调用方、类型、幂等键保存请求指纹和结果。并发同键返回同结果，不同指纹抛明确冲突，由领域层映射原业务错误码。
- 真实并发测试发现“重复INSERT取得共享锁后升级FOR UPDATE”会死锁，改用无副作用upsert直接取得排他锁；6个并发命令只执行一次。

## 已执行的验证

9个独立服务库已执行V2，各增undo_log、event_outbox、event_consumption、command_deduplication，共36张技术表；原51张业务表字段与索引保持一致。5项真实MySQL测试覆盖本地回滚、UNKNOWN保持、明确回滚、租约过期、消费回滚、6路重复消费、6路同键命令与指纹冲突。

## 尚未接通

Seata结果查询协调器已完成实现、单元测试、VM真实状态查询和真实MySQL Outbox联调；证据拆分为`seata-transactions.json`与`event-storage.json`，避免探针重跑覆盖独立数据库联调。trade正式下单的`OrderCreated`与`OrderCloseScheduled`随订单写入并以同一XID保持`UNKNOWN`，全局切面明确成功后才一起解析为`COMMITTED`；两类事件的真实提交与回滚均已验收，周期UNKNOWN恢复任务仍未完成。过期扫描与延迟消费者都追加受XID约束的`OrderClosed`聚合版本1事实；两条链路均已在VM验证只有trade关单和product返库全局提交后才解析为`COMMITTED`。死信人工重放已覆盖identity管理员审计这一种事件；其他事件的重放、各业务投影版本条件和完整链路追踪仍未实现。`RocketMqEventTransport`（5.3.1）与`OutboxDispatcher`已由identity管理员审计、merchant审核/治理实时事件和trade延迟关单实际使用，platform审计Inbox和实时刷新Inbox均已真实运行。

### 2026-11-05 product → discovery 商品投影事件（开发中）

`ProductDiscoveryChanged`保存完整商品展示快照。普通商品写与product Outbox在同一本地事务提交；库存预占、返还和销量确认属于Seata分支，事件携带XID并保持`UNKNOWN`。trade全局切面成功返回后使用签名、幂等且拒绝继续携带XID的内部命令确认product同XID事件；回调丢失时product有限查询TC，只接受明确`Committed/Rollbacked/TimeoutRollbacked`，`Finished`、未知和查询失败均继续保持，不能猜测提交。审计与发现事件公平交替领取，避免任一队列持续积压导致另一类饥饿。

trade V6为上述明确提交命令增加本服务持久投递状态`product_global_commit_delivery`。下单预占、关单返库和支付确认销量在写对应trade Outbox的同一Seata分支事务内登记PENDING回调；全局回滚时该行一起回滚，全局提交后才对投递Worker可见。正常返回后仍先按原XID把Outbox解析为`COMMITTED`再同步发送，失败由`tradeProductGlobalCommitDelivery`按数据库时钟租约重试。任务只从trade自身已明确`COMMITTED`的`OrderCreated/OrderClosed/PaymentSucceeded`补齐兼容数据，不查询或写Seata系统库，也不把`Finished`解释成成功。`cc19926`已完成V5→V6、空库V1→V6、双执行者竞争、Product停机后单次失败、恢复后同XID确认、积压收敛、跨版本应用回退及5秒XXL任务真实trigger/handle 200；待投递数最终为0。本能力标记“已实现”，证据见`docs/verification/trade-global-commit.json`。

discovery专属消费者默认关闭，启用时必须提供有效NameServer、ACL凭据、消费组和物理Topic。消费者只接受product的`VoucherProduct/ProductDiscoveryChanged`，在本库事务内先写`event_consumption`再按`aggregateVersion + occurredAt`更新V3商品投影；相同eventId直接确认，旧版本不能覆盖新状态。商品与门店消费者共用固定死信发布器：单消息达到五次重试上限后，保留原body/eventId/路由及脱敏失败类型发布到`roamly-dead-letter`，只有`SEND_OK`后才确认原消息，否则返回重试。`5d15bca`已完成真实死信Pub-only ACL、Broker中断和应用跨版本恢复；本次进一步用129字符门店名的合法信封验证五次重试后只产生一条固定死信且无Inbox/投影效果。受限工具在校验唯一key、原路由、consumer和完整信封后以原body/eventId投回domain-event，合法夹具连续重放两次仍保持一条Inbox和一次投影效果。工具无业务数据库凭据，投影夹具精确清理，Inbox防重事实和Broker消息保留。该死信/重放子能力标记“已实现”；discovery公开接口仍因其他阶段13范围保持“开发中”。

### 2026-10-23 trade订单延迟事件（已实现）

`OrderCloseScheduled`复用trade既有`event_outbox`，逻辑Topic固定为`roamly.order-delay`、物理Topic固定为`roamly-order-delay`。发布器只领取producer=`roamly-trade`且eventType匹配的已提交行，并以载荷中的绝对截止时间调用RocketMQ延迟发送；Broker确认前不把Outbox标为`CONFIRMED`。消费者使用固定名称写既有`event_consumption`，去重插入、订单状态推进、product返库和`OrderClosed`处在同一业务调用中，回滚时不得留下成功Inbox。没有新增表、列或Flyway。

VM已验证Delay Topic类型、生产/消费ACL、真实短时延迟夹具、Broker中断后的原eventId恢复、product中断时Inbox回滚以及XXL-JOB唤醒；Inbox、订单、`OrderClosed`、库存和命令回执均只提交一次，夹具已清零。消费者当前依赖RocketMQ原生重试与原30秒扫描兜底；统一写入`roamly.dead-letter`和受限人工重放尚未实现。证据见`docs/verification/trade-order-delay.json`。

### 2026-10-15 platform实时刷新消费（已实现）

platform新增独立`roamly-platform-realtime`消费身份，从`roamly-realtime-event`读取统一`DomainEvent`。消费者校验事件类型与固定生产服务映射，复用既有`event_consumption`提交去重记录，再通过签名Redis频道向所有存活platform实例分发，由各实例向符合权限的管理员SSE发送刷新提示。失败最多重试3次，只有固定死信Topic确认后才ACK毒消息。VM已验证真实消息送达、字段与大整数ID、Inbox提交、跨实例分发和重复去重，证据见`platform-realtime.json`、`merchant-realtime.json`和`platform-realtime-fanout.json`。该链路不写业务事实，不能代替资源回查。merchant审核/治理Outbox生产已接通；其他业务域Outbox生产尚未实现。

业务服务必须只使用自身的DataSource。`append`的globalXid由可靠事务适配器提供，不能由外部请求直接指定。调用方身份必须先经过内部身份验证，不能从外部任意请求头直接填入命令去重键。

UNKNOWN批量恢复基础组件已实现：按事务年龄有限读取不同XID，不持有业务锁；重复扫描依赖结果条件更新防止覆盖。真实InnoDB的28项基础设施测试验证同XID多事件一起解析、回滚取消、进行中保持和重复解析隔离，证据见`event-storage.json`。组件本身不启线程，后续由各使用Seata的服务通过XXL-JOB或受控任务触发；业务服务不得提前宣称自动恢复已上线。


2026-09-26：Broker内网部署及隔离测试Topic的真实发送、查询、重建后持久化已通过。随后identity管理员审计切换到条件RocketMQ生产端；HTTP只保留兼容回退，未与RocketMQ双通道领取。该次验收尚未覆盖消费者；platform消费与重复投递已在2026-10-14后续验收，乱序投影、延迟和死信仍未完成。


2026-09-26 ACL与适配器子项：RocketMqEventTransport已使用五个逻辑Topic的固定物理白名单，6项单元测试和真实ACL探针通过。真实探针只发布/消费InfrastructureVerification事件，不领取历史业务Outbox；业务生产端、Inbox去重、投影版本、延迟/死信仍未接通。


identity生产发布已实现：RocketMqEventTransport已接入IdentityAuditPublisher条件分支，仍保留原eventId、逻辑Topic和租约确认语义。未启用配置时继续HTTP；启用后不同时领取双通道。VM已用真实管理员登录验证Broker查询、停止期间待重试和恢复后确认；platform消费与Inbox去重已在后续子项实现。

identity注册事实投递已完成本地与VM验收：RocketMQ模式下发布器以线程安全轮转起点精确领取`AdminAuditRecorded`、`AdminSessionInvalidated`和`UserRegistered`，每类内部继续按Outbox创建时间FIFO，任一持续流量不会饿死其他类型；事件发送到同一`roamly.domain-event`逻辑Topic，Broker接受后才确认原Outbox。HTTP兼容模式仍只领取审计事件，不会把注册载荷发往审计HTTP端点。注册事件继续保留原eventId、字符串userId和本地事务边界；共享platform审计消费者对白名单外Tag成功空操作，不把注册事件误写为审计事实。9项发布器测试以及两次真实注册、Broker故障期间保留、恢复后同eventId确认、平台零误写和夹具清理均已通过，证据见`docs/verification/identity-registration-event.json`。

identity生产唤醒已迁入XXL-JOB：`identityAuditDelivery`每5秒串行调用有限批量服务，最多领取20条审计或会话失效事件。启用执行器时原本地`@Scheduled`不创建；VM在任务停用状态生成事件后等待4秒，行仍为`PENDING/attempts=0`且无任务日志，随后启用任务才完成确认。Broker中断时任务失败且Outbox保留原eventId，恢复后同一行继续尝试并确认。该调度不改变Outbox状态机、ACL、Topic或业务事务边界。


### 2026-09-26 identity Outbox → RocketMQ 生产端验收

identity 已在 VM 启用 RocketMQ 生产模式。真实审计事件由既有本地 Outbox 领取，映射逻辑 Topic `roamly.domain-event` 到物理 `roamly-domain-event`，使用受限发送账号并以 eventId 作为消息 Key；Broker 接受后才将 Outbox 置为 `CONFIRMED`。NameServer/Broker 停止时事件保持未确认并增加 attempts，恢复后重连并确认。

该证据当时只完成生产端可靠发布；后续platform RocketMQ消费者、Inbox去重和审计事实落库已在`988e2cc`子项实现并验收。延迟Topic、死信重放和投影版本控制仍未实现。

### 2026-10-14 identity Outbox → RocketMQ → platform Inbox 验收

platform专用消费组已显式注册，使用最小ACL读取`roamly-domain-event`。消费者先按Tag过滤共享Topic，再校验identity审计信封；Inbox记录与审计事实在platform本地事务提交后才ACK。真实管理员登录首次消费各产生一条记录；将同一测试Outbox事件重新置为待投递后，Broker再次接受同一eventId，identity attempts从1增至2，platform两张表仍各一条。

证据见`docs/verification/platform-rocketmq.json`。该结果只覆盖管理员认证审计，不代表通用消费者、乱序版本投影、死信重放或Seata已完成。

### 2026-10-14 platform 审计死信验收

目标审计消息处理失败前三次返回重试；达到上限后将原body和event key发布到固定`roamly-dead-letter`，附带原Topic/Tag、消费者和脱敏异常类型。死信Broker确认失败时不ACK原消息。VM毒消息最终在死信Topic仅查询到一条，platform Inbox没有成功记录；正常事件与重复投递去重随后再次通过。人工重放和死信运维告警仍未实现。

受限人工重放已在后续子项实现：工具只读死信和自身Group、只写domain-event，重放前校验唯一key、路由与信封，保持原body/eventId。VM连续重放同一事件两次，Broker可查询两条相同key消息，platform Inbox与审计事实仍各一条。审批、告警、保留策略和其他事件类型仍待实现。

## 2026-10-15 merchant实时事件生产（已实现）

`roamly-merchant`在申请审核和门店治理的本地事务中追加`MERCHANT_REVIEWED`。事件统一写逻辑Topic `roamly.realtime-event`，传输层映射为`roamly-realtime-event`；专用账号`roamly-merchant-realtime`只有该Topic的Pub权限。投递调度在事务外领取`producer_service=roamly-merchant`且`event_type=MERCHANT_REVIEWED`的已提交行，Broker `SEND_OK`后才确认，失败保留同一eventId并延迟5秒。

申请事件使用`MerchantApplication`聚合及申请ID；批准携带字符串shopId，驳回携带null。门店治理使用`Shop`聚合，resourceId与shopId均为字符串门店ID。事件只用于提示管理端回查权威接口，不覆盖申请、门店或账号状态。VM的14项检查已覆盖真实审核和治理命令、业务幂等重放、Broker中断时业务提交与Outbox保留、恢复后的同事件确认、platform Inbox单次消费和管理SSE送达；独立账号的跨Topic、消费与管理权限均被拒绝。merchant现已由`merchantRealtimeDelivery`有限批次任务唤醒；启用XXL-JOB时旧一秒轮询不会创建，空队列、确认和保留待重试结果可由调度中心区分。新增15项VM检查证明任务停用时事件保持`PENDING/attempts=0`、启用后确认并只消费一次、Broker中断时任务失败且保留原eventId、恢复后同一行继续尝试并可在Broker查询。跨实例SSE扇出已由后续子项实现；其他业务生产者和基于聚合版本的实时提示防旧仍未实现。

点评媒体恢复任务只扫描`ShopReviewChanged`的最新已提交事件，要求事件超过30秒且不存在匹配eventId、operationId的`ReviewMediaCommit`成功回执。platform状态为`PREPARED`时复用原`review-commit-{eventId}`幂等键推进，为`COMMITTED`时只补本地回执；快照ID、操作ID、媒体顺序或状态不匹配时保留待重试并让任务失败。15项VM检查已覆盖停用门控、自动确认、单一回执、platform中断保留、恢复后同事件续办、旧媒体删除、新媒体绑定、公开查询、容器健康、日志和端口隔离；本能力标记“已实现”。证据见`docs/verification/merchant-review-media-xxl-job.json`。

入驻提交在调用platform绑定前，以独立短事务保存`MerchantApplicationSubmissionRequested`。载荷只含申请、账号、草稿版本、外部幂等键、请求指纹和必要媒体ID；正常提交把merchant状态推进与`ApplicationSubmissionRecovery`回执放在同一事务。后台任务只读取最新已提交且无回执的意图，锁定merchant申请和账号后核对草稿未变化，再复用原公开提交派生的稳定platform幂等键向前完成。14项VM检查已覆盖platform先绑定、本地仍为草稿、原意图自动完成、公开幂等重放、platform中断保留及恢复后同意图续办；本能力标记“已实现”。证据见`docs/verification/merchant-application-recovery-xxl-job.json`。

## 2026-10-15 identity管理员会话失效事件（已实现于本实例）

`AdminSessionInvalidated`使用逻辑Topic `roamly.domain-event`和生产服务`roamly-identity`，载荷仅含字符串adminId及`LOGOUT`、`PASSWORD_CHANGED`、`ROLE_CHANGED`、`ACCOUNT_DISABLED`或`PASSWORD_RESET`固定原因。事务型治理先在同一identity事务追加事件再注销目标Token；普通注销已先完成Token注销，独立事件短事务失败不反转原注销结果。原identity RocketMQ发布器在审计队列为空时领取该事件，继续使用相同Broker确认、租约与重试语义；HTTP审计兼容路径不领取该事件。

platform审计消费组校验Tag、生产服务、聚合ID与载荷后，先提交既有Inbox，再触发会话失效。无论Inbox首次消费或报告重复，均再次执行幂等扇出，防止Inbox提交后进程退出导致副作用遗漏。VM的14项本实例检查已覆盖真实注销、仅显示名更新、角色变化、停用、相同eventId重复投递及Broker中断恢复；业务提交、原事件重试、Inbox单条记录和恢复后断连均通过。密码修改和重置由本地事务测试覆盖。跨实例断连由下述签名Redis扇出实现；HTTP审计兼容路径不领取该事件。

## 2026-10-15 管理员会话跨实例Redis扇出（已实现）

RocketMQ继续使用原集群消费和Inbox语义。消费实例在Inbox提交后向Redis内部频道发布最小失效通知，所有platform实例使用独立HMAC验签后各自执行幂等断连；零订阅者或发布失败抛出异常，让原MQ消息重试。重复MQ消息不新增Inbox记录，但仍重发Redis通知，覆盖提交后崩溃窗口。HMAC密钥由部署脚本一次性生成、0600保存且不复用其他服务凭据。该频道不保存业务事实、不接受外部输入，也不用于审计落库。双实例VM的14项检查验证两个订阅者、伪造签名拒绝、真实注销双连接关闭、单Inbox记录、日志与端口隔离；Redis整体停机未直接注入，零订阅者失败由单元测试覆盖。业务刷新跨实例分发由下述独立频道实现。

## 2026-10-15 业务刷新跨实例Redis扇出（已实现）

实时消费者先以原`roamly-platform-realtime`名称提交共享Inbox，再通过`roamly:platform:realtime-refresh`发布带HMAC的原刷新字段。所有platform实例验签、重建权限映射并在本实例按eventId保留10分钟去重，随后向匹配权限的SSE连接投递。重复MQ消息不新增Inbox，但会再次发布以覆盖提交后崩溃窗口；同一存活实例的重复通知由本地窗口吸收。代码和15项定向测试、完整模块回归、聚合打包及双实例VM的14项检查均通过。真实检查覆盖伪造签名、两个合格连接精确字段、无权限角色隔离、共享Inbox单行、重复MQ消息双边不重复、日志与端口隔离；临时副本已移除。Redis整体停机未直接注入，零订阅者与发布失败由单元测试覆盖。

## 2026-10-19 identity审计消息Trace上下文（已实现）

W3C traceparent由共享传输层写入RocketMQ用户属性，不加入或改写DomainEvent业务信封。Broker重试和同eventId重复投递继续使用原消息与Inbox语义；platform每次处理创建消费Span，但业务事实仍只由event_consumption和operation_audit_log决定。当前仅identity审计发布器使用应用OpenTelemetry实例，merchant兼容发布器及其他业务消息仍为无追踪构造。异步派发没有保存原HTTP父Span，因此不承诺HTTP跨Outbox连续；VM已验证生产到消费父子关系。


9a246c9的真实消息验收确认W3C用户属性可穿过RocketMQ 5.3.1，并保持原Outbox确认、Inbox事务和审计事实。首次运行发现消费者把分组名作为审计调用方，修正为已校验的roamly-identity生产者；故障窗口8条消息通过受限工具保留eventId重放恢复，后续强制重复投递仍只有一条Inbox和事实。Trace只证明异步生产到消费父子关系，不改变DomainEvent.traceId语义。

## 2026-10-22 product商品审计生产（已实现）

product创建空草稿时，在同一本地事务追加`OperationAuditRecorded`到逻辑Topic `roamly.domain-event`。事件固定生产者为`roamly-product`、聚合为`VoucherProduct`，载荷只允许`MERCHANT_VOUCHER_DRAFT_CREATED / VOUCHER_PRODUCT / MERCHANT`。事务外发布器按生产者和事件类型领取，Broker失败保留原eventId并延迟重试。platform共享审计消费组按事件类型校验固定生产者，并继续用既有Inbox与审计事实同事务去重。

源码与单元测试已通过；专用RocketMQ最小权限账号、真实Broker故障恢复、platform落库和相同eventId重复投递均已在VM验收。Broker中断时创建仍返回201，商品与Outbox保留，恢复后原事件确认且只产生一条Inbox和审计事实。本链路标记“已实现”。当前使用1秒有限兼容轮询，迁入XXL-JOB归阶段20后续子项；断电、多Broker故障转移和TLS未在本子项验证。

## 2026-10-25 trade支付成功事件（已实现）

支付成功的trade本地分支与订单`PAID`和用户券同时追加三条Outbox：`PaymentSucceeded`与`VoucherIssued`写逻辑Topic `roamly.domain-event`，`PAYMENT_UPDATED`写`roamly.realtime-event`。三者使用订单聚合ID、版本1、原请求Trace和当前Seata XID；载荷只含字符串业务ID、数量、金额、状态和支付时间，不含券码、签名、Token或服务密钥。事件在全局结果明确前保持PENDING/UNKNOWN，trade切面正常返回后调用统一XID提交解析；该解析失败不反转已成功支付，由现有Outbox结果恢复机制补偿。

VM已验证三库成功提交时三条Outbox全部解析为可发布状态，末端trade分支失败时Outbox、支付、券、销量和账本随全局事务一起回滚，同键与跨键重放均不新增事件。支付与延迟关单双向竞态进一步证明：支付获胜时`OrderCloseScheduled`只形成单条Inbox且不追加`OrderClosed`，关单获胜时只追加单条`OrderClosed`且不生成支付三事件；product恢复/销量命令也各自只出现允许的一种。证据见`docs/verification/trade-payment.json`和`docs/verification/trade-payment-race.json`。支付事件消费者与实时刷新最终送达仍属于后续业务生产/阶段20范围，不影响阶段15权威事实完成状态。

## 2026-10-25 trade核销事件（已实现生产事实）

每次确认核销由trade本地分支与券状态和`voucher_redemption`快照同时追加`VoucherRedeemed`领域事件及实时刷新事件。聚合为用户券，`aggregateVersion`使用本券本次核销序号，次卡依次为1、2、3，旧事件不能覆盖后续状态；载荷不包含完整券码、预览令牌、Token或服务密钥。Outbox带当前Seata XID，在全局结果明确前不允许发布。

VM已验证单次券与三次券分别形成版本单调的Outbox；注入末端trade分支失败时，核销、券递减、finance账本和Outbox一起回滚，使用原预览恢复后只形成成功事实。夹具清理后四库无测试业务行，证据见`docs/verification/trade-redemption-confirmation.json`。本节只证明生产事实和全局提交边界，`VoucherRedeemed`业务消费者、固定死信重放、多实例竞争、强杀和断电仍未验证。

撤销新增`VoucherRedemptionReversed`领域事件和`REDEMPTION_REVERSED`实时事件，仍与trade券恢复及核销状态处于同一Seata本地分支。领域聚合继续使用`UserVoucher`，版本由永久`voucher_redemption`事实数加已撤销次数推导并在券行锁内读取，不依赖可能被清理的Outbox；因此“核销1→撤销2→重核销3”保持单调。载荷只含核销、券、订单、门店ID、剩余次数和状态，不含完整券码、撤销凭据、Token或密钥。VM已验证次卡核销后撤销产生版本3、公开重放不新增Outbox、末端trade失败时Outbox与双库事实整体回滚，证据见`docs/verification/trade-redemption-reversal.json`；业务消费者最终送达仍属于后续业务生产范围。

## 阶段17退款申请Outbox（已实现事实写入）

finance退款申请在自身本地分支同步追加`RefundStatusChanged`到`roamly.domain-event`、`RefundExecutionRequested`到`roamly.refund-execution`、`REFUND_UPDATED`到`roamly.realtime-event`。三条事件共享同一退款聚合版本1和当前XID，但使用各自eventId；载荷只含退款、订单、用户、门店ID及金额/状态，不含Token、内部签名或完整业务实体。XID在全局事务返回成功前保持`UNKNOWN`，失败或未知不得发布。

VM已确认三类Outbox与退款事实同一finance分支写入，真实全局提交后均为`COMMITTED/PENDING`，末端finance插入故障时trade预占与finance事实整体回滚，原幂等键可恢复；事件不在事务提交前发布。申请事实证据见`docs/verification/finance-refund-request.json`，后续RocketMQ发布、退款消费、Inbox去重、Worker租约和结果恢复证据见`docs/verification/finance-refund-execution.json`；写入唤醒事件与渠道成功仍是两个独立事实。

人工审核在退款聚合原版本上加一：审批追加`RefundStatusChanged`、`RefundExecutionRequested`和`REFUND_UPDATED`，驳回只追加状态与实时刷新，不错误唤醒渠道Worker。事件与finance审核事实、执行尝试以及trade订单/券状态共享XID；全局结果明确前继续保持UNKNOWN。VM已核对审批三条、驳回两条Outbox均为版本4与`COMMITTED`，末端失败时业务和事件整体回滚；证据见`docs/verification/finance-admin-refund-decision.json`。Broker发布、退款执行消费、Worker租约和渠道结果也已由后续VM门禁验证，但审批本身仍不等于实际渠道退款成功。

## 2026-10-27 finance退款执行唤醒（已实现）

finance Outbox发布器只领取本服务的`RefundStatusChanged`、`RefundExecutionRequested`和`REFUND_UPDATED`；Broker确认前不确认Outbox，发送失败保留原eventId并延后5秒。退款消费者只接受`roamly-finance`生产的`RefundExecutionRequested/VoucherRefund`完整信封，先在finance本地Inbox提交去重，再始终唤醒数据库租约；重复消息也会重新唤醒，以恢复Inbox提交后进程崩溃但尚未领取任务的窗口。

RocketMQ不承担退款执行权，最终仲裁始终是`voucher_refund_attempt`条件租约。连续消费失败三次后，原消息正文与事件Key进入`roamly-dead-letter`，不生成新的业务eventId。XXL-JOB任务`financeOutboxDelivery`有限投递20条，`financeRefundExecution`有限扫描20个到期或过期租约任务。源码和本地重复/非法信封/发送失败测试已通过；VM已验证真实ACL、Broker中断、任务注册、原eventId恢复及重复Inbox去重。本节标记“已实现”，毒消息死信查询和人工重放仍属于后续韧性验收。

部署工具已为finance定义三个互不复用的最小权限身份：`roamly-finance-event-producer`只发布`roamly-domain-event`、`roamly-refund-execution`和`roamly-realtime-event`，`roamly-finance-refund-consumer`只订阅退款Topic和同名消费组，`roamly-finance-dead-letter-producer`只发布`roamly-dead-letter`。凭据在远端私有目录一次生成并通过只读文件注入；Broker侧创建、允许范围与越权拒绝均已由专用探针验证，真实凭据未进入证据、日志或Git。

## 2026-10-27 finance结算结果Outbox（已实现生产事实）

首次结算结果事务新增`SettlementStatusChanged`领域事件和`SETTLEMENT_UPDATED`实时事件，聚合为`SettlementBatch`，版本使用批次持久版本加一。载荷只含字符串批次/门店ID、结算日期、整数分金额、状态及可选失败原因；不包含账本明细、Token或渠道密钥。两条事件与批次/尝试终态处于同一本地事务，因此无需Seata XID；finance发布器白名单已扩展到这两类事件。VM已验证停用投递任务时两条事件保持`PENDING/attempts=0`，Broker中断后业务批次仍成功且原事件保留，恢复后两条均确认，platform对`SETTLEMENT_UPDATED`只提交一条Inbox。SSE客户端实际接收、毒消息和人工重放仍未在本子项验证。

# 商户、管理端退款写接口

日期：2026-11-05。状态：已实现（三项公开写接口及本批锁序修复）；`eb2c66e`已通过10组真实VM门禁。绝对租约已由`0841f65`完成V9专项VM验收；阶段17/18整体仍因真实渠道、强杀、多实例及其他运行验收未完成而保持开发中；本专题不将阶段21全量对齐标记为完成。

## 公开契约

| 方法与路径 | operationId | 授权 | 状态 |
|---|---|---|---|
| `POST /v1/merchant/after-sales` | `createMerchantAfterSale` | 当前经营账号、活动门店、AFTER_SALES_CREATE | 已实现 |
| `POST /v1/admin/refunds` | `createAdminRefund` | 当前管理员、完成强制改密、REFUND_MANAGE | 已实现 |
| `POST /v1/admin/refunds/{id}/retry` | `retryAdminRefund` | 同上 | 已实现 |

请求头继续使用8至128字符的`Idempotency-Key`。商户订单和券ID保持字符串，管理员保持原Long DTO；管理员券集合不新增元素正数或非空Bean校验。会话和经营门禁先于MVC绑定，具体权限在绑定完成后再次检查。原声明允许说明500字，但两仓数据库列均为`varchar(100)`；已将单体与微服务AdminRefundDTO、MerchantRefundDTO同时收紧到100，避免101至500字输入在落库时截断。未扩大到消费者退款说明等其他契约。

## 数据归属与处理

finance只写自身退款主表、逐券快照、原执行尝试、命令去重及Outbox。trade独占订单和券状态，使用独立`trade.refund.managed.write`服务身份接收`/internal/v1/refunds/managed-reservations`。独立配置为`ray.internal.trade-managed-refund.*`、`ray.trade.managed-refund-url`，默认未配置密钥不能成功执行内部调用；不把消费者Bearer转为服务凭据。

finance在同一个短Seata事务内取得订单协调锁，并以两次单表`FOR UPDATE`当前读读取REQUESTED、PROCESSING、SUCCEEDED退款及其逐券集合；不使用跨库SQL或Seata不支持的JOIN锁。只向trade传递本次选择券交集、排序后的activeVoucherIds。trade锁订单和券后按原顺序判断订单PAID、券归属与状态、活动退款、当前商品存在和当前退款政策。非法管理员券ID在订单PAID判断后统一为409，不能被内部参数绑定提前改为400。

消费者单券退款也必须遵循相同跨库锁序。finance在写事务外通过`trade.refund.read`精确GET，以`userId + voucherId`无锁读取发券后不可变的`orderId`；该接口只返回字符串订单ID，不返回券、订单或用户Entity，也不接受Bearer、XID、业务幂等键或正文。进入Seata后先锁`refund_order_decision_guard`，再创建/重放finance命令，随后调用trade预占并取得订单/券锁，最后写finance退款事实。订单内多券请求直接使用公开请求中的orderId但采用相同写事务锁序。消费者、管理来源及人工审核的有效订单统一为finance守卫先于任何命令去重写入，并先于trade锁；单券公开幂等指纹仍保留空orderId语义，不因内部预解析改变既有重放结果。为保持既有重放可用性，finance可在解析trade前无锁读取已完成命令，但只有Outbox同时存在相同XID、`VoucherRefund`聚合及`global_outcome=COMMITTED`时才返回原退款；指纹冲突仍409，命令未完成或全局结果未知仍进入权威解析和事务内二次去重。

锁序修复已实现：此前VM真实并发曾发现去重表gap锁与订单守卫互相等待，消费者返回500，MySQL错误1213/SQLSTATE40001，`lock_deadlocks`由0变1；见`verification/managed-refund-writes-attempt-ecb5a30-2.json`。有效订单守卫已前移到消费者/管理来源最外层`commands.execute`之前，管理员审核原有guard→dedup保持；非法order仍经原命令门禁等待同键赢家、完成重放/指纹冲突和原退款核对先于资格错误，不写负order守卫。40项finance聚焦测试通过后，以`eb2c66e`完成真实同订单消费者/管理员不同券并发，双请求在40秒内成功，MySQL死锁指标1→1。本次证据覆盖指定并发场景，不宣称任何负载或多实例下均不会死锁。

管理来源预占在Seata分支内仍需读取product当前退款政策和展示摘要，但该GET不是全局事务分支。首次VM运行发现Seata Feign会在发送阶段自动附加`TX_XID`，与product只读接口“拒绝XID”的安全契约冲突。trade现只在`orderPresentations`调用期间从线程上下文摘除XID，并在成功或异常的`finally`原样恢复；product客户端和服务端拒绝规则不放宽，库存预占/返还/销量确认等写命令仍显式传播XID。

去重指纹包含source、申请人、订单、排序去重券集合、原因及说明；null说明与空字符串保持不同。实际首券及逐券返回保持第一次输入的distinct次序。主退款金额按订单payAmount、quantity和sequenceNo分摊；逐券refundableAmount优先券customerPaidAmount，两者允许不同，不套用消费者路径的合计相等约束。redeemed、收入与手续费来自最新成功核销，USED与存在核销历史相互独立。

MERCHANT选择任何USED券即PENDING_REVIEW，不创建渠道尝试、不发布执行唤醒；全UNUSED为AUTO_APPROVED并创建一次执行任务。ADMIN无论初始判断如何，均在同一个全局事务中同步调用人工批准状态机，最终MANUAL_APPROVED，避免重复排队。公开返回使用当前订单商品标题及finance最近支付渠道；缺失关联保持null，依赖异常返回明确503。

## 失败重试修复

FAILED人工重试复用原attempt的ID和首次渠道幂等键，不按新HTTP重试键生成第二笔渠道退款。有效旧租约或多个历史尝试等歧义状态返回409，不擅自抢占执行。原尝试恢复WAITING，失败逐券恢复PENDING，trade订单由REFUND_FAILED恢复REFUNDING；不修改金额快照或已记账分录。重复重试看到PROCESSING后返回原事实。

仅Mock测试场景在人工重试时刷新为当前服务配置，保持单体原“新尝试读取当前Mock配置”的结果；原渠道幂等键、支付和退款金额保持不变。已覆盖先前ALWAYS_FAIL、当前SUCCESS的人工重试及成功渠道结果。

每次Worker执行生成唯一lease token，同时用于领取和结果提交，防止同节点旧调用在租约重领后冒充新持有者。渠道键保持稳定，trade结果命令另以退款聚合版本和结果区分，避免人工重试前MANUAL_REQUIRED与之后SUCCEEDED争用同一命令幂等键。单体同步采用原attempt复用、有效租约门禁、唯一lease token及审批/重试恢复订单REFUNDING的最小修复。

## 验证与限制

本地聚焦测试包含：三入口MVC及说明100/101边界、先认证再坏JSON/非法ID、待审核不入队、自动及管理端分流、输入顺序、双金额口径、null/空说明指纹、跨来源重放冲突、无效权威回执503、原attempt复用、有效旧租约拒绝、唯一租约token、旧结果拒绝及成功/失败资金结果。随机端口测试读取实际`/v3/api-docs`和`/doc.html`。

已执行的验证命令：

- 微服务：`mvn -pl roamly-finance -am '-Dtest=ManagedRefund*,AdminRefundDecisionTransactionTest,FinanceRefundExecutionWorkerTest,FinanceRefundExecutionResultTransactionTest,FinanceRuntimeContractTest,FinanceAdminAuthorityServiceTest,MerchantAfterSalesBusinessFilter*' '-Dsurefire.failIfNoSpecifiedTests=false' test`，41项通过，包含随机端口OpenAPI及页面。
- 单体：`mvn -pl ray-server -am '-Dtest=ManagedRefundDescriptionValidationTest,VoucherRefundServiceImplTest,RefundExecutionWorkerTest,RefundExecutionResultServiceTest' '-Dsurefire.failIfNoSpecifiedTests=false' test`，20项通过，相关模块完成编译。
- 最后针对重放先序、当前读防旧快照及Mock场景刷新复跑：`mvn -pl roamly-finance -am '-Dtest=AdminRefundDecisionTransactionTest,ManagedRefundTransactionTest' '-Dsurefire.failIfNoSpecifiedTests=false' test`，13项通过，和上述41项属于重叠验证，不累加为独立测试数。单体20项亦在Mock场景刷新后复跑通过。
- 锁序与安全重放修复后执行`mvn -q -pl roamly-trade,roamly-finance -am test '-Dstyle.color=never'`：infrastructure 35项（7项环境跳过）、clients 59项、trade 272项、finance 166项，共532项，0失败/错误；新增内部客户端请求约束、过滤器scope、只读解析404、单券错误顺序、公开幂等指纹、全局提交证据门禁和finance守卫先于trade命令的顺序断言。
- XID隔离执行`mvn -pl roamly-trade,roamly-clients -am '-Dtest=AdminOrderSummaryGatewayTest,TradeManagedRefundReservationServiceTest,ProductTradeClientRuntimeTest' '-Dsurefire.failIfNoSpecifiedTests=false' test`：clients 1项、trade 13项，0失败/错误；覆盖只读调用成功/异常恢复原XID、真实Feign读请求不含XID和写库存命令继续传播XID。
- 本次guard→任何去重写入修复执行`mvn -pl roamly-finance -am '-Dtest=FinanceRefundTransactionTest,ManagedRefundTransactionTest,AdminRefundDecisionTransactionTest,FinanceRefundServiceTest,FinanceRuntimeContractTest' '-Dsurefire.failIfNoSpecifiedTests=false' test`：40项通过、0失败/错误/跳过；随后`mvn -pl roamly-finance -am compile`通过。负order经原命令门禁等待、完成直返及指纹冲突优先均有定向断言，随后`eb2c66e`真实MySQL同订单并发双成功、死锁1→1已验收，见下方VM证据；绝对租约随后已由`0841f65`完成V9专项验收，完整运行韧性仍开发中。
- 两仓任务文件`git diff --check`通过；既有文件换行规范提示不影响结果。说明收紧和重试修复未生成DDL变化。

最终VM验收：运行`.venv/Scripts/python.exe scripts/deploy_managed_refund_writes.py`，以`eb2c66e`定向构建和更新trade/finance，10组门禁全部通过。证据见[`managed-refund-writes.json`](verification/managed-refund-writes.json)：

- 商户UNUSED自动、USED待审无attempt/无唤醒，管理员即时人工批准；双金额快照、首券输入顺序、当前展示、说明100/101及权限/错误顺序保持。
- Seata末端finance插入失败使trade/finance同时回滚，原HTTP键恢复成功；同订单消费者/管理员不同券并发在40秒内双成功，MySQL死锁计数1→1。
- trade、merchant、identity、product四依赖停机503且事实不变，恢复后同键成功；trade停机时已完成消费者单券同键重放仍返回原结果。
- Broker中断保留Outbox，恢复后原eventId确认并在finance Inbox去重；FAILED拒绝有效旧租约、复用原attempt及首次渠道键、刷新当前Mock场景，通过不同lease token恢复并只追加一次账本，重复MQ不重复推进。
- 独立scope、签名nonce重放/别名、网关internal404与新只读GET的匿名/错误scope/Bearer/XID/幂等键/query/body拒绝；双向跨库读取1142。
- trade/finance运行OpenAPI各37项（含内部能力）、实际`/doc.html`、非目标UI拒绝及不变Flyway；旧镜像合同回滚后当前恢复，23组件健康、应用只读根、无关容器ID保持，唯一Gateway18080，夹具及限定nonce剩余0。

同SHA第1轮因SQL生成租约夹具与应用业务时钟解释不同失败，第2轮因日志正则误把JVM的`ExitOnOutOfMemoryError`选项当异常失败；两轮均保留首错、清零夹具并恢复旧镜像，见[`attempt-1`](verification/managed-refund-writes-attempt-eb2c66e-1.json)、[`attempt-2`](verification/managed-refund-writes-attempt-eb2c66e-2.json)。该V8历史批次当时使用固定上海naive时间夹具，并将OOM检测改为词边界匹配，仍拒绝真实`java.lang.OutOfMemoryError`。在finance V9改用数据库绝对租约后，当前脚本已删除上海业务时间夹具：valid直接使用`TIMESTAMPADD(SECOND,600,CURRENT_TIMESTAMP(6))`，expired为数据库当前时间减120秒，校验使用`TIMESTAMPDIFF`相对数据库当前时间的正负；过期更新和读回在一个本地事务内完成，避免Worker先重领造成误报。5项离线正反测试、py_compile和diff通过，未重跑完整managed VM，原`eb2c66e`历史JSON不改写。

资金绝对时间租约专项已实现并通过V9运行验证：`0841f65`8组VM门禁完成真实V8→V9、空库1..9（15表）、12行owned迁移夹具、SQL未来/过期、两会话时区及双JDBC竞争；退款/结算配置30秒，SQL实测剩余29秒，旧/过期owner结果拒绝。证据见[`finance-execution-lease-clock.json`](verification/finance-execution-lease-clock.json)。新镜像恢复原任务/消费，37项OpenAPI不变，23组件健康，夹具/临时库/临时账号清零。旧制品仅离线network-none且从未启动，不支持旧Worker回滚。阶段17/18整体仍因真实渠道、强杀、断电、多实例、其他业务时间字段（包括next_retry_at）、TLS及阶段21全量对齐未验证而开发中；213/214接口计数不等于上述能力完成。本批脚本适配不新增结构或迁移，不执行Flyway repair或改写历史迁移。
# 下一批七项退款与商户售后对齐设计

日期：2026-11-05。状态：**四项商户售后只读接口已完成源码、本地测试与虚拟机验收，三项写接口开发中**。本批设计不改变业务规则；发现既有逻辑缺陷时，先明确口径并同步单体与微服务，不能仅在新实现中悄悄修正。

源码路径均相对于对应仓库根目录。单体为 `D:/JavaPro/roamly/Roamly`，微服务为 `D:/JavaPro/roamly/Roamly-cloud`。四项只读接口已修改 Java 并完成聚焦测试、跨模块测试和随机端口 OpenAPI 验证；本批尚未访问虚拟机、未执行真实数据库/Gateway 验收、未提交 Git。

## 1. 七个公开接口与单体真源

| 方法和路径 | 稳定 operationId | 单体方法 | 关键权限或结果 |
|---|---|---|---|
| `GET /v1/merchant/after-sales` | `MerchantRefundController_list` | `merchantList(status,stage,keyword,page,size)` | `merchant:after-sales:read`，本店，精确状态或聚合阶段，不能同时使用 |
| `GET /v1/merchant/after-sales/candidate` | `MerchantRefundController_candidate` | `merchantCandidate(keyword)` | `merchant:after-sales:create`，订单号优先、完整券码其次，不修改券状态 |
| `GET /v1/merchant/after-sales/{id}` | `MerchantRefundController_get` | `merchantGet(id)` | `merchant:after-sales:read`，不存在及跨店均404 |
| `GET /v1/merchant/after-sales/{id}/timeline` | `MerchantRefundController_timeline` | `merchantTimeline(id)` | 同上，复用原时间线事件与排序 |
| `POST /v1/merchant/after-sales` | `createMerchantAfterSale` | `merchantRequest(request,key)` | `merchant:after-sales:create`，来源MERCHANT，申请人为当前商户账号 |
| `POST /v1/admin/refunds` | `createAdminRefund` | `adminRequest(request,key)` | `REFUND_MANAGE`，来源ADMIN，发起后立即经过原人工审批入口 |
| `POST /v1/admin/refunds/{id}/retry` | `retryAdminRefund` | `decide(id,true,null,key)` | `REFUND_MANAGE`，原方法允许FAILED人工重试，不能直接复用当前仅处理REQUESTED的实现 |

单体Controller：

- `ray-server/src/main/java/com/ray/controller/MerchantRefundController.java`。
- `ray-server/src/main/java/com/ray/controller/AdminRefundController.java`。

单体业务方法集中于 `ray-server/src/main/java/com/ray/service/impl/VoucherRefundServiceImpl.java`。优先核对 `merchantList`、`merchantCandidate`、`merchantGet`、`merchantTimeline`、`merchantRequest`、`adminRequest`、`decide`，以及 `createForVouchers`、`createEntity`、`refundEligibility`、`activeRefundVoucherIds`、`createItems`、`requireReplayMatch`、`queueExecution`、`toVO`、`buildTimeline`。

## 2. 必须保留的业务规则

### 2.1 权限、门店与异常顺序

商户固定权限真源为 `ray-server/src/main/java/com/ray/service/impl/MerchantPermissionCatalog.java`；微服务merchant同名目录也已保留。TENANT和MANAGER具有售后读与创建权限，VERIFIER没有这两项权限，不能因为核销员可读取核销详情就给其售后权限。

单体全局经营门禁先于Controller参数绑定，检查当前Token、停用来源和门店状态；具体售后权限在Service检查。列表Controller还在调用Service前拒绝非空status与stage同时存在。因此新finance入口需要参数绑定前的经营门禁，具体角色拒绝要按原先后顺序保留，不能在前置拦截器中提前覆盖非法ID、分页、stage或过滤冲突。

可沿用本批管理核销的策略：权威接口先做当前账号和经营门禁；只将已确认的具体角色拒绝延后到参数绑定后的Service再次校权。管理员同理保留会话/账号及强制改密先于参数校验，`REFUND_MANAGE`在参数合法后再次检查。不要直接复用依赖`TRADE_READ`的trade管理拦截器。

`FinanceMerchantAuthorityService.currentContext()`目前调用通用`MerchantClient.session()`，仅验证ACTIVE和shopId，不能证明已执行原经营门禁及售后权限；原始`/session`不足以单独承担新售后入口。

### 2.2 商户列表

- 默认page=1、size=20；page>=1且1<=size<=100。
- status非空时转大写但**不trim**，沿用`VoucherRefundStatus`五状态；`" REQUESTED "`不能无意变为合法。
- stage为枚举绑定：PENDING→REQUESTED，PROCESSING→PROCESSING，DECLINED→REJECTED或FAILED，COMPLETED→SUCCEEDED。不要改成decision/execution队列条件。
- keyword最长64字符，trim后精确匹配，不使用标题LIKE。数值可以匹配退款id、订单id及主表voucher_id；券码先以SHA256定位本店券，再匹配主表voucher_id或逐券明细EXISTS。
- 数值voucherId匹配与券码匹配逐券明细的规则不同：不能擅自把数值搜索扩展到任意refund_item.voucher_id。
- 券码哈希查找不限于12位：单体售后`applyKeyword`会对任意合法trim后关键词查哈希，不能复用核销列表仅12位数字的分支。
- 原排序为`created_time DESC,id DESC`。先在finance库完成所有过滤，再COUNT和分页。跨服务券码解析必须发生在本库计数前，不能分页后过滤。

### 2.3 候选订单与资格

`merchantCandidate`先尝试正Long订单号，并要求订单属于当前门店；找不到本店订单时再尝试完整券码SHA256，且券和其订单都必须属于本店。两者都不匹配返回404 `REFUND_CANDIDATE_NOT_FOUND`。若同一个数字同时是本店订单号和另一张券码，订单优先，`matchedVoucherId`为空。

候选券按`sequence_no ASC,id ASC`返回；只展示`voucherCodeLast4`，不返回完整券码。候选读取不能惰性过期券、创建二维码、预占或写Outbox。

单体资格检查的先后顺序：

1. 订单状态必须PAID，否则“订单当前不可退款”。
2. UNUSED可以继续；USED仅在来源非CONSUMER时可以继续。PARTIALLY_USED、EXPIRED、REFUNDING、REFUNDED等不能被放宽。
3. 该券存在有效退款则“该券已有退款记录”。有效集合来自`voucher_refund_item`连接主表，主表状态为REQUESTED、PROCESSING或SUCCEEDED，不是只看最新退款，也不是套用核销展示的latestActive条件。
4. 当前商品必须存在，否则“退款商品不存在”。
5. 以券expireTime和当前时间判断是否过期，再读取当前商品refundExpired或refundAnytime；不满足则“商品规则不支持退款”。到期等于当前时间按过期处理。

订单refundable为任意候选券可退；全部不可退时，优先返回订单不可退、无券时“订单暂无可退款券”，否则取第一张券的不可退原因。

### 2.4 USED、申请来源与人工审批

merchant/admin新申请不能直接套用当前`TradeRefundReservationService.reserveNew`：该方法只接受UNUSED、校验消费者归属、以券上的历史refund flags判断、固定AUTO_APPROVED。

单体商户创建允许USED，任一选择券为USED即PENDING_REVIEW；没有USED则AUTO_APPROVED。商户待审核申请不能创建执行attempt或唤醒退款Worker。券统一置REFUNDING，订单售后为UNDER_REVIEW或REFUNDING。

管理员创建仍先形成ADMIN申请，再调用原`decide(...,true,...)`立即人工通过；USED不会让管理员创建停留在等待平台审核。最终应保留MANUAL_APPROVED、当前管理员审核人与对应时间、执行attempt及事务结果。

“需要审核”与逐券`redeemed`不是同一个判断：前者按券状态是否USED；后者查最近一条状态SUCCEEDED核销记录，排序`redeemed_time DESC,id DESC`。逐券服务费、预计收入冲回也来自该核销历史。不能只用USED就伪造收入快照，或没有核销行就自动取消待审核要求。

## 3. 已确认的两种金额口径

单体`createEntity`的退款主表amount按订单金额分摊：

```text
total = order.payAmount为null时0，否则原值
quantity = max(1, order.quantity为null时1，否则原值)
unit = total / quantity
每张去重选择券 += unit
若券sequenceNo == quantity，再 += total % quantity
```

候选券展示`refundAmount`使用上述订单分摊函数。

单体`createItems`的逐券`refundableAmount`则优先取`voucher.customerPaidAmount`；仅该字段为null时回退订单分摊。其余逐券sale/customerPaid/补贴为空时按0，核销服务费和收入来自最近成功核销。

当前`FinanceRefundTransaction.validateReceipt`要求`receipt.amount == sum(items.refundableAmount)`，且当前消费者trade预占直接以券customerPaidAmount求和。该校验不能无条件应用于新商户/管理员链路：历史券金额快照与订单分摊不一致时，两种口径可能不同。不得为复用校验静默改金额；先固化整除、尾差、null、历史不一致、去重顺序等样例，再选择保留原结果或明确同步修正单体与微服务。

首次主表voucherId来自输入去重后的第一张券，不能因为数据库锁按ID升序而改变该历史快照。幂等比较使用去重后的排序集合，行锁可按ID升序，但首次申请展示顺序与主券快照需分别处理。

## 4. 现有微服务可复用与不可直接复用的落点

### 4.1 finance

根目录：`roamly-finance/src/main/java/com/roamly/finance/`。

| 类与方法 | 可复用内容 | 限制或改造点 |
|---|---|---|
| `FinanceRefundRepository.findRefund/findItems/findItemsByRefundIds/findAttempts` | 本库退款、逐券及尝试事实 | 增加受shopId限制的查询，保持不存在与跨店相同404 |
| `FinanceRefundRepository.findRefundPage` | 原COUNT、排序和long偏移模式 | 当前为private；建议新售后仓储独立实现明确条件，避免多人同时修改大仓储 |
| `FinanceRefundRepository.insertItem/insertAttempt/findPaymentProvider` | 逐券快照、执行attempt、最新支付渠道 | `insertRefund`固定CONSUMER与applicant=user，不能原样用于MERCHANT/ADMIN |
| `FinanceRefundRepository.lockRefundOrder/lockRefund` | 订单级finance协调锁、退款行锁 | 与创建、审核、人工重试及Worker竞争时统一锁序，不跨库SQL |
| `FinanceRefundService.toView/timeline` | VO与时间线已有实现 | 都是private；可由单一负责人抽取只读组装器供新旧入口复用，避免复制后漂移 |
| `FinanceRefundService.normalizeStatus` | 五状态及不trim规则 | 不能用管理queue归一化代替merchant stage |
| `FinanceAdminAuthorityService.current()` | 实时REFUND_MANAGE、改密与账号门禁 | 参数前混合错误顺序另加窄拦截器，不能把角色403全部提前 |
| `FinanceMerchantAuthorityService` | Bearer唯一性、请求与追踪上下文 | 售后需新增merchant经营/权限权威能力，审核通过的业务错误码应透传 |
| `FinanceRefundEventStore.markGlobalCommitted/appendDecision/appendExecutionResult` | 全局提交后发布、原版本和刷新事件 | `appendRequested`当前无条件带执行唤醒；PENDING_REVIEW创建必须使用不会唤醒的变体 |
| `AdminRefundDecisionTransaction.decide` | Seata、订单协调锁、逐券审核、Outbox、长幂等键派生 | 当前仅REQUESTED且无任何attempt时处理，FAILED返回no-op；新增人工重试不能直接代理到此方法 |
| `FinanceRefundExecutionWorker.execute` | 租约→事务外渠道→短结果全局事务 | 现渠道键取自attempt.idempotencyKey；人工重试产生新attempt时须保持原渠道键 |
| `FinanceRefundExecutionLeaseService.claim` | 条件领取、租约所有者、次数 | 人工重试要防止同退款多个有效attempt并行领取 |
| `FinanceRefundExecutionResultTransaction.apply` | 当前租约回写、trade状态、不可变账本 | 已支持按逐券reversedIncomeAmount/refundedServiceFeeAmount追加冲回；需验证USED真实历史快照 |

### 4.2 trade

根目录：`roamly-trade/src/main/java/com/roamly/trade/`。

- `TradeRefundRepository.lockOrder/lockVoucher/restoreVoucher/markRefunded/refreshOrderAfterSuccess/refreshOrderAfterRejection`可复用。现`markRefunding`仅允许UNUSED，现Order投影缺payAmount/quantity，Voucher投影缺last4与最近成功核销收入，需要新窄仓储或显式扩展。
- `TradeRefundReservationService`可复用订单先锁、券按ID升序、命令去重和Seata上下文校验模式；新来源资格与回执不能直接复用消费者固定逻辑。
- `TradeRefundDecisionService.decide`和`TradeRefundExecutionResultService.apply`已有审批/结果命令，可在新申请准确写入REFUNDING与订单聚合后复用；人工重试从REFUND_FAILED恢复时，要核对`confirmOrderRefunding`目前允许的after_sale_status集合，不能返回成功而未恢复trade。
- `InternalTradeRefundController`当前只暴露`/reservations`、`/decisions`、`/results`；不提供候选、券码解析或商户/管理员预占。
- `TradeRefundClient`与`TradeRefundClientConfiguration`仅允许上述三个精确POST，必须显式新增客户端/签名路径及接收端白名单，不能把读路径接到写入凭据上。

### 4.3 merchant与product

- `roamly-merchant/src/main/java/com/ray/service/impl/MerchantAuthServiceImpl.currentOrderReader/currentRedemptionReader`提供原经营门禁加具体读取能力的实现范式。
- `roamly-merchant/src/main/java/com/roamly/merchant/InternalMerchantController`、`InternalServiceFilter`和`roamly-clients/.../MerchantClientConfiguration`必须共同维护新精确路径、caller和scope；既有order/redemption-reader仅允许roamly-trade，不能直接给finance套用。
- `ProductTradeClient.snapshot`与product的`ProductTradeAuthorityService.snapshot`已有当前商品refundAnytime/refundExpired，读取本身不校验可购买状态；但DTO包含较多购买字段。可先复用trade既有权限取得当前规则，不能在finance直接读取product库。
- 更小的后续契约可用`RefundProductPolicy(productId,shopId,title,refundAnytime,refundExpired)`，至多100个ID批查，仅返回存在商品；独立`product.refund-policy.read`并明确caller。是否新增该能力应在编码前确定，避免为同一规则维护两个命名空间。

## 5. 必须补齐的最小内部契约

以下名称、路径和scope已经固定并完成本地源码/测试；真实密钥注入、数据库、Seata和VM门禁尚未验收。

### 5.1 finance→merchant售后身份

建议两个无正文GET：

```text
/internal/v1/merchants/after-sales-reader
/internal/v1/merchants/after-sales-creator
```

响应复用`MerchantAuthority`，无须新增账号Entity或共享权限目录。merchant内先按对应公开经营路径执行`assertRequestAllowed`，再检查AFTER_SALES_READ或AFTER_SALES_CREATE。只允许roamly-finance，建议独立`merchant.after-sales.read`、`merchant.after-sales.create`；沿用服务签名与外部商户Bearer双重证明，拒绝XID、幂等键、查询串和多余正文。

### 5.2 finance→trade只读能力

建议独立`TradeRefundReadClient`与`trade.refund.read`，只允许roamly-finance。读请求携带服务证明、请求ID与trace，不携带Bearer、XID或业务幂等键。

| 建议能力 | 最小请求 | 最小响应/用途 |
|---|---|---|
| 本店券码解析 | `RefundVoucherCodeQuery(shopId,codeHmac)` | 可空`voucherId`；只用于finance本库过滤，不返回券码、用户资料 |
| 本店候选交易事实 | `MerchantRefundCandidateQuery(shopId,keyword)` | 订单归属、订单历史title/status/quantity/payAmount、matchedVoucherId及按序号排序的必要券事实；先订单再券码查找 |
| 退款展示订单引用批查 | `RefundOrderReferencesQuery(orderIds)`，1..100 | 存在订单的orderId/productId；缺失订单不伪造当前商品标题 |

候选券事实至少需要voucherId、sequenceNo、last4、status、productId、expireTime；金额展示由订单分摊保留。有效退款集合由finance本库查询后参与资格计算，不把finance事实复制进trade，也不让trade反向调用finance查询形成循环。

如果将当前商品规则由trade一次读回候选，应明确字段来自当前product权威、缺失与故障不同；404缺商品可显示不可退，超时/无效回执必须503，不能解释为业务不支持退款。

### 5.3 finance→trade管理来源预占

固定新精确POST `/internal/v1/refunds/managed-reservations`，独立`trade.refund.managed.write`，不放宽消费者旧路径。命令包含：

```text
refundId, source(MERCHANT|ADMIN), applicantId,
orderId, shopId(商户必填，管理员为空), voucherIds(1..50),
activeVoucherIds(仅本次券交集), requestedAt
```

来源和applicantId由finance实时权威身份生成，不能直接信任公开DTO。finance在订单协调锁和同一全局事务内读取自身`REQUESTED/PROCESSING/SUCCEEDED`活动退款，`activeVoucherIds`只允许是本次去重券集合的正Long无重复子集；它是finance权威事实快照，不持久化为trade事实。trade验证来源、订单归属/状态及券归属，在订单后按ID升序锁券；严格按单体顺序先判断券状态，再判断活动退款集合，最后读取当前商品规则，避免finance提前拒绝覆盖原错误。允许UNUSED或USED，形成当前核销金额历史；回执可复用`RefundReservationReceipt`和`RefundVoucherSnapshot`的字段结构，但不能沿用“必为AUTO_APPROVED/总额必等逐券可退额”的消费者专用校验。

active退款为finance事实，finance必须在受协调锁保护的当前读中校验，不能仅信任候选结果。原`findActiveVoucherIds`状态含SUCCEEDED；不能把FAILED一并当永久活动。

该命令必须有XID、业务幂等键、签名正文和精确caller；接收方独立命令类型去重。读能力、管理来源写能力和消费者写能力分开授权；网关仍拒绝所有internal路径。

## 6. FAILED人工重试与稳定渠道幂等键

单体`decide`接受REQUESTED或FAILED；其他状态返回原退款。REQUESTED且已有attempt时也返回原退款。审批、驳回、重试共享原Service入口，不能只新增`/retry`路由而实际仍对FAILED no-op。

当前微服务自动重试在同一attempt上增加retry_count，渠道键保持不变。新增人工重试会产生新的执行尝试或重置执行阶段，必须区分三种身份：

- HTTP幂等键：对当前管理员的本次人工命令去重，带退款/操作者/动作指纹。
- attempt与租约：每次执行阶段的数据库仲裁、leaseOwner、leaseUntil及结果回写权。
- 渠道业务幂等键：同一笔退款从首次渠道调用到自动/人工恢复始终稳定，不能随新的attempt、HTTP重试键或Worker变化。

`FinanceRefundExecutionWorker.execute`目前把`FinanceRefundExecutionTask.idempotencyKey`直接传给渠道，该值来自当前attempt。若人工重试插入新attempt并使用新键，会让旧渠道结果不明的退款获得新渠道键，存在重复退款风险。可选择从原始attempt读取首次渠道键，或单独持久化channelKey；选型前先固化已有键与Mock渠道编号兼容，不随意重写历史attempt。

领取和回写都需要防止同退款两个有效attempt同时执行；新人工命令不能绕过还有效的旧租约。过期旧Worker不得在新阶段提交结果。重新入队不能重建支付或覆盖既有账本，成功账本只追加且唯一约束仲裁，原已成功退款不得再次出款。

原128字符公开幂等键追加`:approve`、`:execute`、`:trade`等后缀可能超过列长。复用现有有界SHA256派生规则，不截断导致碰撞。

公开`AdminRefundDTO`和`MerchantRefundDTO.description`原注解允许500字符，但单体与finance实际列`voucher_refund.description`均为`varchar(100)`。本批按存储真源将两端DTO统一收紧到100并固化100/101边界，避免101至500字符落到数据库截断或不稳定异常；不扩列、不改变已存数据。

## 7. 已发现的既有展示差异与实施前决策

单体`toVO`通过当前order.productId读取当前商品title，通过finance支付事实读取最新provider；缺订单/商品时productTitle为空。当前cloud `FinanceRefundService.toView`直接使用退款行的`productTitle`和`paymentProvider`快照。已有查询虽已分项验收，商品后来改名、商品/订单缺失或存在更新支付记录时仍可能产生差异。

新七接口不能把复用现有toView等同于已经完整对齐。应在本批样例中明确：按当前原业务读取，借助trade订单引用及product当前摘要，并从finance自身支付事实读最新渠道；或将保留历史展示作为已确认逻辑调整，同步单体与微服务及旧查询验收。未作选择前保留为待解决风险，不掩盖为历史快照规则。

同理，消费者链路现使用历史券退款规则，单体商户/管理员当前实现读当前product规则。本设计保留后者，不因复用消费者链路自动改变；若统一规则需单独说明并同步两端。

## 8. 三人按文件并行、一次整合的建议

先由集成负责人固定第5节DTO、方法签名、金额与展示决策。以下是文件所有权建议，不代表已派工；避免三人同时修改`FinanceRefundService`、`FinanceRefundRepository`和配置文件。

| 工作流 | 文件所有权与产物 | 与其他人的交接 |
|---|---|---|
| A：权威契约与trade/merchant支撑 | 新api读查询、管理预占DTO；新客户端与签名配置；merchant售后reader/creator；trade候选/券码解析/订单引用及管理预占Service/Repository/Controller；对应内部范围测试 | 向B/C提供冻结方法签名、最小DTO、受控错误码；自己不写finance业务类和部署脚本 |
| B：finance商户四项只读 | 新`MerchantRefundQueryController`、`MerchantRefundQueryService`、`MerchantRefundQueryRepository`、候选资格组装器及3个原VO/Stage；由B单独负责抽取现有退款VO/时间线组装器；只读/混合错误/两店/过滤测试 | 使用A的只读契约与finance本库有效退款集合；共享组装器公开给C；不改创建、重试、Worker类 |
| C：finance三项写入口及重试 | 新`ManagedRefundCommandService`、`ManagedRefundTransaction`、`ManagedRefundRepository`；商户POST独立Controller、AdminRefundController新增创建/重试；原公开DTO；人工重试事务、稳定渠道键及租约回归 | 使用A管理预占及B组装器；由C单独负责必要的事件/Worker/审核事务改动；不改B的只读查询 |

集成负责人独占统一入口：应用Feign注册、`application.yml`、环境变量模板、各服务接收端白名单与scope清单、OpenAPI自定义器、根开发/数据库文档、部署与验证脚本、Git提交。A可提供这些文件的具体补丁建议，由负责人顺序合并；避免同时覆盖安全白名单。

如果成员数量不含集成负责人，C可兼任负责人。任何需跨越所有权的修复先交接；不要用多个共享大Service文件并发改写。新能力默认未实现，代码合并后再统一运行Maven、实际OpenAPI、受影响服务部署与回滚，不让不同成员同时更新虚拟机。

## 9. 下一批必须验收的样例

1. TENANT/MANAGER读与创建；VERIFIER拒绝；停用/门店停用/不存在/Token注销；坏ID、坏stage、坏分页与角色/改密混合错误顺序。
2. status不trim、stage四类、status与stage冲突、64字符边界、数值主券匹配与券码逐券匹配区别、词法注入、当前门店隔离、时间并列/极大页分页。
3. 数字订单号与券码冲突时订单优先；外店订单再查本店券码；不存在；空券；quantity为空；order非PAID；全量候选顺序与last4。
4. UNUSED、USED、PARTIALLY_USED、EXPIRED、REFUNDING、REFUNDED；到期等于当前时间；商品缺失、下架但存在、当前规则改变；有效退款三个状态及FAILED/REJECTED释放。
5. USED无成功核销行、UNUSED却保留历史成功核销行、多次成功核销按时间与ID排序；需要审核和逐券redeemed/冲回金额分别验证。
6. 订单整除与尾差、重复券去重、第一输入主券、升序锁定不改变展示、券实付快照null/0/不一致；主表amount与逐券refundableAmount分别核对。
7. 商户USED申请保持PENDING_REVIEW且没有attempt/执行唤醒；未使用商户申请自动通过；管理员创建即人工通过；来源/applicant/user/审核人正确。
8. 幂等同键同指纹、同键换操作者/来源/订单/券集合/原因/description冲突；null与空description是否沿用原严格相等；128字符派生键不溢出。
9. 同券不同申请、同订单不同券、退款与核销、USED退款与撤销、退款与结算、申请与旧退款拒绝的并发；不能仅凭候选快照创建成功。
10. FAILED人工重试真实推进，非可处理状态原结果返回，重复REQUESTED已有attempt不新增；有效旧租约/过期旧Worker/重复唤醒/多Worker下仅一次渠道业务与账本结果。
11. 自动及人工恢复渠道键一致；Mock渠道放在事务外；Seata任一分支失败回滚；Outbox全局未知时不发布；故障恢复后不重复退款。
12. 当前商品改名、缺商品/缺订单、最新支付渠道变化的展示决定经两端样例证明；既有消费者/管理员查询和审批保持回归。
13. 新读接口重复/错配/缺行/越界批次、精确scope/反向拒绝、外部internal拒绝、实际OpenAPI/UI与Schema；只读请求前后业务事实、券、核销、账本、attempt和Outbox不变。

## 10. 四项只读接口当前实现证据

已完成的本地源码能力：

- finance 提供列表、候选、详情和时间线四个公开 GET，经营门禁在 MVC 参数绑定前执行，读/创建权限在参数绑定后分别由 merchant 权威校验；VERIFIER 不获得售后读写权限。
- finance 只查询自身退款、逐券和支付事实；trade 只查询自身订单与用户券；product 返回当前标题及退款规则；没有跨库 Join、共享 Entity 或跨库 Mapper。
- 列表保留 status 不 trim、stage 映射、精确 ID/券码关键词、`created_time DESC,id DESC`、最新支付按 `created_time DESC,id DESC` 和当前商品标题口径。
- 候选保留数字订单优先、券码后备、`sequence_no,id` 顺序、UNUSED/USED 商户资格、到期边界、活动退款三状态、订单金额尾差分摊和历史 quantity 原值。商品种类超过 100 时按 100 分批读取权威规则，不截断公开券列表。
- 内部 read scope、精确路径、caller、Bearer/XID/幂等上下文限制均有测试；候选 404 只透传可信业务错误码，路由 404、空回执、旧协议或畸形回执均失败关闭为 503。
- 随机端口 `/v3/api-docs` 和 `/doc.html` 已验证四个 operationId、安全声明、404/503 声明；缺参数和类型错误保持 `INVALID_PARAMETER`，约束失败继续保持原 `VALIDATION_FAILED`。

本地验证结果：四项核心聚焦测试 48 项通过；补强后执行受影响模块全量测试，`roamly-infrastructure` 33 项（7 项环境集成测试跳过）、`roamly-clients` 57 项、`roamly-merchant` 192 项、`roamly-product` 126 项、`roamly-trade` 260 项、`roamly-finance` 139 项，共 807 项，失败与错误均为 0。候选回执、批量、内部 scope、参数与随机端口 OpenAPI 测试均包含在本轮结果中。

修复前置Filter早于请求上下文绑定导致真实容器500后，补充真实随机端口回归；最新聚合验证为`roamly-infrastructure`33项（7项既有环境集成测试跳过）、`roamly-clients`57项、`roamly-finance`141项，失败与错误均为0。

虚拟机运行`ba223b2`镜像已完成7组门禁：四个Gateway GET的筛选、稳定分页、当前商品标题、最新支付渠道、候选金额/规则和失败时间线；权限、错误顺序与跨店隐藏；四服务实际OpenAPI/Knife4j和内部签名安全；merchant、trade、product逐个停机时503失败关闭、事实零写入及恢复；finance/merchant/trade/product账号跨库读取均为MySQL 1142；旧镜像ID与端点契约恢复后再恢复当前镜像；23组件、四目标只读根、唯一Gateway 18080及无关容器保持。四库Flyway仍为finance V8、merchant V4、trade V5、product V2，会话和全部夹具清零。证据见[merchant-after-sales-queries.json](verification/merchant-after-sales-queries.json)。

三项写接口已完成本地源码、聚焦测试、聚合回归和实际随机端口OpenAPI，但真实MySQL/Seata/MQ、Gateway、权限scope、依赖故障、旧镜像回滚及当前恢复尚未验收，因此仍标“开发中”；四项只读接口的既有VM完成状态不代表七项全部完成。阶段21全量对比、进程强杀、断电、多实例故障和TLS仍未验证。

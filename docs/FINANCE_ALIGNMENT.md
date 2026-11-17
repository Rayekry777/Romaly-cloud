# Finance 对齐记录

> 2026-11-16 最终VM复验已通过：`6f66f40`镜像在退款和结算各一次事务外`SLOW_ONCE`调用中真实接收`SIGKILL`并以137退出；容器恢复后先观察MySQL租约到期，再触发对应XXL-JOB扫描。两次恢复均复用原渠道幂等键并只形成一个渠道结果。退款attempt调用次数2、三条不可变账本；结算attempt调用次数2、单明细和两个结果Outbox。三任务状态与夹具恢复、上一V9镜像回滚、当前镜像复原、只读根和唯一18080均通过。五模块278项、24项部署契约和Python语法通过，证据见[`finance-fault-recovery.json`](verification/finance-fault-recovery.json)。阶段17/18在本期Mock渠道测试版范围内标记“已实现”；真实渠道、整机断电、多主机Worker、TLS及阶段21仍属后续范围。

> 2026-11-16 收尾说明：Mock退款与结算渠道新增仅用于故障注入的`SLOW_ONCE`场景。首次调用按配置延迟、同一持久化幂等键的第二次尝试立即返回与首次相同的确定性渠道流水号；现有`SUCCESS`、`FAIL_ONCE`、`ALWAYS_FAIL`和`DELAYED`规则不变。该场景只改变测试渠道处理时机，不改变公开接口、金额、状态机、账本或正式渠道语义。本地11项定向测试已通过，真实SIGKILL与租约恢复必须在VM门禁完成后才标记运行验收。

> 首次VM镜像在业务夹具前未健康并自动回滚，原因是Mock组件的测试便捷构造器使Spring生产装配出现多构造器歧义。便捷构造器已移除，测试改为显式传入延迟并新增两个“唯一生产构造器”反射断言；失败运行没有执行SIGKILL、没有写验收业务事实，也不作为通过证据。

> 修复镜像健康及回滚门禁通过后，第二轮在SIGKILL前因验收工具错误地用finance业务连接更新XXL系统表而停止；数据库正确拒绝，工具清理夹具并恢复上一镜像。现将租约业务连接和任务系统连接设为两个显式参数并增加静态门禁。该失败没有执行渠道结果或强杀，不改变业务实现结论。

> 第三轮退款SIGKILL与恢复已成功；结算SIGKILL后每日任务在租约未过期时执行一次并正常跳过，但当天没有第二次调度，门禁因此保持处理中并超时。工具已清理夹具、恢复任务和上一镜像。修复改为等待数据库判定租约过期后再显式触发恢复任务，不使用应用时钟或固定等待猜测；完整两类门禁仍须重新从头通过。

## 2026-11-05 退款与结算租约数据库时钟收口（已实现并通过VM）

退款和结算Worker仍使用配置的30秒默认租约，构造器继续把配置限制在5至300秒。区别是`lease_until`现在由领取SQL使用`TIMESTAMPADD(SECOND, ?, CURRENT_TIMESTAMP(6))`原子生成；可运行扫描、条件领取、管理员FAILED重试和结果回写都以同一数据库时钟判断。锁定attempt读取同时投影`lease_active`，应用业务Clock只继续生成审核、结果、账本和重试业务时间，不再解释租约绝对时刻。

FAILED人工重试在退款和attempt行锁内分类全部历史执行尝试。`SUCCESS/WAITING/RETRY_WAITING`、数据库判定仍有效的`PROCESSING`及未知状态均返回409；多attempt历史只要包含`PROCESSING`也保守返回409，避免在歧义队列中选择渠道事实。全部为`MANUAL_REQUIRED/FAILED`时按查询的`created_time,id`顺序复用最早attempt及其原渠道幂等键；仅一个`PROCESSING`且数据库判定租约已过期时允许复用。最终reset DML再次以WHERE限制为失败终态或数据库已过期的处理中行，防止分类后状态变化被覆盖。

finance V9只用于单实例安全过渡。300秒阈值直接来自退款和结算Worker不可突破的硬上限：`PROCESSING`且超过数据库当前时间300秒的租约属于旧墙上时钟偏移，迁移将其设为当前数据库时间以允许新Worker条件重领；`WAITING/RETRY_WAITING`本不应持有租约，迁移只清空残留owner/lease。迁移不改变业务状态、尝试次数、`next_retry_at`、金额、幂等键、渠道结果或表结构，也不修改MySQL全局/session、JDBC或JVM时区。

V9上线必须进入维护窗口，本轮已暂停原三项XXL任务并停止旧finance，确认退款消费离线、Nacos实例0/Gateway资金路由503，以及两表PROCESSING、Seata全局/分支/锁、undo和UNKNOWN Outbox均0后再迁移。新维护镜像任务、退款消费、资金生产、Nacos与Seata同时关闭，实际Spring条件、线程与Broker消费在线状态均核对。旧finance应用不能在V9后作为主服务、Worker或可被Gateway调用的实例启动；本次只在network-none且从未启动的容器中提取旧制品做静态合同检查，`workerRollbackVerified=false`。失败仅允许当前新静默镜像或停finance，路由/停机不确定时保留恢复事实；清理和当前版本复核完成后才恢复原任务与消费。

本地37项聚焦测试覆盖退款/结算claim SQL、数据库布尔门禁、等值过期边界、历史多attempt分类、原渠道键复用、管理员有效租约拒绝、结果成功/失败分支及V9非破坏性约束；五模块274项聚合通过，其中finance 180项、clients 59项、infrastructure 35项含7项环境跳过，聚合compile成功。`next_retry_at`仍按既有Asia/Shanghai应用时间写入并作为参数比较，其跨session时区语义不在本切片内。`0841f65`已通过8组VM门禁（见下），绝对租约子项标已实现；阶段17/18整体仍因真实渠道、强杀、断电、多实例、其他业务时间字段、TLS及阶段21全量验收未完成而开发中。

运行证据见[`finance-execution-lease-clock.json`](verification/finance-execution-lease-clock.json)：空库真实Flyway1..9（15表）先于正式V8→V9执行；迁移前真实命中均0，12行owned夹具验证2条超远未来到期、4条等待残留清理且业务字段不变。退款/结算均在MySQL UTC会话下保护SQL未来租约、领取SQL过期租约，配置30秒实测剩余29秒；+08会话结果一致，两条实际JDBC事务在barrier后争抢各单赢家。结果验证只调用真实结果类的旧/过期owner负向门禁，未模拟真实渠道或宣称新的Seata成功结果链路。跨库1142、37项实际OpenAPI/Knife4j、23组件健康/只读根、唯一Gateway18080、无关容器ID保持及原三任务/消费恢复均通过；夹具、临时库、临时账号剩余0。

部署脚本及13项离线安全测试分别为`scripts/deploy_finance_execution_lease_clock.py`和`scripts/test_deploy_finance_execution_lease_clock.py`。既有managed验收脚本现已适配V9：有效租约使用数据库当前时间+600秒，过期租约-120秒，以`TIMESTAMPDIFF`相对数据库当前时间验证正负，并在过期写入/读回的同一本地事务内阻止Worker抢先重领。5项定向离线测试、Python语法与diff检查通过；本次未重跑完整managed VM，`eb2c66e`历史证据仍保留当时V8事实。

## 2026-11-04 核销资金权威批查（已实现）

独立finance.redemption.read批查保留最新退款、任意历史成功退款和结算明细存在性的各自口径，单条SQL按原顺序返回1至100对引用。207项聚合（7项环境跳过）及8项专项通过；`3ee2e15`仅finance镜像10组VM门禁、旧版接口缺失及当前恢复后完整复验通过。真实SQL、三类批次/历史退款差异、Long精度/批量边界、原写凭据不能读及读凭据不能写、并发重放、运行OpenAPI、V8/跨库拒绝、七类夹具清零、23组件及其他八应用保持均通过。原29项操作不变，当前30项唯一操作。无DDL、新依赖或公开接口变化，独立目录权限验证且不覆盖旧环境；trade业务接线尚未实现，见[核销资金上下文](REDEMPTION_FINANCIAL_CONTEXT.md)。

## 运行基线（已实现）

`roamly-finance`是`payment_transaction`、退款、资金账本和结算事实的唯一写入服务。当前切片只建立可运行边界：Java 21、Spring Boot 4.0.8、Nacos、Seata 2.5.0客户端、MyBatis-Plus、独立MySQL/Flyway、Actuator、Prometheus、OpenTelemetry和Knife4j/OpenAPI。

数据源只允许使用`roamly_finance`和同名账号。应用只加载finance迁移目录，V1包含9张资金业务表，V2包含`undo_log`、`event_outbox`、`event_consumption`和`command_deduplication`。禁止读取trade订单表、product商品表或共享Mapper、Entity和数据库凭据。

运行基线提交时没有支付、退款、账本或结算业务端点，OpenAPI业务路径为空。Seata配置默认关闭，只有参与支付全局编排的部署才可显式启用；外部渠道调用仍必须在全局事务之外。

提交`8680cef`完成11项VM验收：应用健康、实际空业务OpenAPI、Knife4j、无支付命令、Gateway内部路径拒绝、独立表集、Flyway V1/V2、finance账号跨库拒绝、Nacos单实例、首次停机回滚和当前恢复、只读根/受限日志/唯一Gateway端口。9张业务表均为空，最终镜像为`sha256:2bead72594681219f0435e266e837745c303bec48426e4362b3ba288942ef70d`。运行基线标记“已实现”；finance整体仍因所有资金业务端点未迁移而保持“开发中”。

## 支付事实命令（已实现）

新增`POST /internal/v1/payments/captures`，只允许`roamly-trade`以`finance.payment.write`范围调用。Ed25519签名绑定精确路径、追踪、幂等键、可选XID和正文；nonce写finance自有`command_deduplication`，外部Bearer、查询串、错误方法、正文篡改和重复nonce均拒绝。HTTP继续使用字符串ID，不返回Entity或密钥。

命令以`caller + PAYMENT_CAPTURE + Idempotency-Key`去重并保存原回执。`MOCK_FAILURE`只追加FAILED支付事实，不写账本；`MOCK_SUCCESS`没有活动Seata XID时以`PAYMENT_GLOBAL_TRANSACTION_REQUIRED`失败关闭，有XID时在同一本地分支追加SUCCEEDED支付事实和唯一`PAYMENT_FROZEN/CREDIT`账本。已有完成事实的跨键重放还必须匹配冻结账本门店，缺失或错误门店不会被静默接受。V3生成列和唯一索引覆盖`SUCCEEDED/PARTIALLY_REFUNDED/REFUNDED`，阻止不同幂等键并发形成第二条完成生命周期。

本地infrastructure 33项（7项环境跳过）和finance 20项通过，依赖树确认Seata 2.5.0、MyBatis-Plus 3.5.17、Springdoc 3.0.3与Boot Validation 4.0.8均为单一受管版本。VM已完成签名门禁、失败事实、成功支付、冻结账本、完成生命周期唯一约束、三服务提交/回滚、实际OpenAPI、跨库拒绝、Nacos、夹具清理、支付版本间恢复和支付/延迟关单双向竞态；阶段15标记“已实现”。

首次VM启动在V3校验后因finance没有显式`IdentifierGenerator` Bean而按门禁失败，上一健康镜像已恢复。finance现与content、merchant和trade一致提供可覆盖的MyBatis-Plus默认雪花生成器，并增加独立装配测试。第二次运行因验收工具未识别Actuator的结构化JSON媒体类型而在业务请求前回退；修复后提交`8169154`完整通过。最终镜像为`sha256:b3e81827d4b0b5bac432c7daf9cfb18fcca0905edc89e3ff571ccba1822eed55`，证据见`docs/verification/finance-payment-capture.json`。

## 后续范围

阶段17的消费者退款申请、消费者查询、管理端只读工作台、人工审批/驳回、事务外渠道执行、租约恢复、结果回写和资金冲回均已完成VM验收，阶段17标记“已实现”。阶段18迁移账本查询、服务费和结算。支付成功公开响应继续只能在finance、trade和product全部提交后返回。

## 支付事实解析与幂等修正（已实现）

新增签名只读路径`GET /internal/v1/payments/orders/{orderId}/resolutions/{resolutionKey}`，只允许原trade服务身份访问，不接收外部Bearer、请求体、查询串或`Idempotency-Key`头。事务外第一次解析不带XID；订单行锁后的第二次解析必须携带格式合法且纳入Ed25519签名的当前XID，以关闭不同公开幂等键的并发窗口。Seata传输层可能追加同值XID头，接收端只把全部同值头视为一个逻辑XID，任意冲突值仍以403拒绝。它先读取当前订单和内部键的首次支付尝试，未命中再读取该订单唯一完成生命周期；未命中以`resolved=false`返回，不创建支付、账本、nonce以外的业务事实或命令回执。

`PAYMENT_CAPTURE`命令指纹现只绑定订单、用户、门店、金额和渠道，不再绑定Mock场景与客户端时间。原因是单体先按订单和幂等键返回首次事实：同一键第一次失败后，即使调用方把场景改成成功也必须继续返回失败。命令去重表仍保存首次完整回执；订单、用户、门店、金额或渠道不一致仍由指纹或支付事实兼容检查拒绝。finance本地回归现为19项，签名客户端真实HTTP测试已纳入clients 35项；远程实际OpenAPI和成功事务待验收。

第五次VM支付验收已越过服务发现、事务XID传播和签名门禁，但Seata 2.5.0的MySQL锁定查询解析器不能处理`JOIN ... FOR UPDATE`。finance因此把完成支付查询拆为：先单表锁定`payment_transaction`，命中后再在同一本地/全局事务读取唯一`PAYMENT_FROZEN/CREDIT`账本的门店。不同幂等键的串行化、完成支付唯一约束、账本缺失/门店不一致拒绝均不改变；仅调整SQL执行形态。失败验收已回滚并恢复上一镜像，修复待复验。

拆分后本地infrastructure 33项（7项环境跳过）和finance 20项通过，新增源码契约测试确保锁定方法不含JOIN并继续读取账本门店；无数据库迁移和HTTP契约变化。

第六次VM运行证明拆分SQL后成功支付、冻结账本、失败事实和注入回滚均已通过业务断言；末尾即时清理检查未通过，运行仍按门禁回退。第七次分类诊断确认finance、trade、product的undo及协调器branch/lock均为零，仅支付全局会话以回滚中状态保留约70秒后由Seata后台自然清除。验收改为最多等待120秒且仍要求六类行最终全零，不执行人工删除，正式通过仍以复跑证据为准。

提交`986402d`最终通过10组VM门禁，finance成功支付、唯一冻结账本、失败事实、同键与跨键解析、末端故障回滚、同键恢复、实际OpenAPI和事务技术表清理均已验证。最终finance镜像为`sha256:791cd30239c237b531233d05ce9dedcb896465b5daf5e876205a54265ce5bfba`，证据见`docs/verification/trade-payment.json`；本子项标记“已实现”。

## 核销收入与服务费命令（已实现）

finance已增加仅允许trade以独立`finance.redemption.write`范围调用的`POST /internal/v1/redemptions/recognitions`。命令强制携带活动Seata XID，以调用方、命令类型和内部幂等键固化回执；同键异业务指纹返回409。finance不读取trade库，金额、订单、券和门店ID均作为trade已锁定的不可变快照输入，只在自身库查询核销时点生效的门店费率，未命中则查询平台默认费率，仍未命中使用单体500基点默认值。

分摊保持单体口径：各金额整除总次数，余数只进入最后一次；服务费先按整券`max(0, sale-merchantSubsidy) * rate / 10000`计算再按次数分摊。本次商家毛收入为顾客实付加平台优惠，预计收入再扣服务费。每次核销追加两条账本，不覆盖历史分录。完整回归中finance 26项与clients 36项通过，覆盖XID门禁、默认/门店费率、首段/末段余数、非法次数和签名scope隔离。

VM以默认500基点和门店650基点分别复算单次券与三次券账本，末次准确承接整除余数；每次成功核销仅追加`REDEMPTION_RECOGNIZED/CREDIT`和`SERVICE_FEE_RECOGNIZED/DEBIT`两行。注入trade末端失败后，finance账本与命令回执和trade券状态一起由Seata回滚；同一预览随后可恢复成功。finance停机时trade失败关闭且不消耗预览，恢复后原请求成功。旧finance镜像回退及当前镜像恢复、真实OpenAPI、Gateway隔离和夹具清理均通过，最终finance镜像为`sha256:1198523632a60a8d14b7be1b1bc10000fcfcb8ccf65b59b80668961e40799b01`；证据见`docs/verification/trade-redemption-confirmation.json`。本命令标记“已实现”；撤销反向账本、退款/结算竞态、多实例竞争、强杀与断电仍未验证。

## 核销撤销反向账本命令（已实现）

新增同一`finance.redemption.write`最小范围下的`POST /internal/v1/redemptions/reversals`，强制要求活动Seata XID、精确路径、签名正文和内部幂等键。finance先锁定原核销毛收入与服务费账本，再校验不可变订单/券/门店ID、退款申请/执行状态和结算明细；任一事实缺失、退款中或已结算都返回稳定409，不能降级成功。

通过校验后只追加两条反向分录：商户核销收入以负金额`REDEMPTION_REVERSED/DEBIT`冲回，服务费以正金额`SERVICE_FEE_REVERSED/CREDIT`返还。金额、费率和计费基数均取原账本快照，不读取trade库或当前商品规则；命令回执继续由`command_deduplication`保存，同一核销使用确定性键，因此重复公开请求不会重复记账。

本地finance 29项、clients 37项及聚合编译通过，覆盖原账本反向、退款门禁、内部签名范围、控制器契约和重复命令基础规则。提交`879ffb8`在VM验证真实MySQL原账本锁、退款/结算状态门禁、等额正反分录、确定性重放、Seata跨库提交与末端故障回滚、finance停机恢复、实际OpenAPI、Gateway隔离、夹具清理和双服务跨版本恢复；最终finance镜像为`sha256:e763271b01d401e6d7417f626f72989b74780d565463d12afdfbcea9a8c9d25a`，证据见`docs/verification/trade-redemption-reversal.json`。本命令标记“已实现”；退款与结算服务实现时必须沿用“先锁核销账本事实，再推进退款或结算事实”的相同顺序，并补做真实并发竞态、多实例、强杀、断电和TLS验收。

## 消费者退款申请（已实现子项）

已本地实现原`POST /v1/users/me/vouchers/{voucherId}/refunds`与`POST /v1/users/me/refunds`。finance先在全局事务外调用identity校验当前消费者，再以10秒Seata事务调用trade预占券；trade回执通过ID集合、金额合计、用户、订单和自动审核状态的防御性校验后，finance在自身分支写`voucher_refund`、`voucher_refund_item`、`voucher_refund_attempt`和三类Outbox。相同公开幂等键与相同请求指纹返回首次退款，不同请求稳定409；订单、券、金额和规则不由finance重算。

V4将商品标题固化在finance退款历史中。申请成功当前只进入`REQUESTED/AUTO_APPROVED/WAITING_EXECUTION`并创建待执行尝试；`RefundStatusChanged`、`RefundExecutionRequested`和`REFUND_UPDATED`均先随XID保持未知，只有全局切面成功返回后标记提交。本地finance 35项及五模块307项聚合回归通过（基础组件7项环境跳过）。提交`e580b72`在VM完成23组检查：单券与订单退款、字符串ID、历史规则与金额快照、同键重放/异请求冲突、真实V4/V5、Seata双库提交和末端finance故障回滚、identity/trade停机失败闭合与原请求恢复、实际OpenAPI/Knife4j、跨库拒绝、技术表与夹具清零、上一四服务版本回退和当前恢复均通过。最终finance镜像为`sha256:4fea731adeaab085b6f5e6d33709d03dfdfb6b4ea53f4b26c52718148ae27ce5`，证据见`docs/verification/finance-refund-request.json`。申请子项标记“已实现”；RocketMQ发布、Worker数据库租约、事务外Mock/真实渠道调用、结果回写、重试、人工处理和资金冲回尚未实现，阶段17整体保持“开发中”。

## 消费者退款查询（已实现子项）

已本地实现原`GET /v1/users/me/refunds`、`GET /v1/users/me/refunds/{id}`和`GET /v1/users/me/refunds/{id}/timeline`。三个入口每次先通过identity权威会话确认当前消费者；列表只查询finance自有退款主从表，按`created_time DESC,id DESC`稳定分页并批量加载逐券明细，避免逐退款N+1。状态值与单体一致：忽略大小写但不修剪非空字符，只接受`REQUESTED/PROCESSING/SUCCEEDED/FAILED/REJECTED`。

详情和时间线以`id + user_id`共同过滤，不存在与越权统一返回`REFUND_NOT_FOUND`，不泄露事实是否存在。时间线只从退款事实和执行尝试投影申请、审核与渠道执行节点，按发生时间排序，不写业务表、不读取trade/product数据库，也不覆盖历史快照。HTTP ID继续使用字符串，溢出或非正ID返回`INVALID_ID`；分页约束保持`page>=1`和`1<=size<=100`。

本地聚合回归通过infrastructure 33项（7项环境跳过）、clients 38项、product 106项、trade 95项和finance 40项，共312项零失败；无依赖、配置或Flyway变化。提交`6bcec46`在VM完成11组检查：真实登录、稳定分页、状态过滤、详情与审核/执行时间线、归属隐藏、非法参数、业务事实零写入、identity停机失败闭合与恢复、实际OpenAPI/Knife4j、finance V4、跨库拒绝、夹具清零、上一finance版本回退和当前恢复均通过。最终镜像为`sha256:61ed35f07aaa2d58831e8de3bc877b2c3a9d934714bffd8af85e932c101f9102`，证据见`docs/verification/finance-refund-query.json`；三个查询接口及本子项标记“已实现”。

## 管理端退款只读工作台（已实现子项）

已本地实现原`GET /v1/admin/refunds`、`GET /v1/admin/refunds/{id}`和`GET /v1/admin/refunds/{id}/timeline`。每个请求通过独立`identity.admin.verify`服务身份实时校验管理员会话和`REFUND_MANAGE`权限，不直接信任Gateway或外部Bearer。列表保持单体的queue优先语义，并按审核/执行字段形成`PENDING_REVIEW`、`WAITING_EXECUTION`、`PROCESSING`（含`RETRY_WAITING`）、`FAILED`、`MANUAL_REQUIRED`、`PARTIAL_SUCCESS`、`SUCCESS`和`REJECTED`队列；未传queue时沿用退款状态过滤和稳定倒序分页。

详情与时间线允许具备权限的管理员查看任意退款，但不存在事实继续返回`REFUND_NOT_FOUND`。三条路径只读finance自有退款主从表和执行尝试，不调用trade/product投影，不写业务事实。路径ID由统一解析器处理，字母、非正数和溢出值均返回单体兼容的`INVALID_ID`，不会被通用参数校验改写错误码；该修正也同步覆盖已迁移的消费者详情与时间线。定向17项及补充3项Controller测试已通过，覆盖Bearer传播、权限、identity失败关闭、队列优先、字符串ID、分页及三条Controller契约。审核通过、驳回、失败重试和管理员创建退款不属于本子项。

VM使用新的`finance-identity-admin-v1`不可变身份，仅授予`identity.admin.verify`，不复用消费者校验或trade退款写入私钥。凭据只保存在远端0600文件中，Compose只引用文件路径。提交`3340db6`完成12组检查：九笔退款覆盖八个审核/执行队列、财务与非财务管理员权限、稳定分页、详情和时间线、非法过滤与字符串ID、identity停机失败闭合和恢复、业务事实零写入、实际OpenAPI/Knife4j、finance V4、跨库拒绝、夹具及nonce清零、上一identity/finance版本回退和当前恢复、只读根及唯一Gateway端口。最终finance镜像为`sha256:b760cf78803262d8a0dcc7729a4444e8cd1f35e840cd5cc48586ba73adc06b6d`，证据见`docs/verification/finance-admin-refund-query.json`；三个接口及本子项标记“已实现”，阶段17整体仍为“开发中”。

## 管理端退款审批与驳回（已实现子项）

已本地实现原`POST /v1/admin/refunds/{id}/approval`和`POST /v1/admin/refunds/{id}/rejection`。入口沿用每请求identity实时校验`REFUND_MANAGE`，驳回说明在HTTP边界限制为1至500字符。finance发起10秒Seata短事务，先按finance V5协调行串行同订单审核，再锁退款主事实；取得协调锁后，对其他活动退款使用`FOR UPDATE`当前读，避免默认可重复读沿用等待前旧快照。非`REQUESTED`或已有执行尝试的请求返回当前事实，保持单体重复决策语义。

首次有效审批调用trade最小审核命令，确认订单和券仍处于可审核状态，再原子推进`PROCESSING/MANUAL_APPROVED/WAITING_EXECUTION`、创建唯一渠道尝试，并写版本化`RefundStatusChanged`、`RefundExecutionRequested`和`REFUND_UPDATED` Outbox。驳回由trade恢复逐券状态并在需要时重算订单售后聚合，finance同步推进`REJECTED/NOT_STARTED`并把待执行明细置失败；驳回不产生渠道执行事件。合法128字符公开幂等键的内部trade/execute派生键受控在数据库128字符上限内。

六模块聚合回归223项通过，基础设施7项环境测试按设计跳过。提交`7f31ffe`的VM复验完成10组检查：真实Gateway审批/驳回、三条/两条版本化Outbox、末端finance失败后的双库回滚与原键恢复、同订单并发驳回最终汇总、实际OpenAPI、Gateway内部路径拒绝、V5与跨库拒绝、夹具清零、V4旧镜像回退和当前恢复均通过。证据见`docs/verification/finance-admin-refund-decision.json`；本子项标记“已实现”，但不代表渠道退款已执行。

## 退款渠道执行、结果事务与恢复（已实现）

执行尝试由finance数据库条件更新取得30秒租约，`voucher_refund_attempt.retry_count`只在实际领取时递增，表示真实渠道调用次数；退款主表的`voucher_refund.retry_count`只在渠道返回待定或可重试失败后更新，首次成功保持0。租约短事务提交后才调用Mock渠道，渠道固定使用`voucher_refund_attempt.idempotency_key`生成稳定退款单号；结果通过另一笔Seata事务回写，事务开始后再次锁尝试并校验`PROCESSING + lease_owner + lease_until > now`。这同时避免长事务占用连接和过期Worker覆盖新结果。

成功结果要求trade回执与退款ID、订单ID、结果、订单聚合状态和全额标志相互一致，再完成finance退款、逐券金额、支付状态及不可变冲回账本。可重试失败未耗尽时保留`PROCESSING/RETRY_WAITING`并设置10秒重试时间；第三次失败推进`FAILED/MANUAL_REQUIRED`和逐券失败，trade订单推进`REFUND_FAILED`，券仍保持`REFUNDING`。`PENDING`不会耗尽人工次数。结果Outbox只有全局提交明确返回后才可发布。

本地测试已覆盖过期租约、成功/等待/人工三条分支、事务编排顺序、固定Mock单号、Broker发送失败保留、Inbox重复再唤醒和非法生产者拒绝。退款消费者固定使用与RocketMQ订阅组及ACL完全一致的`roamly-finance-refund-consumer`组名，本地Inbox去重名称仍为`roamly-finance-refund-execution`，两者职责不混用。

提交`31a3d8c`在VM完成11组检查，覆盖四种Mock渠道结果、实际尝试与退款重试计数口径、过期租约恢复、Seata末端故障双库回滚与原键恢复、Broker中断期间Outbox保留及恢复、重复消息单Inbox/单结果/三账本、platform实时Inbox、专用ACL、实际OpenAPI、内部路径隔离、夹具清理和双服务跨版本恢复。最终trade与finance镜像分别为`sha256:a67c4d4af01e684871bce901552489a2c221f3c637712ade06b93d62ef0dfb63`和`sha256:6766179cbbfd3f67955e7120609fd77c81f60e54f7566e8719c1d23d22c1f79b`，证据见`docs/verification/finance-refund-execution.json`；本节标记“已实现”。毒消息死信查询/人工重放、进程强杀、断电、多实例争抢和TLS属于后续韧性验收。

## 管理端服务费与账本查询（已实现子项）

已本地迁移管理端服务费规则查询/更新、资金账本分页和平台资金总览四个原公开接口。入口统一实时校验`COMMISSION_MANAGE`；规则更新按作用域锁定最新行，校验版本后只追加新规则，并与幂等回执同事务提交。账本继续只读finance自有`fund_ledger_entry`，结果ID序列化为字符串，金额保持整数分。

该切片未新增依赖或Flyway，复用V1业务表和V2命令去重表。本地finance上游73项零失败。

首次VM启动在夹具前发现多构造器的Spring Boot 4注入歧义，已自动恢复上一健康镜像。运行构造器已显式标记`@Autowired`并由测试锁定。提交`7f43ff0`复跑完成11组VM检查，覆盖权限、规则默认值和参数、持久幂等、版本与真实并发、账本排序、资金汇总、identity故障关闭、实际OpenAPI、数据库边界、夹具清理、跨版本回滚与恢复、只读根和唯一Gateway端口。镜像ID为`sha256:7996069015cf740949fa9707f78752cdfbd3db7742905d8651b59c6facdff475`，证据见`docs/verification/finance-admin-ledger.json`。本子项已实现；商户资金、核销收入拆分和完整结算仍未实现，阶段18继续开发中。

## 商户累计资金与服务费政策（已实现子项）

已本地迁移商户资金摘要和当前服务费政策两条原公开接口。finance将原Bearer传给merchant权威会话，账号必须激活且绑定门店；客户端不能选择`shopId`。摘要只汇总finance自有账本，规则按门店、平台默认、500基点内建默认的顺序选择，响应字符串ID、费率文字、中文公式和时间字段保持单体契约。

无新增依赖和Flyway，finance继续V5。定向12项及完整infrastructure 33项（7项环境跳过）、clients 40项、finance 81项测试零失败。首次VM的非法未绑定账号夹具被数据库角色绑定约束拒绝，工具自动恢复旧版本；改用合法`VISITOR/NOT_APPLIED`状态后，`f944476`完成8组VM检查，覆盖专用`finance-merchant-session-v1`身份、两门店账本隔离、金额口径、规则优先级、认证与merchant故障关闭、实际OpenAPI、V4/V5边界、夹具清零、跨版本回滚恢复、只读根和唯一Gateway端口。镜像ID为`sha256:be4da55ec74dc667f36a39d810bef477456629c27fb04b25b0f98aaa5aca0da7`，证据见`docs/verification/finance-merchant-summary.json`；两条接口已实现。今日收银没有用不完整账本字段拼凑，而由下一小节的trade最小权威日汇总与finance退款事实组合完成。

## 商户自然日收银（已实现子项）

已本地迁移原`GET /v1/merchant/finance/today`及可选ISO日期参数。finance实时取得merchant权威门店后，使用独立`trade.finance-summary.read`身份调用trade精确内部路径；该身份不能调用退款写命令，退款写身份也不能读取日汇总。trade按`Asia/Shanghai`传入自然日的闭开区间聚合成功核销，保留单体的去重券数、正`use_count`、售价、双端补贴、实付、服务费、预计收入和`实付 + 平台补贴`核销额口径。

成功退款仍由finance从本域事实汇总：金额按每笔退款`approved_amount`优先、否则`amount`，逐券数按退款明细去重，查询不连接放大主单金额。净收款为预计收入减当日退款金额。V6只新增`voucher_refund(shop_id,processed_time,id)`索引；下游失败关闭为503，不以账本或缓存生成不完整成功响应。提交`27c6d29`已完成真实VM金额、次卡次数、多券退款防放大、双门店隔离、trade故障恢复、实际OpenAPI、V6与跨库拒绝、旧版本回退及当前恢复验证；证据见`docs/verification/finance-merchant-today.json`，本子项标记“已实现”。

## 结算批次查询（已实现子项）

已本地迁移`GET /v1/admin/settlements`、`GET /v1/admin/settlements/{id}`、`GET /v1/merchant/settlements`和`GET /v1/merchant/settlements/{id}`。管理员入口实时校验`SETTLEMENT_MANAGE`，商户入口实时取得活动账号的权威门店。列表保持`settlement_date,id`倒序和页码分页；商户详情使用`id + shop_id`单条SQL，跨店与缺失统一404。响应只投影`SettlementBatchVO`七个原字段，不返回数据库Entity、执行尝试或结算明细。

finance V7只增加`settlement_batch(settlement_date,id)`索引，商户查询复用既有门店日期唯一索引。路径ID保持单体`INVALID_ID`，分页保持`page>=1`、`1<=size<=100`；入口显式校验边界，避免验证代理缺失时放行非法值。本地infrastructure 33项（7项环境跳过）、clients 41项、finance 92项零失败。最终提交`757a6bc`完成9组VM检查，覆盖权限/激活/参数、稳定分页、七字段详情、双店隔离和跨店隐藏、identity/merchant故障恢复、实际OpenAPI、V7、跨库拒绝、业务事实零写入、夹具清理、V6回退与当前恢复、只读根和唯一Gateway端口。证据见`docs/verification/finance-settlement-query.json`，本子项标记“已实现”。重试由后续子项开发中，导出仍未实现。

## T+1结算生成与首次Mock执行（已实现子项）

生成任务固定使用北京时间，将结算日D映射到`[D-1 00:00,D 00:00)`。合资格账本类型和金额正负映射保持单体一致，明确排除支付冻结与退款主流水；按门店创建`PROCESSING`批次、不可变明细及`WAITING`首次尝试。门店/结算日唯一键防止重复批次，finance V8再以账本ID全局唯一防止同一分录进入不同批次，历史批次不被后续退款或重新执行覆盖。

首次执行复用退款Worker验证过的处理结构：短事务领取租约，携带固定`settlement:{shopId}:{date}`幂等键在事务外调用Mock，独立事务校验当前租约后更新批次和尝试并追加结算状态与实时Outbox。默认Mock成功保持原系统结果；失败明确落`FAILED`，等待后续公开重试能力创建新尝试，不能静默换键重复出款。源码、迁移契约及finance 102项回归通过。提交`0954537`的11组VM检查覆盖V8、任务定义、金额、重复任务、过期租约、Broker故障保留、原事件恢复、platform Inbox、夹具清零、V7镜像回退兼容与当前恢复；镜像为`sha256:88eebcbac1f55f6a27b3db8447b36ce71617bab365cddd36a255bcf576e2dd4f`。本子项标记“已实现”，重试由下一子项开发中，导出仍未实现。

## 结算失败重试（已实现子项）

已本地迁移管理端公开重试入口，实时鉴权后在短事务中锁定批次。新幂等键只允许`FAILED`批次创建新`WAITING`尝试并恢复为`PROCESSING`；同键同批次可在最终成功后安全重放，同键跨批次、成功批次新键和处理中批次新键分别稳定冲突。外部Mock继续在事务外由既有租约Worker执行，结果沿用不可变尝试、批次版本和结算Outbox，不新增数据结构。

为覆盖不同批次并发使用同一键的窗口，写入顺序固定为“尝试唯一键裁决，再推进失败批次”；数据库竞争败方不会留下`PROCESSING`半状态。首轮VM门禁证明唯一键失败后的普通查询仍可能读取事务旧快照，已改为锁定当前读观察提交赢家并自动回退旧镜像。单体同步修正了成功状态先于幂等重放以及跨批次键未校验的缺陷。完整本地回归为infrastructure 33项（7项环境跳过）、clients 41项、finance 110项，单体专项2项通过。提交`73eea70`后11组VM检查覆盖真实Gateway/OpenAPI、同键并发单赢家、败方无半状态、成功事件与platform Inbox、identity故障、V8/跨库边界、夹具清零和跨版本恢复；最终镜像为`sha256:048d90b178a562513b9cefce1f48d36f262437e58acf6a403d5761fba18c20dd`，证据见`docs/verification/finance-settlement-retry.json`。本子项标记“已实现”，结算导出仍未实现。

## finance自有资源同步导出（已实现子项）

单体的`POST /v1/admin/{resource}/export`同时读取多个业务域；微服务不能保留这种跨库实现。本切片先将`refunds`、`ledger`、`ledger-entries`、`ledger_entries`、`settlements`和`settlement`六条字面路径精确路由到finance，原通配路由继续由platform承接未迁移资源。finance只读本库退款、不可变账本和结算批次事实，分别实时校验`REFUND_MANAGE`、`COMMISSION_MANAGE`和`SETTLEMENT_MANAGE`，不从投影或其他服务数据库拼装资金数据。

XLSX保留单体列顺序、中文列名、整数分、字符串ID、媒体类型、下载文件名及10000行上限；别名请求继续返回包含原别名的文件名。查询读取10001行判定超限，输出前按ID稳定排序；文本以XML转义并阻止公式前缀执行。本地完整回归通过infrastructure 33项（7项环境跳过）、clients 41项、Gateway 5项和finance 115项，无Flyway或依赖变化。提交`0ebee56`完成10组VM检查，覆盖真实XLSX与三类事实、六个别名路径、权限、公式防护、10001行拒绝、identity故障、实际OpenAPI、V8/跨库隔离、夹具清零、双服务回退恢复和容器隔离；证据见`docs/verification/finance-export.json`。本子项已实现；merchant/product/trade/platform各自资源导出仍未实现。

# Support 微服务对齐记录

updatedAt: 2026-10-29
stage: 19
status: 已实现

## 边界

support独占写入八张`customer_service_*`业务表。用户、管理员、商户、订单、券、退款、核销、门店和媒体都只保存业务ID，并在执行权限或状态判断时通过所属服务的最小内部DTO读取；禁止跨库SQL、共享Mapper和共享Entity。

客服服务只能查询上下文，不能直接修改订单、券、退款、核销、账本或结算状态。需要业务动作时必须调用原编排服务的受限命令，并继续由trade或finance执行原权限、状态机和幂等门禁。

## 当前切片（已实现）

首个已验收切片只建立support独立运行基线：

- Boot 4应用、独立`roamly_support`数据源和V1/V2 Flyway校验；
- Nacos服务发现、readiness、Prometheus和OpenTelemetry运行入口；
- `/doc.html`、`/v3/api-docs`与稳定安全方案，禁用Swagger UI；
- VM工具验证空业务OpenAPI、精确表集、跨库拒绝、Nacos注册、容器隔离和首次部署回滚。

该基线不声明任何客服业务接口完成，不写业务表，不新增迁移，不创建临时凭据，也不开放主机端口。

VM已完成11项检查：服务与管理端健康、实际空业务OpenAPI、Knife4j、Swagger UI关闭、服务与Gateway内部路径404、13张精确自有表、V1/V2、八张业务表零行、support账号跨identity库1142拒绝、Nacos单健康实例、首次部署停止回滚、当前镜像恢复、只读根、受限日志和唯一Gateway `18080`。证据为`docs/verification/support-deployment.json`和`docs/openapi/support-deployed.json`。

## 消费者工单只读切片（已实现）

当前只迁移`GET /v1/users/me/customer-service/tickets`和`GET /v1/users/me/customer-service/tickets/{id}`。support使用独立签名密钥和唯一`identity.consumer.verify`权限调用identity会话接口，禁止直接读取identity数据库。列表保持`last_message_time,id`倒序且不内嵌消息；详情只返回最新20条`PUBLIC`消息并按ID正序展示，附件只包含`BOUND`状态且继续使用单体字段`contentPath`。越权与不存在统一返回`TICKET_NOT_FOUND`，identity不可用时503失败关闭。

本切片只读六张support自有表，不新增Flyway、不写已读游标、不修改业务事实，也不实现创建、回复、消息分页、关闭、重开和附件下载。VM已完成真实Gateway、归属与内部消息隔离、单体字段兼容、无登录及校验错误、identity停机503/恢复、数据库只读快照、实际OpenAPI、V1/V2、跨库拒绝、旧版回滚和当前版恢复共9组检查；证据为`docs/verification/support-consumer-read.json`、`docs/verification/support-deployment.json`和`docs/openapi/support-deployed.json`。

## 消费者公开消息游标（已实现）

当前迁移`GET /v1/users/me/customer-service/tickets/{id}/messages`。接口先做消费者会话和工单归属校验，再按单体语义处理互斥的`before_message_id`/`after_message_id`、1至100条限制、只公开`PUBLIC`消息和仅`BOUND`附件，结果始终按消息ID正序。非空结果在本地事务中推进消费者独立已读游标，唯一键冲突时用`GREATEST`保证并发请求只能前进不能倒退；该写入不跨服务、不改变工单或消息事实。

VM已完成最新页、before、after、空页、`hasMore`、单体`contentPath`、游标冲突、归属隐藏、无登录及非法参数、已读单调更新、未读数归零、identity停机恢复、实际OpenAPI、数据库边界、旧版回滚和当前版恢复共11组检查；证据为`docs/verification/support-consumer-messages.json`、`docs/verification/support-deployment.json`和`docs/openapi/support-deployed.json`。

首次发布文件写入因dev02磁盘被Docker构建缓存占满而中止，未启动support；仅清理可重建BuildKit缓存后恢复空间，未删除镜像、容器或数据卷。下一次健康启动后验证工具发现support容器尚未加入精确SSH回环白名单，按首次部署门禁停止服务；加入固定容器名并使用新Git SHA后完整复验通过。

## 消费者工单关闭与重开（已实现）

当前本地迁移`POST /v1/users/me/customer-service/tickets/{id}/closure`与`POST /v1/users/me/customer-service/tickets/{id}/reopening`。两个命令先用identity权威会话确定消费者，再在support本地短事务内以行锁和既有`version`条件更新本人申请工单；越权与不存在继续统一为`TICKET_NOT_FOUND`。

关闭只允许`OPEN`、`WAITING_CUSTOMER`、`WAITING_MERCHANT`、`WAITING_INTERNAL`和`RESOLVED`，进入`CLOSED`后清空等待时间并建立七天重开窗口。重开只允许`RESOLVED`或窗口未过期的`CLOSED`，按受理人是否存在恢复为`OPEN`或`CLAIMED`，清理解决/关闭/重开/等待时间并重置四小时SLA。重复命令继续按单体状态机返回409而不伪装幂等成功。

本切片不新增Flyway、不写其他服务事实、不使用Seata；聚合93项测试通过（7项环境跳过）。VM又完成14组检查，覆盖状态与时间窗口、重复命令、归属隐藏、同实例双请求并发单赢家、identity停机恢复、实际OpenAPI、V1/V2、跨库拒绝、夹具清理、上一版本回滚、当前恢复、只读根和唯一Gateway端口。第一次验收因已受理夹具未填写受理人而正确重开为`OPEN`，工具自动回滚；修正夹具后完整通过。证据为`docs/verification/support-consumer-lifecycle.json`。

## 消费者公开回复（已实现）

当前迁移`POST /v1/users/me/customer-service/tickets/{id}/messages`。消息、零至九个本人同工单有效临时附件绑定和工单版本推进共享support本地事务；任一附件冲突全部回滚。`WAITING_CUSTOMER/RESOLVED`仅在已有受理人时恢复`CLAIMED`，`OPEN/CLAIMED`保持状态，关闭及其他等待状态按单体错误拒绝。附件上传和对象读取仍未实现，不能据此声明完整附件链路可用。

聚合96项测试通过（7项环境跳过）。VM完成17组检查，包含真实附件成功绑定、第二个附件冲突导致消息/第一个附件/工单版本整单回滚、状态与输入门禁、同实例双请求不丢消息、identity停机恢复、实际OpenAPI、V1/V2、跨库拒绝、夹具清理、上一版本回滚、当前恢复和容器隔离。第一次执行仅因回滚基线断言落后而误报，业务门禁已通过且工具恢复旧镜像；修正后完整复验通过。证据为`docs/verification/support-consumer-reply.json`。

## 消费者工单创建（已实现）

已本地迁移`POST /v1/users/me/customer-service/tickets`。support先以identity权威会话确定消费者，再使用两个相互隔离的只读服务身份调用trade和finance：trade只返回订单、用户券、核销记录各自对应的订单ID，finance只返回退款对应的订单ID；两端都先按消费者归属隐藏不存在与越权资源。support只比较这些最小ID是否属于同一订单链路，不接收Entity、券码、金额或状态快照，也不读取其他服务数据库。

跨服务查询全部发生在support本地事务之前。权威校验通过后，support才在单库短事务中写入`customer_service_ticket`、可选首条`PUBLIC`消息，并原子绑定零至九个本人同工单且未过期的临时附件；类型、工单号、四小时SLA、字符串ID、首条消息类型、空描述附件拒绝、重复附件和错误码保持单体规则。完整聚合回归通过infrastructure 33项（7项环境跳过）、clients 43项、trade 117项、finance 119项和support 30项，共342项零失败。

提交`0c08961`完成26组VM检查：既有消费者工单回归、真实Gateway同链路创建、首条公开消息与空描述、关联资源越权隐藏、链路冲突、输入和附件门禁、附件绑定冲突导致工单/消息/绑定整单回滚、trade和finance分别停机503及恢复、无关联GENERAL创建不依赖交易服务、internal路径外部拒绝、三服务实际OpenAPI、support V1/V2和跨trade/finance库1142拒绝、夹具清理、三服务旧版回滚和当前恢复、只读根与唯一Gateway端口。两个调用身份分别只拥有`trade.support-context.read`和`finance.support-context.read`，私钥只保存在VM受限环境文件中。证据为`docs/verification/support-consumer-create.json`、`docs/verification/support-deployment.json`和`docs/openapi/support-deployed.json`。

附件上传接口尚未迁移，因此本切片只证明既有临时附件发生绑定冲突时会整体回滚；不能据此声明“创建时成功上传并绑定附件”的端到端链路已经可用。

## 商户工单列表与详情（已实现）

当前切片迁移`GET /v1/merchant/customer-service/tickets`和`GET /v1/merchant/customer-service/tickets/{id}`。support使用独立`merchant.session.verify`身份把外部商户Bearer交给merchant权威校验，只接受`ACTIVE`且门店正常营业的账号；权威摘要携带停用来源和门店状态，继续区分`MERCHANT_ACCOUNT_DISABLED`、`MERCHANT_SHOP_SUSPENDED`、`MERCHANT_SHOP_NOT_FOUND`与`MERCHANT_ACTIVATION_REQUIRED`。工单权限继续以`applicant_type=MERCHANT + applicant_id=merchantAccountId`为真源，不因同一门店而扩大到其他账号。

列表保持`last_message_time,id`倒序且不内嵌消息；详情只返回最新20条公开消息和已绑定附件，附件读取路径使用商户端公开前缀。提交`98039c5`完成27组VM检查，覆盖消费者全回归、真实签名身份和MySQL、同店账号隔离、极大页码、内部备注与临时附件隐藏、四类经营门禁、merchant停机503和恢复、实际OpenAPI、support V2/merchant V4、跨库1142拒绝、夹具清理、旧版回滚和当前恢复。证据见`docs/verification/support-merchant-read.json`；本子项标记“已实现”。

## 商户工单创建、消息游标与公开回复（已实现）

本地已迁移商户POST创建和消息GET/POST。support从merchant权威会话取得账号ID与门店ID，再使用既有最小权限签名身份调用trade/finance新增的商户上下文接口；两个权威服务只按门店校验资源并返回订单链路ID，support负责比较链路一致性，不接收交易Entity、券码、金额或状态快照。GENERAL且无关联资源的工单不调用trade/finance。

创建事务只写support自有工单、可选首条公开消息和商户临时附件绑定；消息游标按商户账号单调推进，回复保持单体`WAITING_MERCHANT/RESOLVED -> CLAIMED`受理门禁和附件整单回滚。359项本地聚合回归通过。提交`39a67d8`完成37项VM检查，覆盖真实Gateway与三库事实、跨店隐藏和同链路比较、同店不同账号隔离、公开消息游标、等待商户唤醒、附件冲突整单回滚、trade/finance分别停机失败关闭与恢复、运行OpenAPI、跨库拒绝、夹具清理及三服务跨版本恢复。发送端和接收端均以两条精确客服路径白名单复用原独立scope，没有放宽到通配内部调用。证据见`docs/verification/support-merchant-commands.json`；本子项标记“已实现”。

## 客服附件platform私有对象前置（已实现）

platform已在本地加入`/internal/v1/support-media/uploads`、`contents`和`deletions`三个精确POST路径，仅接受`roamly-support + platform.media.support`独立签名身份。保存和删除要求8至128字符幂等键，读取明确不接受幂等键；外部Authorization与`TX_XID`一律拒绝。图片校验保持单体10MB、格式、签名和尺寸规则，对象键确定为`customer-service/{ticketId}/{attachmentId}.{ext}`，读写失败稳定映射`OBJECT_STORAGE_UNAVAILABLE`。

platform不持有`customer_service_attachment`元数据，support仍负责工单归属、上传者、临时/绑定/删除状态、24小时过期和公开内容权限。本地6项聚焦测试及infrastructure 33项（7项环境跳过）、clients 45项、platform 89项（19项外部环境跳过）完整回归通过。提交`f92df08`完成9组VM检查，覆盖真实SeaweedFS逐字节写读删、确定性重放、输入门禁、存储停机503与恢复、运行OpenAPI和Gateway隔离；随后回退旧platform并恢复当前镜像后完整复验，唯一主机端口仍为Gateway 18080。证据见`docs/verification/support-media-object.json`。本platform前置标记“已实现”，support消费者/商户公开上传、读取和删除接口仍未实现，不能声明附件端到端可用。

## 消费者与商户公开附件（已实现）

support已本地实现消费者与商户各自的上传、内容读取和临时删除接口。所有命令先通过identity或merchant权威会话取得当前账号，再以`applicant_type + applicant_id`重新核对工单；上传对象成功后保存24小时临时元数据，数据库失败补偿删除对象。读取不会信任响应中的对象路径，而是从support元数据取得确定性对象键，并隐藏他人临时附件、已删除附件及绑定到`INTERNAL`消息的附件。删除只允许当前上传者的`TEMPORARY`记录，已绑定或越权统一按现有冲突/隐藏契约处理。

对象存储调用位于support本地事务外，未引入Seata；内容响应使用`Cache-Control: no-store`和UTF-8内联文件名。platform返回异常快照时，support只补偿符合当前工单和附件ID确定性白名单的对象键，避免误删非预期路径。8项聚焦测试以及infrastructure 33项（7项外部环境跳过）、clients 45项、support 53项完整回归通过，随后已完成真实对象往返、故障关闭、运行OpenAPI和跨版本恢复验证。

首次字段诊断发现临时期限因JVM与MySQL时区解释差异成为32小时。修复不改变表结构：附件插入和删除均改用support数据库时钟，24小时过期在单条SQL内生成，避免跨时区序列化改变业务规则。VM门禁继续只接受23至24小时的自然执行误差，不接受32小时。

提交`b796a93`最终完成11组VM检查并在恢复当前镜像后复跑完整附件链路。消费者和商户真实上传、读取、删除，公开/内部绑定可见性，非法图片零写入，platform停机503与恢复，实际六路径OpenAPI，support V2、跨库拒绝、夹具清理、上一版本回退、当前恢复、只读根和唯一Gateway端口全部通过。证据见`docs/verification/support-attachments.json`；消费者/商户公开附件标记“已实现”，管理端附件仍未迁移。

## 管理端客服只读工作台（已实现）

当前本地切片迁移管理端工单队列、详情和消息游标三个GET接口。每次请求使用独立`identity.admin.verify`服务身份向identity实时校验外部管理员Bearer及`CUSTOMER_SERVICE_READ`，不信任Gateway透传角色。队列固定支持`ALL`、`UNCLAIMED`、`MINE`、`SLA_BREACHED`、`HIGH_PRIORITY`和`REFUND`，并保持单体的状态、申请人、标签筛选及SLA/优先级排序。

管理员详情和消息可见`PUBLIC`、`INTERNAL`与系统消息，附件路径改用管理端前缀；消息列表只推进`ADMIN + adminId`独立游标，不影响消费者和商户游标。该切片不新增DDL，不包含认领、回复、状态、转交、标签、快捷回复或管理端附件命令。

提交`c07fbbf`完成12组VM检查：管理员认证与权限拒绝、六类队列和SLA优先级排序、状态/申请人/标签组合筛选、内部消息和管理端附件路径、before/after游标与`GREATEST`防回退、工单/消息/附件只读快照、identity停机503与恢复、实际OpenAPI/Knife4j、Gateway内部路径拒绝、support V2、跨identity库1142拒绝、上一identity/support版本回退、当前恢复及恢复后完整复验、只读根和唯一Gateway端口均通过。证据见`docs/verification/support-admin-query.json`；三个管理端只读接口标记“已实现”。

## 管理端认领、回复、内部备注和附件（已实现）

管理端新增`POST /v1/admin/customer-service/tickets/{id}/claim`、`messages`和`internal-notes`三个单体兼容命令。写操作实时要求`CUSTOMER_SERVICE_MANAGE`；认领使用带状态与空受理人条件的单条SQL，失败后继续区分404与`TICKET_ALREADY_CLAIMED`。公开回复要求已认领且当前为`CLAIMED`，按申请人进入`WAITING_CUSTOMER`或`WAITING_MERCHANT`；内部备注在非关闭状态下不修改主状态。只有当前受理人可回复，`PLATFORM_ADMIN`保留单体的代理权限。

管理端附件同步补齐上传、私有内容读取和临时删除：上传与删除沿用单体`CUSTOMER_SERVICE_READ`，临时附件只对本人可见可删，绑定后管理员可读取公开或内部消息附件。回复事务使用工单ID、上传者类型/ID、临时状态和有效期条件绑定零至九个附件，任一冲突使消息、已绑附件、工单版本和审计Outbox整单回滚。

单体的审计与工单同库，微服务不使用“业务提交后同步HTTP审计”，避免返回503后用户重试重复写消息。support在业务本地事务内追加`OperationAuditRecorded` Outbox，提交后以eventId作为platform幂等键投递；platform故障只增加投递尝试并延后重试，不改工单结果。受信范围固定为`platform.audit.support`，动作只包含认领、公开回复、内部备注和人工状态变更。

本地聚合回归共245项零失败，包含support 77项、platform 90项、clients 45项和infrastructure 33项（环境项按原规则跳过）。提交`42e2c55`最终完成14组VM检查：双管理员权限、并发认领单赢家、消费者/商户公开回复、内部备注、管理端附件、受理人限制与平台管理员代理、附件冲突整单回滚、审计恰好一次、platform停机保留原事件并恢复、实际OpenAPI、V2/V6、双向跨库拒绝、夹具清零、旧版回滚和当前恢复后完整复验。首次签名门禁正确发现调度链路与人为追踪上下文不一致；修复为优先复用当前调度链路后不再放宽签名或权限。证据见`docs/verification/support-admin-commands.json`；本子项标记“已实现”。

## 人工状态迁移（已实现）

微服务已补齐`PUT /v1/admin/customer-service/tickets/{id}/status`与单体固定迁移图。非开放工单只允许当前受理人或`PLATFORM_ADMIN`推进；状态、时间事实、版本、系统消息和审计Outbox同事务提交。platform仅新增`CUSTOMER_SERVICE_STATUS_CHANGED`审计白名单，不接受未迁移的转交动作。

同步修正单体与微服务的`OPEN -> CLAIMED`聚合缺陷：现在必须在工单锁内自动绑定当前管理员，避免已认领状态没有受理人。定向验证通过support 13项、platform 1项与单体客服10项；微服务聚合回归共249项零失败（support 81项、platform 90项、clients 45项、infrastructure 33项）。

`570c50c`完成16项VM检查，覆盖五条合法迁移、非法/越权/未知枚举、受理人绑定、等待/解决/关闭时间事实、系统消息、失败零Outbox、platform审计落库与停机恢复、OpenAPI、V2/V6、双向跨库拒绝、夹具清零、旧版回退和当前恢复。首次门禁发现support生产审计白名单遗漏新动作，事务正确回滚且自动恢复旧镜像；修复后不放宽未迁移转交动作。证据见`docs/verification/support-admin-commands.json`。

## 工单转交（已实现）

微服务已补齐转交命令和历史查询。support先用既有`identity.admin.verify`身份按ID确认目标管理员当前仍启用且角色为客服或平台管理员，远程校验不传播外部Bearer并严格位于本地事务外；停用、不存在和角色不符保持单体400，identity不可用失败关闭为503。工单锁内继续限制当前受理人，平台管理员可代理治理；未认领、相同受理人、已解决和已关闭工单不得转交，等待状态成功后统一回到`CLAIMED`。

工单受理人、状态、等待时间、版本，只追加的转交历史与系统消息，以及`CUSTOMER_SERVICE_TICKET_TRANSFERRED` Outbox同事务提交。历史查询实时要求读取权限并按创建时间、ID正序返回。无需新增DDL、服务scope或跨库读取；support 11项、platform 1项聚焦测试已通过，完整聚合回归共258项零失败（support 90项、platform 90项、clients 45项、infrastructure 33项）。

`1ee549c`完成19项VM检查，覆盖目标角色与启用状态、当前受理人与平台管理员代理、拒绝场景零写入、两条真实转交、等待状态归一、历史顺序、系统消息、identity停机事务前失败与恢复、platform审计、运行OpenAPI、V2/V6、双向跨库拒绝、夹具清零、旧版回退和当前恢复。首轮部署仅因测试夹具顺序破坏旧固定索引而失败并自动恢复旧镜像，修复验收工具后业务实现原样通过。证据见`docs/verification/support-admin-commands.json`。

## 工单标签（已实现）

微服务已补齐启用标签字典和工单标签完整替换。读取与写入分别实时要求`CUSTOMER_SERVICE_READ`和`CUSTOMER_SERVICE_MANAGE`；最多10个字符串ID，重复、非法、不存在或停用标签均在删除旧关系前失败，空集合明确清空全部标签。工单行锁串行化并发替换，请求顺序通过新关系ID保持。

标签关系和`CUSTOMER_SERVICE_TAGS_REPLACED` Outbox在support单库事务内提交，platform只放行该精确审计动作。保持单体既有语义：不推进工单版本、不改变状态和时间、不追加系统消息。无需新增DDL、服务身份scope、远程调用、跨库读取或分布式事务；完整聚合回归共264项零失败（support 96项、platform 90项、clients 45项、infrastructure 33项）。

`8bc9bb2`完成21项VM检查，覆盖权限、字典过滤、全部标签参数边界、失败前置回滚、请求顺序、清空、并发替换、创建管理员、版本不变、platform审计、运行OpenAPI、V2/V6、双向跨库拒绝、夹具清零、旧版回退和当前恢复。首次部署仅因回滚工具错误地继续禁止上一阶段已有转交路由而误报并自动恢复旧镜像，收窄为本次两个标签路由后业务实现原样通过。证据见`docs/verification/support-admin-commands.json`。

## 客服快捷回复（已实现）

微服务已补齐快捷回复列表、创建和删除三个接口。列表返回启用团队模板与当前管理员自己的启用个人模板；创建保留标题、内容去空格、范围大小写归一和默认排序100；删除继续软停用。普通客服只能维护个人模板，团队模板只允许平台管理员维护，个人模板也不能被其他管理员删除。

创建和删除均在support单库事务内把快捷回复事实与审计Outbox原子提交；删除先锁行再校验范围、所有者和启用状态。platform只为`CUSTOMER_SERVICE_QUICK_REPLY`对象接受创建、删除两个动作，工单对象不能借用这些动作。无需新增DDL、服务身份scope、跨库读取或分布式事务。完整聚合回归共273项零失败（support 104项、platform 91项、clients 45项、infrastructure 33项）。首轮VM门禁发现共享审计DTO仍拒绝新对象类型，业务事实成功而Outbox保持未确认，工具自动恢复旧镜像；`5df34e2`补齐精确对象枚举后完成24项检查，覆盖权限与可见性、业务字段、软删除、四条审计事实、platform停机恢复、运行OpenAPI、V2/V6、跨库拒绝、夹具清零、旧版回退和当前恢复。证据见`docs/verification/support-admin-commands.json`，本子项标记“已实现”。

## 客服SLA与空闲关闭（已实现）

微服务已加入`supportSlaRefresh`和`supportIdleClose`两个XXL-JOB处理器，不使用本地`@Scheduled`。前者保持单体每分钟刷新语义，只标记到期且未终结的工单；后者保持单体每小时关闭语义，只关闭已解决或等待消费者/商户且七天无活动的工单，同时写关闭时间、七天重开窗口和新版本。判断和时间写入全部在support本库单条SQL中完成，不把陈旧投影或应用时钟用于业务判断。

XXL-JOB配置默认关闭，启用时强制校验调度中心地址、共享令牌、执行器端口和日志目录；处理器通过既有OpenTelemetry任务追踪封装上报执行结果。本切片不新增DDL、公开接口、跨库SQL、Outbox或Seata；本地聚合测试187项零失败（7项环境测试跳过），依赖树固定`xxl-job-core 3.4.2`。

`8178abb`镜像完成12项最终门禁：两条任务的精确计划、路由、串行、超时与重试定义，单体状态和两种空闲时钟事实，重复执行不重复推进版本，执行器停机失败及恢复补做，V2与跨库拒绝，旧版无执行器、当前恢复后复验、夹具清零及容器隔离均通过。部署前后公开HTTP表面不变；另将运行OpenAPI与单体基线按方法和路径比较，35项客服操作无缺失、无额外项。证据见`docs/verification/support-sla.json`。

## 阶段19结论

单体35项客服HTTP操作已全部由support公开表面对齐；消费者、商户、管理员权限与状态机、八张业务表唯一写入、附件对象边界、本地审计Outbox恢复、已读游标、转交、标签、快捷回复及两项无人维护任务均完成本地和VM分项验收。阶段19标记“已实现”，不代表全项目阶段21的跨域零差异验收已经完成。

## 后续顺序

1. 在阶段20补齐客服实时刷新事件、统一观测与告警；
2. 在阶段21执行跨域全量行为、权限、并发和故障对比；
3. 在阶段22完成多实例、备份恢复、TLS与运维交付。

## 阶段20审计调度统一（已实现子项）

support复用现有执行器增加`supportAuditDelivery`，每5秒有限投递最多20条既有审计Outbox。任务保留原eventId、租约和platform幂等语义；首条事件需要重试时停止继续领取并向XXL-JOB报告失败。启用XXL-JOB后本地`@Scheduled`回退不再创建，执行器关闭时仍保留开发兼容路径。

本地聚合回归190项零失败，未改变35项客服HTTP操作、V2结构、权限、状态机或审计载荷。VM镜像`36c68d5`完成10组门禁：任务停用零领取、启用确认、platform中断失败与原事件保留、恢复后同eventId恰好一次审计、上一镜像拒绝新处理器、当前恢复复验及容器隔离均通过。证据见`docs/verification/support-audit-job.json`，本子项标记“已实现”。

## 未实现与风险

- 35项客服HTTP操作、管理端命令、审计恢复和SLA任务均已完成VM分项验收；
- 管理员登录域权威认证和当前读写权限已完成真实VM门禁；后续新命令仍须逐项验收；
- 跨域上下文的全量组合仍需在阶段21整体回归，不能以分项验收替代全项目零差异结论；
- 消费者、商户与管理端附件对象、公开接口和元数据事务均已VM验收；
- RocketMQ客服实时刷新和跨实例扇出；
- 进程强杀、断电、多实例竞争和TLS。

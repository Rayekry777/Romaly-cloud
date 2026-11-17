# Roamly Cloud 数据库结构与服务归属

2026-11-17阶段22备份恢复验收不新增DDL：当前MySQL逻辑备份在独立项目的新`mysql-data`卷恢复，九业务库Flyway仍为identity V3、merchant V5、platform V7、content V3、product V2、trade V6、finance V9、support V2、discovery V4，数据库、逐库表数与代表业务行数同备份源一致。XXL-JOB和Seata系统库一并恢复核对；当前业务卷未切换或删除。Redis、RocketMQ、SeaweedFS、Nacos和Grafana恢复卷均为独立新卷，不属于51张业务表，也不参与业务权威判断。证据见`docs/verification/backup-restore-final.json`与`operations-final.json`。

2026-11-17阶段21最终数据库边界验收完成且不新增DDL：九个业务库共51张唯一归属业务表、97张非Flyway表与源码声明精确一致；运行Flyway分别为identity V3、merchant V5、platform V7、content V3、product V2、trade V6、finance V9、support V2、discovery V4。九个服务账号逐一尝试读取其他业务库均返回MySQL 1142，源码跨服务边界扫描为0；索引、唯一约束、账本与结算不变量由对应领域运行证据绑定。证据见`docs/verification/database-boundaries.json`和`parity-final.json`。

2026-11-17客服附件缺失multipart字段的400对齐不新增或修改表、列、索引、外键、账号或Flyway；修复只发生在Support HTTP异常映射层。VM已对三登录域请求前后八张客服业务表逐表计数并确认零变化，回滚恢复也未执行结构降级或卷删除，证据见`docs/verification/support-multipart-parity.json`。

2026-11-17 Discovery最终复验仍不新增DDL：正式库继续为V4，Bootstrap来源中断保留并续用既有检查点runId，最终查询/Seata夹具和临时触发器均为0，仅保留Inbox防重事实。修复只改变只读代表券窗口排序表达式与部署门禁触发方式，不改变51表归属、跨库权限、索引或Flyway历史。

2026-11-16 Discovery来源重启的DNS恢复等待不涉及DDL或数据修复。三次网络失败均只留下既有XXL运行日志；精确业务/投影夹具已清零，Discovery仍为V4，未修改检查点结构、任务定义、业务事实或数据卷。

2026-11-16 Discovery Bootstrap改用认证手动触发不改变XXL或业务数据库结构。手动接口只提交既有jobId、空执行参数和空地址覆盖，运行结果仍写既有`xxl_job_log`；失败批次夹具清零，Discovery保持V4，未删除日志、业务数据或数据卷。

2026-11-16 Discovery Bootstrap来源重启重试修复不新增或修改表、列、索引、约束、账号或Flyway。验证器只重新设置既有XXL任务的下一触发时间，并且只接受网络不可达或连接拒绝作为有界重试条件；失败夹具已清零，Discovery仍为V4，上一运行版本已恢复。

2026-11-16 Discovery无关键词券摘要排序修复不新增或修改表、列、索引、约束、账号或Flyway。修复仅把查询中的MySQL位置常量`ORDER BY 0`替换为与单体等价的CASE表达式，继续只读Discovery自有`product_discovery_projection`，不把投影用于交易权威判断。

2026-11-16 Product Seata终态恢复调度统一不新增或修改业务表、技术表、列、索引、约束、账号或Flyway。新增能力只把既有`event_outbox.global_outcome=UNKNOWN`恢复从本地兼容轮询切换到XXL-JOB唤醒；恢复仍只写Product自有Outbox，XXL系统库任务定义不属于51张业务表，不能参与交易权威判断。

2026-11-16 Grafana新增Seata事务、消息投递信号和XXL-JOB失败面板不新增或修改业务表、技术表、Flyway、账号、索引或跨库权限。事务面板读取Prometheus，消息与任务面板读取Loki受限日志；任何面板数据都不参与库存、金额、权限、订单、券、退款、核销或结算判断。

2026-11-16 Seata失败事务恢复不新增或修改表、列、索引、约束、账号或Flyway。Discovery终验清理现在先核对协调库锁；专用恢复工具经Undo镜像、锁键和业务行空集共同校准后，在同一MySQL事务内精确删除1条Product Undo、3把锁、1个分支和1个`RollbackFailed`全局记录，未删除任何业务行。恢复后`global_table`、`branch_table`、`lock_table`及对应Product `undo_log`均为0，Seata重启前后协调库表集合和8条系统分布式锁不变。证据见`docs/verification/seata-failed-transaction-recovery.json`与`seata-runtime.json`。

2026-11-16 阶段17/18强杀恢复验收不新增或修改任何表、列、索引、约束、账号或Flyway。finance继续保持V9，退款与结算复用既有attempt租约、`retry_count`和渠道幂等键；进程在事务外Mock调用期间被`SIGKILL`后，数据库租约到期才允许新Worker领取，结果仍由既有lease token围栏和唯一约束防重。真实VM两类场景均为一次attempt、两次调用、单渠道结果；退款只追加既有三类冲回账本，结算只保留一个明细并追加两个结果Outbox，夹具清零。证据见`docs/verification/finance-fault-recovery.json`。此前文档中“强杀未验证”的阶段17/18结论已被本记录取代；真实渠道、整机断电、多主机和TLS不属于本期DDL或测试版验收范围。

结构基线为单体 ray-server/src/main/resources/schema-init.sql。本工程使用各服务独立 Flyway 迁移；9 个服务库已在隔离虚拟机验证当前历史：identity V3、merchant V5、platform V7、content V3、product V2、trade V6、finance V9、support V2、discovery V4。trade V6新增本服务独占的`product_global_commit_delivery`技术表，用于可靠重试全局事务成功后向product发送的明确提交证据；`cc19926`已完成正式V5→V6、独立空库V1→V6、旧应用前向兼容和5秒调度恢复验收。Discovery V4现已由`c08c4f8`、`08ba94b`和`ee8ceee`分别完成商品增量、门店增量与全量校准的真实事务、故障恢复和跨版本应用回滚验收；结构未降级。finance V9已由`0841f65`完成正式V8→V9及独立空库1..9迁移验证，仅归一租约元数据，没有表、列或索引变化。

2026-11-16 Discovery最终验收不新增DDL：继续使用V3的门店/商品投影与V4检查点结构。真实下单的Product Seata事件完成提交、回滚和UNKNOWN持久恢复，投影/Inbox事务边界及查询全量排序后分页通过；所有自有业务与投影夹具、临时触发器均清零，仅按策略保留Inbox防重事实。阶段13本期标记“已实现”；下方早期“开发中”段落保留为历史迁移记录，已由本段与`docs/verification/discovery-final.json`取代。

2026-11-10 Discovery V4全量Bootstrap运行验收完成（无新增DDL）：`discovery_projection_checkpoint`真实保留Product中断时的RUNNING游标和原runId并在恢复后完成，`shop_discovery_projection`与`product_discovery_projection`通过`bootstrap_run_id`和`projected_at`边界保护并发新投影、清理轮次前陈旧数据。真实55页门店与2页商品遍历、源非法行0、夹具0、正式Flyway仍为V1至V4；未修改迁移、清库、降级或删除卷。阶段13仍因人工消息故障注入、Seata商品分支、DLQ和阶段21未完成而开发中。

2026-11-10 Merchant V5门店发现版本已完成运行验收：`shop.discovery_version BIGINT UNSIGNED NOT NULL DEFAULT 0`从既有`shop.version`回填，回填显式保持`update_time`不变；之后只由入驻建店、治理和点评聚合成功事实递增，不参与管理端乐观锁。正式V4→V5和一次性空库V1→V5（14张表）均通过，临时库、账号、容器已删除。完整门店快照写入merchant既有`event_outbox`，discovery复用V2 `event_consumption`并写V3门店投影；本批不新增其他表、索引、跨库SQL、共享Entity或物理外键。旧Merchant在V5上健康回退，随后当前V5恢复；不执行结构降级。证据见`docs/verification/discovery-shop-events.json`。

updatedAt: 2026-11-16
baselineBusinessTables: 51

2026-11-16 Gateway与实时链路最终验收无数据库结构变化：限流只使用独立Redis DB4中的不透明摘要令牌桶；Gateway不持有任何业务库账号。管理SSE和商户WebSocket复用platform既有`event_consumption`去重事实，不新增或修改业务表、技术表、Flyway、索引、外键或跨库权限；验收身份与门店夹具按本轮精确ID清理，保留的Inbox行仅作为原eventId防重证据。

2026-11-10 Merchant V5回填门禁已在VM确认：`shop.discovery_version`独立于治理`version`，`discovery_version=version, update_time=update_time`未触发MySQL `ON UPDATE`误刷新；正式库Flyway历史精确为1..5，Discovery保持1..4，业务夹具和Outbox最终为0。完整bootstrap已由`ee8ceee`完成，人工乱序/重复与效果失败注入已由`af55ce9`完成；阶段13仍因Seata商品分支、定制DLQ/重放、断电、多执行器、多Broker、TLS及阶段21未完成而开发中，不把子能力验收扩大为全量发现业务完成。

2026-11-05 Discovery V4商品增量运行验收已实现（无新增DDL）：product继续复用V2 `event_outbox`，discovery复用V2 `event_consumption`并写V3 `product_discovery_projection`，V4 `bootstrap_run_id`在实时事件写入时保持NULL。真实Product V1/V2和Discovery V1至V4历史全部成功，双账号跨库读取返回1142；重复eventId、版本/发生时间栅栏和投影效果失败与Inbox同事务回滚通过。业务、投影和Outbox夹具均清零，仅保留9条Discovery及5条platform审计Inbox防重事实，数据库未清理、降级或删除卷。该段为商品子能力当日记录；Merchant V5与门店事件已由后续`08ba94b`完成运行验收，阶段13仍因完整bootstrap及全量对齐范围未完成而开发中。

2026-11-05 Discovery首次部署结构前进至V4、业务验收仍开发中：V3创建门店/商品投影与检查点，V4增加bootstrap轮次、游标、状态和清理索引；当前六张discovery事实/投影表均为0行。应用启动在业务夹具前因`ShopDiscoveryService`构造器选择失败，故没有发布指针或运行容器；源码已显式标注生产注入构造器并通过本地Spring上下文测试，尚待重新部署。没有修改已执行迁移、repair、清库或删除卷。

2026-11-05三项退款写入口及锁序修复已实现（无结构变化）：finance复用V5 `refund_order_decision_guard`、V2 `command_deduplication/event_outbox/event_consumption`及V1退款/逐券/执行尝试；trade复用V5既有订单、券与退款规则快照。有效订单先锁finance守卫，再进入任何命令去重写入及trade订单/券锁，管理员审核同序；非法order仍经过原去重等待/重放，不插入负order守卫。`eb2c66e`10组VM门禁确认同订单消费者/管理员退款双成功、死锁指标1→1、Seata末端回滚/同键恢复、四依赖与MQ恢复、原attempt/渠道键及唯一租约、双向跨库1142、旧镜像合同回滚和当前恢复，全部夹具及限定nonce归零。trade/finance实际OpenAPI各37项，23组件健康且唯一Gateway 18080；该批finance为V8、trade为V5，无表/列/索引/账号/授权/Flyway变更；当前finance已由后续V9数据归一迁移升级，见下节。证据见`docs/verification/managed-refund-writes.json`。

2026-11-05资金绝对时间租约P1专项已实现并完成运行验收：`voucher_refund_attempt.lease_until`与`settlement_attempt.lease_until`继续使用既有MySQL `TIMESTAMP`，不改变列型或索引。领取截止时间、到期扫描、重领条件、结果有效门禁和FAILED人工重试门禁全部使用MySQL `CURRENT_TIMESTAMP(6)`；锁定查询投影`lease_active`布尔，Java不再比较租约的`LocalDateTime`。FAILED人工重试会锁定全部attempt并按`created_time,id`读取：成功、等待、重试等待、有效处理中、未知状态和任何含`PROCESSING`的多attempt历史均409；全部为`MANUAL_REQUIRED/FAILED`时只复用最早行及原渠道键；单行`PROCESSING`仅在数据库判定租约过期时可重置。重置DML的WHERE同样只允许失败终态或数据库已过期的处理中行。finance V9不新增表列，只在单实例升级时按Worker固定最大300秒硬上限，将异常超远未来的`PROCESSING`旧租约收口到数据库当前时间，并清除`WAITING/RETRY_WAITING`残留owner/lease；不更新`status`、`retry_count`、`next_retry_at`或资金事实。迁移契约及37项聚焦测试通过后，`0841f65`8组VM门禁完成真实V8→V9及独立空库1..9（15表）。迁移前真实两表PROCESSING/超远未来/等待残留均0；种入12行严格owned夹具后，V9将2条超远未来租约到期、清除4条等待态残留，状态/金额/键/次数/next_retry_at不变。退款和结算SQL实测均为配置30秒、剩余29秒；UTC/+08会话一致、有效未来保护、过期可领取、旧owner拒绝与两连接单赢家通过。finance仍只有原15张表（含Flyway），跨trade读取1142；夹具、临时库和临时账号均0，当前三任务/消费恢复。证据见`docs/verification/finance-execution-lease-clock.json`；阶段17/18因真实渠道、强杀及完整运行验收继续开发中。

V9属于需维护窗口执行的单实例安全过渡，已按本轮流程执行：先暂停三项XXL任务、停旧finance、确认消费离线、Nacos实例0/Gateway503及无在途事务，再启动任务/消费/生产/Nacos/Seata均关闭的新镜像。旧应用不得在V9上作为主服务或Worker运行；本轮仅离线network-none且从未启动的制品检查，不声明旧Worker回滚成功。当前镜像与清理复核后已恢复原任务/消费；失败恢复只允许新静默镜像或停finance，不能修改已执行迁移。`next_retry_at`与其他业务时间字段的时区语义未在本租约专项内验证。

2026-11-05剩余接口开发开始：discovery V3源码新增`shop_discovery_projection`、`product_discovery_projection`和`discovery_projection_checkpoint`；V4为两张投影增加`bootstrap_run_id`和清理索引，为检查点增加`run_id/cursor_id/run_state/started_at/completed_at`，支持分页提交、失败续跑、CAS栅栏及完整轮次后安全删除源端已不存在数据。商品增量链路不再新增DDL：product和discovery分别复用V2 `event_outbox/event_consumption`，商品投影写入V3表；库存、返还和销量分支事件保存Seata XID，只有trade明确成功回调或TC明确终态才解析，模糊状态保持UNKNOWN。结构/服务测试通过，真实MySQL集成测试已编写；后续`c08c4f8`已在VM完成Discovery V4和非Seata商品增量运行验收，Seata XID分支仍未验证。三项退款写入口复用finance V8与trade V5既有表，本批没有资金DDL；消费者单券在事务外只读解析不可变order_id，写事务统一先锁finance既有`refund_order_decision_guard`再锁trade订单/券，不新增表、列、索引、跨库SQL或跨库权限。三项写入口已由`eb2c66e`完成真实锁序并发、Seata回滚和跨库1142验收；绝对租约专项已完成V9运行验收，完整运行韧性验证继续开发中。

2026-11-05售后查询与头像批次已实现：商户售后四个GET只读finance的voucher_refund、voucher_refund_item、voucher_refund_attempt，并通过最小内部HTTP读取merchant、trade、product权威事实；VM确认finance V8、merchant V4、trade V5、product V2历史不变，四账号跨库读取均为1142，查询前后事实不变且夹具清零。头像迁移identity V3 `user_avatar_change`保存操作意图、阶段、lease token/到期栅栏及单用户唯一活动操作；platform V7 `media_user_avatar_binding`保存操作历史、原过期时间、单用户唯一PREPARED及取消墓碑。VM已完成现有库V2→V3与V6→V7前向迁移、阶段CHECK/生成列唯一约束/恢复索引、两个账号双向跨库1142、两连接租约单赢家、旧镜像在新结构上健康回退和当前恢复；两表均为本服务技术状态，不建立跨库外键，夹具清零后仅保留有效Flyway历史和正式XXL任务。

2026-11-05五接口并行批次已实现且无结构变化：trade仅窄更新自有voucher_redemption.merchant_note并在同一本地事务追加event_outbox；identity仅更新已有user_profile.current_city_code，merchant权威读取city活动状态；content只读follow/post统计；公开门店由merchant读取shop/city/district并按shop.type_id筛选，product只返回商品适用门店ID。VM确认identity V2、content V3、merchant V4、product V2、trade V5、platform V6历史均未变化，相关服务账号跨库读取仍返回1142；三个验收脚本均完成自身业务夹具与会话清理，资料链路限定nonce剩余0。未新增Flyway、表、列、索引、账号授权、跨库Join或共享Mapper，运行证据见`docs/verification/redemption-note.json`、`public-shops.json`和`identity-profile-city.json`。

此前设计的三项售后写命令现已实现并通过VM，复用finance V8/trade V5，不新增迁移；稳定渠道键、历史双金额口径及原attempt复用已验证。最新运行结构为identity V3/platform V7，设计来源保留`docs/NEXT_IDENTITY_ALIGNMENT.md`与`docs/NEXT_REFUND_ALIGNMENT.md`，实现与限制以`docs/MANAGED_REFUND_WRITES.md`及本次证据为准。

2026-11-04核销查询四GET已实现：trade只读自有voucher_redemption、user_voucher、voucher_order；finance退款/结算通过独立内部HTTP批查，不跨库Join。历史use_count与金额快照不重算，列表筛选先于COUNT/分页，每批100条按redeemed_time/id双键游标及既有NOT NULL约束推进，不为HTTP持有长事务或锁。VM已验证123候选跨批筛选/计数/分页、逐请求事实只读、不触发券到期/二维码/Outbox、夹具清零、V5/V8及双向跨库1142拒绝；旧版回退与当前恢复完整复验通过。无DDL、表、列、索引、账号或跨库授权变化，安全nonce保持原生命周期，证据见`docs/verification/redemption-queries.json`。

2026-11-04核销资金上下文已实现：finance单条SELECT只读voucher_refund、voucher_refund_item、fund_ledger_entry和settlement_item，JSON_TABLE按字符串Long展开有限引用，窗口函数分别计算最新ID退款与任意历史成功；结算按精确核销账本事件是否存在明细判断。VM验证最新ID优先于创建时间、兼容列不参与关联、三类批次状态不影响存在性、100项和Long精度、查询前后业务事实不变及七类夹具清零。仅复用V2 command_deduplication技术nonce，真实并发同nonce一成功一拒绝，保留正常到期清理；无DDL、账号或跨库授权变化，finance保持V8、跨trade读取1142，旧版回退与当前恢复复验通过，见`docs/verification/redemption-financial-context.json`。

2026-11-04商户核销收入明细已实现：只按核销ID与merchant权威shop_id读取trade `voucher_redemption`八项冻结金额，不连接或重算finance账本/退款/结算；merchant只读账号/门店并按原规则注销失效Redis会话。VM逐请求比对六类事实不变，确认撤销、零值、大金额及缺失当前订单/用户券关联时仍返回原快照，旧版回退/当前恢复复验通过，七类夹具清零。无表、列、索引、Flyway或跨库授权变化，merchant V4/trade V5及跨库1142保持；证据见`docs/verification/merchant-redemption-income.json`。安全nonce保留原生命周期。

2026-11-04商户订单查询已实现：trade只按merchant权威shop_id读取`voucher_order`，merchant只读自身账号和门店确认经营状态与ORDER_READ；停用时按单体注销当前Redis会话。VM逐请求比对订单、券、核销、Outbox、账号和门店事实不变；原CHECK继续拒绝非法ACTIVE租户空绑定，夹具合法维护账号/门店停用字段。无新表、字段、索引、Flyway或跨库授权，merchant V4/trade V5保持，trade跨merchant读取仍为1142；七类夹具清零、旧版回退和当前恢复复验通过。证据见`docs/verification/merchant-orders.json`，安全nonce保留原生命周期，不按测试前后差集删除。

2026-11-04消费者券包查询已实现：仅复用trade V5 `user_voucher`，本人`UNUSED + expire_time IS NOT NULL + expire_time<=NOW()`条件更新触发原有update_time自动维护；其余券事实、核销、二维码、Outbox与其他所有者数据不写入。VM逐请求事实比对验证过期集合、NOW等值边界、其他状态/其他用户不变及展示依赖故障后本地更新保留；列表先按归属/状态过滤再COUNT/分页。无新表、字段、索引、Flyway、账号、授权或跨库SQL，V2/V4/V5保持，旧镜像回退与当前恢复复验通过，八类业务夹具清零；安全Nonce保留正常生命周期。证据见`docs/verification/consumer-vouchers.json`。

2026-11-03消费者主动取消已实现：trade仅更新`voucher_order.status/update_time`及V2 Outbox，product既有签名命令独占库存与防重回执。VM验证末端Outbox注入失败后product库存/版本和命令回执一起补偿，重试仅返还一次；支付及真实XXL-JOB关单的双向裁决无混合券/资金/库存事实。无新表、列、索引、外键、账号或跨库SQL，V5/V2/V8保持，原调度恢复、验收临时触发器已清理，十类业务/命令夹具清零。旧镜像健康回退及当前恢复复验通过，证据见`docs/verification/consumer-order-cancel.json`；安全防重放nonce保留既有生命周期，不按测试前后差集删除。

2026-11-03消费者订单详情已实现：仅按`id+user_id`读取trade `voucher_order`，再按`order_id`和`sequence_no`读取`user_voucher`；product和merchant各自只读当前摘要。VM已验证查询前后订单、券、商品、门店、二维码和所属Outbox事实不变，五种券状态不自动过期，各券关联独立，V2/V4/V5及跨库1142拒绝保持。无DDL、共享Entity或账号授权变化，三依赖故障和旧版回退/当前恢复复验通过，七类夹具全部清零；证据见`docs/verification/consumer-order-detail.json`。

2026-11-03消费者订单列表已实现：只读trade `voucher_order`，按`user_id`及交易/售后状态取候选，product只读自身`voucher_product`返回最小展示摘要。匹配ID以参数JSON数组在trade查询中展开为关系，不创建业务表、投影、索引、跨库SQL或共享Entity。VM已验证102候选跨批筛选后COUNT/分页、两库逐请求业务事实不变、补贴/来源快照不改写、V2/V5、trade跨product库1142拒绝与三类夹具清零。原镜像回退及当前恢复复验通过，技术防重放继续复用V2，未执行DDL；证据见`docs/verification/consumer-orders.json`。

2026-11-03管理端订单详情已实现：trade只按主键读取`voucher_order`；product只按主键读取`voucher_product`；merchant只按主键读取`shop`。跨域仅返回最小摘要，沿用既有防重放技术存储，不跨库Join或共享Entity。VM已逐请求比对三库业务事实不变，验证当前摘要变化不覆盖订单历史、删除关联的空展示与三库夹具清零；trade跨identity读取继续返回1142。无Flyway、表、列、索引、账号与授权变化，merchant V4/product V2/trade V5保持不变；三服务旧镜像在原结构上回退及当前恢复复验通过。证据见`docs/verification/trade-admin-order-detail.json`。

2026-11-03管理端订单列表已实现：只读trade V5既有`voucher_order`，状态参数化过滤，按`create_time DESC,id DESC`排序；不查询product、merchant、finance或identity数据库，鉴权通过既有内部HTTP。无新增表、列、索引、外键或Flyway。VM已逐字段确认查询前后订单事实不变、V5不变、trade账号跨identity库1142拒绝、全部订单和管理员夹具清零，旧版回退/当前恢复后复验通过。证据见`docs/verification/trade-admin-orders.json`。

2026-11-03重启恢复验收工具只读取容器状态、发布清单与HTTP文档，不访问或修改业务/调度数据库，不新增迁移、表、字段、索引和账号；现有九库V2至V8版本保持不变。本门禁不证明资金不变量、全量业务对齐或断电恢复。
migrationStrategy: independent-database-per-service
physicalForeignKeys: false

2026-09-26 RocketMQ测试部署：新增独立消息存储及日志Docker卷，不新增数据库表、不改变51业务表归属或Flyway V2；本阶段不领取或修改历史Outbox/Inbox。
businessId: Long internally, string over HTTP
money: integer cents
rate: basis points

## 全局规则

- 每张业务表只由一个服务写入；跨服务关系通过业务 ID、内部接口和领域事件维护。
- 不声明跨库物理外键。服务数据库账号没有其他服务库的读写权限。
- 订单、支付、退款、券、账本、核销、结算和审计保留追加式事实与版本控制。
- 单体 schema-init.sql 仅作结构比对输入，禁止在新工程或虚拟机直接运行。

## 服务数据库和表归属

| 数据库 | 服务 | 可写业务表 |
|---|---|---|
| roamly_identity | identity | user、user_profile、admin_user |
| roamly_merchant | merchant | merchant_account、merchant_application、merchant_staff_invitation、city、district、shop、shop_type、shop_review、shop_review_media |
| roamly_platform | platform | media_asset、business_media_asset、operation_audit_log；V3增加点评媒体恢复状态表，V4增加经营媒体全局清理索引，V5增加动态媒体恢复状态表，V6增加团购商品媒体恢复状态表，V7增加用户头像绑定恢复状态 |
| roamly_content | content | content_section、section_follow、post、post_media、post_like、post_comment、post_comment_like、follow |
| roamly_product | product | voucher_product、voucher_package_item、voucher_product_detail、voucher_product_tag、voucher_product_cash_rule、voucher_product_discount_rule、voucher_product_multi_use_rule |
| roamly_trade | trade | voucher_order、user_voucher、user_voucher_qr_code、voucher_redemption；V3增加过期订单扫描复合索引，V4增加核销预览令牌唯一约束，V5增加发券时退款规则快照；V6仅增加product全局提交回调技术投递表 |
| roamly_finance | finance | payment_transaction、voucher_refund、voucher_refund_item、voucher_refund_attempt、commission_rule、fund_ledger_entry、settlement_batch、settlement_item、settlement_attempt；V3增加完成支付生命周期的订单唯一约束，V4增加退款商品标题快照，V5增加同订单退款审核协调表，V6增加商户自然日退款查询索引，V7增加结算批次稳定分页索引，V8增加账本分录全局结算唯一约束；V9只规范旧租约数据，不新增表列索引；`0841f65`已完成正式V8→V9及空库迁移，当前VM为V9 |
| roamly_support | support | customer_service_ticket、customer_service_message、customer_service_attachment、customer_service_read_cursor、customer_service_tag、customer_service_ticket_tag、customer_service_transfer、customer_service_quick_reply |
| roamly_discovery | discovery | shop_discovery_projection、product_discovery_projection、discovery_projection_checkpoint |

## 逻辑关系与访问边界

| 关系 | 权威服务 | 其他服务获得方式 |
|---|---|---|
| 用户与资料 | identity | 内部受控用户摘要 |
| 商户、门店、地域与分类 | merchant | 门店状态与范围内部查询；事件投影 |
| 商品、规则、库存与补贴 | product | 可购快照、库存命令、商品事件 |
| 订单、券、二维码、核销 | trade | 订单与券上下文、资格校验、状态命令 |
| 支付、退款、账本和结算 | finance | 资金上下文、退款结算命令、状态事件 |
| 媒体、审计和实时连接 | platform | 文件授权、审计与刷新事件 |
| 内容互动 | content | 内容事件与受控摘要 |
| 客服上下文 | support | identity、merchant、trade、finance 的最小查询接口 |

## 每服务技术表

| 表 | 用途 | 关键约束 |
|---|---|---|
| undo_log | Seata AT 回滚 | Seata 管理 |
| event_outbox | 全局提交后可靠发布事件 | event_id 唯一；状态、重试、聚合版本索引 |
| event_consumption | 消息消费去重 | event_id 与 consumer_name 唯一 |
| command_deduplication | 内部命令幂等 | caller_service、命令类型、幂等键唯一 |

platform自V3起另有`media_review_binding_state`，仅保存点评媒体跨服务操作的恢复状态；V5增加`media_post_binding_state`，仅保存动态媒体准备、提交与回滚快照；V6新增`business_media_voucher_binding_state`，保存商品媒体前后集合、操作ID和`PREPARED/COMMITTED/ROLLED_BACK`恢复状态。三表都不是业务事实表，均由platform独占写入；V6已在VM完成前向迁移、真实状态转换、夹具清理及旧V5应用回退保持性验收。

finance自V5起另有`refund_order_decision_guard`，只用于同订单退款审核串行协调，不是退款业务事实表，由finance独占写入。trade V6新增`product_global_commit_delivery`，只保存XID、来源事件ID、投递状态、数据库时钟租约、重试次数和失败类型；它不保存或改写订单、库存、券和资金事实，不以TC的`Finished`推断成功。服务专用技术表的机器可读白名单见`docs/service-technical-tables.json`。当前九库合计51张业务事实表、36张通用技术表、7张服务专用技术表和3张Discovery投影表，共97张非Flyway表；九库运行态与源码完全一致，九个业务账号跨库读取均返回1142。

## 演进状态

2026-11-17 九服务最终数据库门禁已完成：identity V3、merchant V5、platform V7、content V3、product V2、trade V6、finance V9、support V2、discovery V4分别使用独立随机最小权限账号，从九个精确命名的空数据库运行真实Flyway并执行`validate`；每库完整表集、最新成功版本和跨生产外库1142拒绝均通过。九个临时数据库与账号已在`finally`中定向删除，现有业务库与数据卷未修改。当前运行库同时复验51张业务表唯一归属、97张非Flyway表、全部成功迁移及九账号跨库拒绝，证据见`docs/verification/flyway-empty-databases.json`和`database-boundaries.json`。

2026-11-16 trade V6已实现并完成VM验收：下单、关单和支付分支在写对应Outbox的同一Seata分支事务内登记`product_global_commit_delivery`；全局回滚删除该行，全局提交后该行才可见，从而避免“提交成功但进程尚未来得及登记回调”的空窗。正常返回后trade按XID解析自身Outbox并尝试同步投递；失败保留同一XID，由`tradeProductGlobalCommitDelivery`使用数据库当前时间、5至300秒租约、`FOR UPDATE SKIP LOCKED`和lease token有限重试。恢复扫描只从`OrderCreated/OrderClosed/PaymentSucceeded`且`global_outcome=COMMITTED`的trade事件补齐兼容数据，不读取Seata系统库、不把`Finished`解释为提交，也不改变公开接口、订单状态机或Product事件ID。正式V5→V6、空库V1→V6、双Worker单赢家、Product停机/恢复、同XID重试、历史积压收敛和旧应用在V6结构上的前向兼容均已通过，证据见`docs/verification/trade-global-commit.json`。

| 阶段 | 数据演进 | 状态 |
|---|---|---|
| 1 | 完成单体 51 表归属；未创建任何服务数据库 | 已实现 |
| 4 | 独立 MySQL/Redis、9 库9账号、51表 V1 与索引 | 已实现 |
| 6 | Seata undo与事件技术表V2迁移；全局事务与Broker适配另验收 | 已实现 |
| 8-19 | 服务数据演进及独立开发种子 | 已实现（本期测试版；九库当前Flyway与51表唯一归属完成运行核对） |
| 21 | 结构、索引、逻辑关系和资金不变量全量对齐 | 已实现（九库97张非Flyway表、九账号跨库1142、并发与资金证据完成最终绑定） |

2026-10-27阶段19首个support运行基线不新增DDL：服务仍只拥有V1的八张`customer_service_*`业务表和V2四张通用技术表，Flyway启用`clean-disabled`和迁移校验。VM已核对八张业务表均为零行、V1/V2历史成功、support账号读取identity库返回1142，并完成首次部署停止回滚与当前恢复。当前服务只建立独立数据源、健康、OpenAPI/Knife4j与Nacos运行入口，不读写任何客服事实；公开客服接口仍为“未实现”，待按内部最小DTO逐项迁移。

2026-10-27阶段19消费者工单只读切片不新增DDL：列表和详情只查询support自有的`customer_service_ticket`、`customer_service_message`、`customer_service_attachment`、`customer_service_read_cursor`、`customer_service_tag`和`customer_service_ticket_tag`，申请人身份由identity最小会话接口权威确认；不得跨库SQL，也不推进已读游标或修改任何业务事实。VM已验证V1/V2保持不变、support账号跨identity库1142拒绝、接口前后业务事实快照一致、夹具完全清理以及旧版回滚/当前版恢复。

2026-10-27阶段19消费者消息游标切片继续复用V1结构，不新增DDL：只读取归属工单的`PUBLIC`消息和`BOUND`附件，并以`INSERT ... ON DUPLICATE KEY UPDATE GREATEST`单调推进`customer_service_read_cursor.last_read_message_id`；较旧并发请求不能让已读位置倒退。VM已验证最新页、before、after、空页、`hasMore`、冲突/越权/非法参数、已读单调性、未读数归零、夹具清理以及旧版回滚/当前版恢复，Flyway仍为V1/V2。

2026-10-28阶段19消费者关闭与重开切片继续复用V1结构，不新增DDL：命令在support本地事务中以`SELECT ... FOR UPDATE`锁定本人申请工单，并以既有`version`字段做条件更新。关闭写入既有`closed_time/reopen_deadline`并清空等待时间；重开清理既有解决、关闭、重开和等待时间，按受理人恢复状态并重置既有四小时`sla_deadline`。该切片不读取其他业务库、不写其他服务事实、不使用分布式事务。VM已验证V1/V2不变、同实例双请求并发只有一个版本赢家、support账号跨identity库1142拒绝、夹具清理以及上一版本回滚和当前恢复；本子项数据边界标记“已实现”。

2026-10-28阶段19消费者回复继续复用V1结构，不新增DDL：本地事务锁定`customer_service_ticket`，插入一条`customer_service_message`，按工单、上传者、临时状态和有效期条件更新零至九条`customer_service_attachment`，最后推进工单状态、等待字段、最后消息时间和`version`。VM已验证第二个附件冲突时消息、已绑定的第一个附件和工单版本全部回滚，同实例双请求保留两条消息并准确增加两次版本；V1/V2、跨库拒绝、夹具清理及跨版本恢复均通过，本子项数据边界标记“已实现”。

2026-10-29阶段19客服SLA与空闲关闭继续复用support V1/V2结构，不新增DDL：SLA刷新只把`sla_breached=0 AND sla_deadline<CURRENT_TIMESTAMP`且状态不是`RESOLVED/CLOSED`的行更新为超时；空闲关闭只处理`RESOLVED/WAITING_CUSTOMER/WAITING_MERCHANT`，以`last_message_time`或`update_time`早于数据库当前时间七天为条件，原子写入`CLOSED`、`closed_time`、七天`reopen_deadline`并增加`version`。两条更新仅访问`roamly_support.customer_service_ticket`，时间统一由MySQL生成，不新增跨库读取、消息、Outbox或审计事实。VM已验证V1/V2不变、精确状态/时间事实、重复执行不重复推进版本、执行器停机事实不变与恢复补做、跨identity库1142拒绝、夹具清零和跨版本恢复；阶段19数据边界标记“已实现”。

2026-10-28阶段19消费者创建继续复用support V1结构，不新增DDL：support只写`customer_service_ticket`、可选`customer_service_message`和既有临时`customer_service_attachment`绑定；trade只读自身`voucher_order/user_voucher/voucher_redemption`，finance只读自身`voucher_refund`，分别返回最小订单链路ID。不存在跨库SQL、共享Mapper、共享Entity或分布式事务。VM已验证同链路创建、关联归属隐藏、链路冲突、附件失败整单回滚、trade/finance故障关闭、support V1/V2不变、support账号跨trade/finance库1142拒绝、夹具清理及三服务跨版本恢复，本子项数据边界标记“已实现”。

2026-10-28阶段19商户工单列表与详情不新增DDL：support只读自有`customer_service_ticket`、`customer_service_message`、`customer_service_attachment`、`customer_service_read_cursor`、`customer_service_tag`和`customer_service_ticket_tag`，使用`applicant_type=MERCHANT + applicant_id=merchantAccountId`隔离，不以`shop_id`共享同店员工工单。商户账号状态、停用来源和门店当前状态由merchant权威会话确认，不复制或跨库读取`merchant_account`与`shop`。VM已验证support V2、merchant V4、真实同店账号隔离、读取前后support事实逐行不变、support账号跨merchant库1142拒绝、夹具清理及两个服务跨版本恢复；本子项数据边界标记“已实现”。

2026-10-28阶段19商户工单创建、消息游标与公开回复不新增DDL：trade V5按`shop_id`读取自有订单、券和核销事实，finance V8按`shop_id`读取自有退款事实，两者只返回关联订单ID；support V2在事务外比较同一链路，短本地事务只写自身工单、消息、附件绑定和`MERCHANT + merchantAccountId`游标。VM已验证三库真实事实、跨店资源隐藏、同店异订单链冲突、附件冲突整单回滚、support账号跨trade/finance库1142拒绝、夹具清理及三服务跨版本恢复；没有跨库SQL、共享Mapper/Entity、分布式事务或历史快照投影覆盖。本子项数据边界标记“已实现”。

2026-10-28阶段19商户创建、消息和回复本地切片不新增DDL：support复用V1的工单、消息、附件和已读游标表，使用`applicant_type=MERCHANT + applicant_id=merchantAccountId`作为权限边界并固化权威`related_shop_id/shop_id`；trade只读自身订单、券和核销的`shop_id`，finance只读退款的`shop_id`，分别返回最小订单链路ID。跨服务查询位于support本地事务之前，写工单、首条消息和附件绑定仍为单库原子事务；真实数据库、跨库拒绝及跨版本恢复待VM验收。

2026-10-28阶段19客服附件对象前置切片不新增DDL：`customer_service_attachment`及其工单、上传者、状态、绑定关系、过期时间和对象键继续由support唯一写入；platform仅通过三个受限内部能力写入、读取或删除S3兼容存储中的私有字节，不保存客服业务元数据，也不读取support数据库。对象键由正整数工单ID和附件ID确定性生成，重试覆盖同一对象。VM已验证真实SeaweedFS写读删、存储停机恢复、运行OpenAPI、Gateway隔离和platform跨版本恢复；platform仍为V6。公开附件接口和support元数据事务尚未实现。

2026-10-28阶段19消费者与商户附件公开切片继续复用support V1的`customer_service_attachment`，不新增DDL。support是附件元数据唯一写入方：上传只新增24小时`TEMPORARY`行，绑定继续由既有消息事务推进，删除只把当前上传者的临时行推进为`DELETED`；platform只保存对象字节。工单、上传者、绑定消息可见性均从support本库权威读取，对象调用不进入数据库事务，也不存在跨库SQL、共享Mapper或共享Entity。本地测试通过且V1/V2保持不变；VM结果与时区修复记录见下文。

2026-10-28阶段19管理端客服只读切片不新增DDL：队列、详情和消息只读support自有工单、标签、消息、附件与游标表；标签筛选使用本库关联表，管理员ID与`CUSTOMER_SERVICE_READ`由identity最小授权摘要取得。仅消息非空页以既有唯一键和`GREATEST`推进`ADMIN + adminId`游标；不写工单、消息、附件或其他服务事实。Flyway继续保持V1/V2。

提交`c07fbbf`已在VM验证管理端六类队列、组合筛选、内部消息、管理员游标单调推进及业务事实只读快照。support Flyway仍为V1/V2，support账号读取identity管理员表返回1142；两轮夹具均清理为零，上一identity/support版本回退与当前恢复没有执行数据库降级或删除卷。本管理端只读数据子项标记“已实现”。

2026-10-29阶段19管理端认领、回复、内部备注与附件切片不新增DDL。并发认领条件更新既有`customer_service_ticket.assignee_admin_id/status/version`；系统消息、管理员回复与备注只追加`customer_service_message`；附件只在同工单、`ADMIN + adminId`、`TEMPORARY`且未过期时推进为`BOUND`。工单写入和`event_outbox`审计事件共用support本地事务；提交后platform只在自有`operation_audit_log/command_deduplication`事务幂等追加审计。两个服务不互写表、不共享Mapper/Entity、不使用跨库事务。提交`42e2c55`已在VM真实MySQL验证并发认领单赢家、附件冲突整事务回滚、审计恰好一次、platform停机保留原eventId及恢复后确认；support保持V2、platform保持V6，账号双向跨库读取返回1142，夹具两轮清零，旧版回退和当前恢复均未降级数据库或删除卷。本数据子项标记“已实现”。

VM首轮字段诊断确认应用时间写入`TIMESTAMP`会因JVM与数据库时区解释差异把临时期限扩为32小时。无需DDL，写入已改为在support本地SQL中使用`DATE_ADD(CURRENT_TIMESTAMP, INTERVAL 24 HOUR)`，删除时间使用同一数据库时钟；业务期限仍严格为24小时，且不依赖容器默认时区。

2026-10-29阶段19客服人工状态迁移不新增DDL。support在已`FOR UPDATE`锁定的`customer_service_ticket`行上以`version`条件同时更新`status`、必要的`assignee_admin_id`、等待/解决/关闭时间与版本；系统消息只追加`customer_service_message`，审计Outbox与工单事实同事务提交。提交`570c50c`已在VM真实MySQL验证五条合法迁移、非法/越权命令零事实、五条系统消息、五条原eventId审计、platform停机恢复和夹具清零；support仍为V2、platform仍为V6，账号双向跨库读取返回1142，旧版回退和当前恢复未降级数据库或删除卷。本数据子项标记“已实现”。

2026-10-29阶段19工单转交不新增DDL。目标管理员当前状态和角色在support事务外由identity权威接口确认；support事务内以既有`customer_service_ticket.version`条件切换`assignee_admin_id`、归一`CLAIMED`并清空两个等待时间，只追加`customer_service_transfer`、`customer_service_message`和`event_outbox`。转交历史按既有`idx_customer_service_transfer_ticket(ticket_id,create_time,id)`读取，不覆盖历史记录，不读取identity数据库。提交`1ee549c`已在VM真实MySQL验证两条成功转交、平台管理员代理、等待状态归一、拒绝场景零写入、identity停机时事务前失败、转交历史、系统消息和platform审计事实；support保持V2、platform保持V6，双向跨库读取返回1142，夹具清零，旧版回退和当前恢复均未降级数据库或删除卷。本数据子项标记“已实现”。

2026-10-29阶段19工单标签不新增DDL。support只读自有`customer_service_tag`启用字典；替换命令在已锁定工单行下先校验最多10个互异且启用的标签，再删除该工单旧`customer_service_ticket_tag`并按请求顺序插入新关系。关系变化和`CUSTOMER_SERVICE_TAGS_REPLACED` Outbox共用本地事务，任一插入或审计失败全部回滚；保持单体不更新`customer_service_ticket.version`的既有语义。提交`8bc9bb2`已在VM真实MySQL验证无效命令保留旧关系、请求顺序、清空、同工单并发完整替换、创建管理员、状态和版本不变及platform审计事实；support保持V2、platform保持V6，双向跨库读取返回1142，标签关系、字典与全部夹具清零，旧版回退和当前恢复均未降级数据库或删除卷。本数据子项标记“已实现”。

2026-10-29阶段19客服快捷回复继续复用support V1的`customer_service_quick_reply`，不新增DDL。查询仅返回`enabled=1`的团队模板和当前管理员个人模板，并按`sort_order,id`排序；创建写入标题、内容、`PERSONAL/TEAM`范围、个人所有者、启用状态和排序值；删除在`FOR UPDATE`锁定后按所有者或平台管理员权限软停用。业务事实和创建/删除审计Outbox共用support本地事务，platform只在自有表幂等落审计，不读取support数据库。提交`5df34e2`已在VM真实MySQL验证个人/团队事实、所有权、排序、软删除、失败零副作用和四条platform审计；support保持V2、platform保持V6，双向跨库读取返回1142，快捷回复和全部夹具清零，旧版回退和当前恢复均未降级数据库或删除卷。本数据子项标记“已实现”。

提交`b796a93`已在VM真实MySQL验证临时期限为24小时、删除时间由数据库生成、support Flyway仍只有V1/V2、support账号跨merchant库读取返回1142，夹具在两轮检查后清理，旧support回退与当前恢复均未执行数据库降级或删除卷。本公开附件数据子项标记“已实现”。

2026-10-22商品公开查询切片只读`roamly_product`七张商品事实表，门店当前状态和最小展示摘要通过merchant权威接口获得，不复制或跨库读取`shop`。VM已确认product保持V1/V2，共七张业务表和五张技术表；product与merchant账号双向跨库访问均被拒绝，业务夹具在验收后清理。首次版本回滚和当前恢复均未执行数据库降级或删除数据卷，本子项数据边界标记“已实现”。

2026-10-22商品媒体内容由product只读`voucher_product.review_status`，由platform只读自有`business_media_asset.status/owner_type/owner_id/purpose/object_key`；两服务通过商品ID和媒体ID关联，不跨库SQL，不复制媒体元数据，也不新增表、列、索引或Flyway版本。VM已确认product保持V1/V2、platform保持V1至V5，真实对象字节读取、错误媒体隐藏、两库夹具清理、上一版本回滚和当前恢复均通过，未执行数据库降级或删除数据卷；本子项数据边界标记“已实现”。

2026-10-22商户商品只读管理切片不新增DDL：product按merchant权威会话返回的`shopId`只读自有七张商品事实表，禁止读取merchant库；platform按商品保存的媒体ID只读自有`business_media_asset`并校验`BOUND`、`VOUCHER_PRODUCT`归属及封面/详情用途，禁止读取product库。VM已确认merchant V4、product V1/V2、platform V1至V5不变，真实三库事实、分页、门店隔离、媒体顺序、夹具清理及跨版本恢复通过，未执行数据库降级或删除数据卷；本子项数据边界标记“已实现”。

2026-10-23商品复制子项已实现且不新增DDL：product为目标`voucher_product.id`预分配全局Long值，并在单库短事务复制既有七张商品事实表及审计Outbox；platform只在自有`business_media_asset`创建不同媒体ID和object key，并复用V6的`business_media_voucher_binding_state`协调目标绑定。VM已验证MySQL保留显式目标ID、源与目标完整事实、三个新媒体ID/object key及真实对象字节、源对象不变、platform故障时product无写入、审计Inbox单写和两库夹具清理；product保持V2、platform保持V6，回滚未执行数据库降级或删除数据卷。本子项数据边界标记“已实现”。

2026-10-21分区动态列表复用`roamly_content.post`的`section_id/city_code/status/create_time/id`字段和既有互动计数，媒体、点赞、关注及热门评论继续读取content自有关系表；城市有效性通过merchant的`/internal/v1/cities/{cityCode}/content-availability`权威查询判断，content不复制或直读`city`。当前源码不新增DDL、索引、Flyway版本、跨库访问或投影表，VM执行计划仍核对V1至V3及13张既有表。

VM提交`bb48e9b`已确认content仍为V1/V2/V3、merchant仍为V1至V4，列表专项前后四库夹具全部清理。content与merchant跨版本镜像回退未执行数据库降级，merchant业务行数保持，未删除或重建数据卷。

2026-10-21用户动态列表仅按`roamly_content.post.user_id/status/create_time/id`查询并读取既有卡片关系表；用户存在性和摘要通过identity最小接口获得。源码不新增DDL、索引、Flyway版本、跨库SQL或投影写入。VM提交`27b2d7a`已确认V1/V2/V3不变，专项前后三库夹具清理及跨版本回滚未执行数据库降级，本子项数据边界标记“已实现”。

2026-10-21门店动态列表按`roamly_content.post.shop_id/shop_visit/status/create_time/id`查询既有事实，活动状态由merchant权威接口即时确认；content不缓存或写入门店状态。源码不新增DDL、索引、Flyway版本、跨库SQL或投影写入。VM已确认content V1/V2/V3及merchant V1至V4不变，四库夹具清理和content跨版本回滚均未执行数据库降级，本子项数据边界标记“已实现”。

2026-10-21推荐与关注Feed复用`post`的`idx_post_city_district_status_time`、`follow`的`uk_follow_user_target`和`idx_follow_target_user`。推荐查询只以`post.city_code/status`限定候选集，`district_code`仅进入整数热度排序；关注查询以`follow`存在关系筛选作者并按`post.create_time,id`倒序。两者均为content单库只读查询，不新增Flyway、表、列、索引、跨库外键、Redis事实或消息投影；真实MySQL已验证排序、游标、只读事实和三库夹具清理，本子项数据边界标记“已实现”。

Seata 事务协调器使用独立基础设施库 `roamly_seata`，包含官方 2.5.0 的 `global_table`、`branch_table`、`lock_table`、`distributed_lock` 和 `vgroup_table`。为支持业务技术表的复合主键，独立兼容迁移把 `lock_table.pk` 调整为 `VARCHAR(512) ASCII`、`row_key` 调整为 `VARCHAR(1024) ASCII`；迁移前必须确认全局、分支和锁表均无活动记录。该库不属于51张业务表，不授予任一业务服务账号访问权限；各服务仍只在自己的数据库保存 `undo_log`。

2026-10-14 VM验收确认上述五张系统表、官方锁种子和Seata运行时追加的内部锁行可在容器重启后恢复；`roamly_seata`账号不能读取`roamly_identity`，`roamly_identity`账号也不能读取`roamly_seata`。协调器部署已实现；业务库仍未接入，因此业务库`undo_log`尚无真实全局分支证据。

2026-10-14双资源AT探针另建`roamly_seata_probe_a/b`验证库，每库仅含`probe_entry`和与业务V2相同结构的`undo_log`；两账号互不替代业务账号，探针不访问51张业务表。成功提交和SQL故障回滚后，两库`undo_log`均清零，协调器活动表最终清零。该证据验证V2 `undo_log`结构兼容性，但业务库尚未注册真实全局分支。

2026-10-14 merchant V3已实现：独立新库按V1、V2、V3顺序成功迁移，写入单体已接受开发种子中的2个城市、6个区县和16个门店分类；`city.code`唯一索引真实存在。V3使用确定性主键和普通`INSERT`，重复或漂移会使迁移失败，不用忽略冲突掩盖数据问题。它不读取旧库、不执行在线迁移，也不改变51张业务表的归属。

2026-10-14 merchant认证子项已实现：只读写merchant自有`merchant_account`、`merchant_application`和`shop`，没有新增DDL或跨库SQL。验证码、登录失败计数、Gateway地址证明和`merchant`登录域会话使用Redis数据库1，与identity使用的数据库0隔离；权威账号状态仍每次从`roamly_merchant`读取。VM的28项单体对齐场景已通过。

2026-10-14 merchant账号资料安全子项已实现：资料、昵称、换号和改密继续只读写`roamly_merchant.merchant_account`，门店摘要只读自有`shop`；安全验证码使用Redis数据库1中的独立`roamly:merchant:security-*`前缀。手机号以旧值条件更新，密码以旧摘要条件更新，并在数据库提交后注销该账号全部merchant会话。没有新增DDL、跨库SQL或共享Entity，VM的28项单体对齐场景已通过。头像写入依赖platform对`media_asset`与`business_media_asset`的权威校验和绑定命令，当前不以本地占位实现。

2026-10-14 merchant真实定位子项已实现：`POST /v1/location/context`只读merchant自有`district`和`city`。先过滤启用且中心点、服务半径完整的区县，用Haversine距离选择半径内最近区县，再校验所属城市启用；不读取shop/discovery投影，也不信任客户端城市参数。沿用V3的2城市、6区县种子，不新增Flyway；VM的5项单体对齐场景已通过。

2026-10-14 merchant内部权威会话已实现：`GET /internal/v1/merchants/session`只读merchant自有`merchant_account`及可选`shop`，不增加DDL、跨库SQL或共享Entity。服务身份防重放使用Redis数据库1的`roamly:merchant:service-nonce:`前缀，存活65秒；返回仅含账号ID、角色、状态、可选门店ID和固定权限，不返回手机号、密码摘要、Token或昵称。VM已通过真实Nacos/OpenFeign、注销即时失效及Gateway隔离验收。

2026-10-14 SeaweedFS 4.47对象存储基础部署与platform临时经营媒体接入已实现：S3对象内容保存于独立命名卷，真实Put/Get/Delete、容器重建持久化及公开接口的上传/读取/删除通过。platform只写既有`roamly_platform.business_media_asset`，对象内容只写私有`roamly-business`桶；没有新增DDL、跨库SQL、共享Mapper或共享Entity。删除成功后的记录为`DELETED`且`expires_at`清空，对象经签名读取为404。通用`media_asset`和商品绑定命令仍未迁移。

2026-10-14 platform申请媒体内部命令已完成VM验收且未新增DDL：续租只更新`business_media_asset.expires_at`；绑定以条件更新写入`BOUND`、`MERCHANT_APPLICATION`、申请ID、排序和绑定时间。命令结果使用既有`command_deduplication`，与媒体修改共享platform本地事务。真实失败命令确认媒体仍为`TEMPORARY`且不存在成功回执；merchant仍不得写platform表。公开入驻已在后续子项完成VM验收，崩溃窗口自动收敛尚未完成。

2026-10-15 platform商户头像生命周期子项已完成VM验收且不新增DDL：准备命令把有效`MERCHANT_AVATAR`从`TEMPORARY`条件推进为`BOUND/MERCHANT_ACCOUNT`，不会提前删除旧头像；只有merchant本地账号引用提交后，释放命令才把仍归属该账号的旧头像推进为`DELETED`。两个命令继续复用`command_deduplication`并与元数据修改共享platform本地事务；真实S3对象在提交后删除并清空`expires_at`重试标记。跨版本回滚及恢复后复验保持V2数据和回执；该能力已由后续merchant公开头像编排使用，platform Flyway仍为V2。

2026-10-22 product公开查询首个切片开发中且不新增DDL：product只读自有`voucher_product`、`voucher_package_item`、`voucher_product_detail`、`voucher_product_tag`及三张券型规则表；门店展示和状态通过merchant最小权威快照读取，不复制`shop`表、不跨库Join、不共享Mapper或Entity。七张业务表和V2技术表结构保持不变，实际MySQL迁移与查询待VM验收。

2026-10-15 merchant公开头像编排已完成VM验收且不新增DDL：账号引用仍只写`roamly_merchant.merchant_account.avatar_media_id/version`；`MerchantAvatarChanged`恢复事实写既有`event_outbox`，platform释放成功回执写既有`command_deduplication`。两者使用确定性事件ID关联，但不建立跨库外键、不修改platform表、不把远程调用放入本地事务。准备后中断、本地提交后中断、两个并发替换和跨版本回滚恢复均已核对实际merchant/platform行；Flyway保持V3，51表归属不变。

2026-10-14 merchant公开入驻已完成本地和VM真实链路验收且未新增DDL：申请继续只写`roamly_merchant.merchant_application`，账号状态只写`merchant_account`，两者共享merchant本地事务；媒体ID仍是跨服务引用，权威状态和摘要由platform内部命令返回。草稿更新使用`merchant_application.version`条件更新，提交使用既有`submission_idempotency_key`，没有跨库SQL、共享Mapper或共享Entity。platform绑定与merchant本地提交之间的崩溃窗口自动收敛尚未实现。

## 逐表字段与索引证据

[字段和索引基线](docs/baseline/schema.json)由单体 SQL 自动提取，覆盖全部 51 表。主键、唯一索引和字段声明均保留原定义；独立 V1 已在虚拟机执行，51 表所有字段与索引逐一比对通过。逻辑关系与演示数据参见[原始结构说明](docs/baseline/数据库表结构与开发数据说明.md)。

## V1 执行证据与隔离

- 迁移位于每个 `roamly-{service}/src/main/resources/db/migration/V1__owned_business_baseline.sql`。原51业务表只出现在唯一所有者的迁移目录；discovery V1 无原业务表。
- 使用各自 `roamly_{service}` 账号执行 Flyway，独立生成9张 `flyway_schema_history`；V1 不含 DROP、TRUNCATE、开发账号或种子数据。
- 微服务库运行于 `roamly-cloud-mysql-1`，与隔离单体 `roamly-baseline-mysql-1` 不共用容器、账号或卷。
- [边界验收记录](docs/verification/database-boundaries.json)：空库迁移、再次执行不重复迁移、校验和、逐库表集合、全部字段/索引比对以及9个账号跨库读取拒绝均通过。
- Flyway 11.14.1 对 MySQL 8.4 给出“最新验证版本8.1”的提示；本次实际迁移及校验成功。原SQL整数显示宽度已弃用，保留结构基线，不修改已执行迁移。
- V2新增每库4张通用技术表，共36张；platform V3另增1张点评媒体恢复状态表。discovery投影仍待后续迁移；表存在不代表全部业务编排已完成。

## V2 技术字段与约束

- `undo_log`：branch_id、xid、context、rollback_info、log_status与微秒时间戳；唯一键(xid,branch_id)。
- `event_outbox`：event_id主键；聚合ID/版本、事件信封、JSON载荷、topic、XID、全局结果与结果证据；投递状态、次数、可执行时间、租约令牌及期限、确认时间。全局结果与投递状态有CHECK约束，待发、XID和聚合版本索引彼此独立。
- `event_consumption`：主键(consumer_name,event_id)，保存原聚合类型/ID/版本和消费时间；与业务副作用同事务提交。
- `command_deduplication`：主键(caller_service,command_type,idempotency_key)，请求SHA256指纹、JSON结果、完成时间。同键指纹不同拒绝，处理失败整体回滚。
- 标识键使用区分大小写的ASCII排序规则，避免幂等键大小写意外合并。无跨库物理外键。
- 当前技术层测试仅在platform自己的库生成可识别测试记录，保留事实但延后测试事件可投递时间；不删除或重置数据。

2026-09-19：账号安全迁移复用identity.user的phone唯一索引、password_hash及按主键行锁；验证码/会话沿用独立Redis。Flyway仍为V2，无表、列、索引变更。

可信地址组件：无MySQL迁移，V2不变。独立Redis增加roamly:identity:gateway-proof:{nonce}，SET NX与65秒TTL用于拒绝短期地址证明重放，不存手机号、Token或密钥。

Nacos测试部署使用新增独立nacos-data卷中的官方嵌入式存储；不是业务库或业务Flyway迁移，51表归属与V2保持不变。

内部身份子项：只读identity.user，无SQL迁移，51业务表与V2不变。Redis新增roamly:identity:service-nonce:{caller}:{nonce}，65秒TTL原子去重；不保存Token、私钥或消费者敏感信息。

消费者摘要与签到子项：摘要只读 `roamly_identity.user` 的 `id`、`nick_name`、`icon`；没有跨库 Join、共享 Entity 或新增列。签到继续使用 identity 专属 Redis 的 `roamly:user:sign:{userId}:{yyyyMM}` 位图键，位偏移为上海自然日的日号减一；重复写位为幂等操作，连续天数通过当前月位图低位统计。该能力不新增 Flyway 版本、业务表、技术表或数据库外键。

管理员认证子项：只读或更新 `roamly_identity.admin_user` 的账号、密码摘要、角色、状态、版本和最近登录时间；`created_by` 仅作逻辑管理员 ID，不声明物理外键。独立管理员会话使用 Sa-Token `admin` 登录类型，失败窗口使用 `roamly:admin:login-failure:{sha256(username|clientAddress)}` Redis 键，15分钟自动过期。本阶段不新增 Flyway 版本、列、索引或跨库关系。

消费者私有资料子项：`GET/PUT /v1/users/me/profile` 读取或更新 `roamly_identity.user_profile` 的 `gender`、`birthday`，并通过 `user.id` 组装手机号、昵称和头像；`PUT /v1/users/me/nickname` 条件更新 `user.nick_name`、`nickname_updated_at`。复用现有主键和索引，不新增迁移、外键或跨库 Join；头像媒体、城市和公开互动统计不在本子项写入或读取。

2026-09-20资料基线补充：单体HTTP确认birthday=null不清空已存日期（沿用ORM非空字段更新策略）；昵称双请求竞争只有一次条件更新成功。未变更任何Flyway、字段、索引或数据库权限；运行验收仍校验现有V1/V2。

资料VM验收1b5ea0d：21项HTTP对齐通过，昵称并发仅一请求持久化，资料修改只影响当前账号；Flyway保持V2，无增量DDL或跨库操作。

2026-09-20管理员边界：无DDL或Flyway变更，仍复用admin_user.version与force_password_change；验收只新增随机命名测试管理员。Redis沿用原失败键、15分钟窗口、5次阈值，不改变键格式；故障时返回原503而不授权。

管理员VM验收b9e0c3c：使用roamly_identity专属账号新增随机测试管理员；改密后SQL核对version=1、force_password_change=0，所有既有管理员保持不变。V2及51表唯一归属不变。

2026-09-20管理员只读治理：只从identity.admin_user读取显式治理字段，SQL不读取password_hash与created_by；按username/display_name的原LIKE规则和role/status筛选，ID升序分页。复用V1主键、uk_admin_user_username与idx_admin_user_role_status；没有DDL、Flyway或跨库权限变更。请求入口另通过原认证Mapper读取当前账号权威状态，避免旧Token绕过停用或改密要求。

管理员查询VM验收4ab4e25：35项筛选分页和权限场景通过，仅对当次随机创建的隔离测试账号改变角色/状态以验证即时生效，既有账号未变；Flyway V2、51张业务表和9库权限边界保持不变。


2026-09-20管理员内部授权：仅权威读取identity.admin_user的现有账号状态、角色和强制改密标记；不修改业务表、不新增DDL或Flyway，结构仍V2。请求防重放复用既有service-nonce前缀，按独立caller隔离。验收仅新增随机测试管理员并修改当次账号，不授予调用服务数据库权限；最小DTO只含id/role/permissions。


管理员内部授权VM验收54c7438：9项真实内部调用与公开接口回归通过；仅用identity自有账号新增随机管理员fixture，停用变更限当次fixture。回滚演练保留原账号和V2数据，未执行DDL或数据卷删除，51表归属不变。


2026-09-20 platform审计查询：只读自有operation_audit_log，复用V1主键、idx_audit_actor_time、idx_audit_object_time、idx_audit_action_time；无新DDL、列、索引或跨库外键，Flyway仍V2。操作者ID是逻辑关系，HTTP返回字符串；NULL字段省略。真实运行测试以roamly_platform账号验证跨identity库读取被拒绝。fixture插入属于验收，不代表业务审计接收已实现。


审计时间对齐修正（开发中）：VM逐字段比对发现TIMESTAMP相差8小时。platform取消单体未使用的forceConnectionTimeZoneToSession，沿用单体连接时区设置，并使用JDBC LocalDateTime读取，避免Timestamp转JVM时间。验收保留原SQL时间逐字段断言，不放宽比较；本地测试按本次fixture排序位置读取，兼容保留的历史验收数据。无DDL/OpenAPI结构或权限变化。

平台审计查询VM验收56a77af：23项完整HTTP/SQL对比通过，TIMESTAMP按单体连接会话及LocalDateTime读取，不新增DDL/Flyway。停止/启动保留21条已有审计记录；测试新增fixture与业务写入能力分开记录。自有库隔离仍成立，审计接收未实现。


### 阶段10审计接收与幂等（已实现）
新增POST /internal/v1/audit-logs，仅受信服务的platform.audit.identity范围可提交ADMIN/ADMIN_USER的既有身份域审计动作；不依据当前用户会话授权历史审计，允许原失败登录的空actorId。正文、幂等键、追踪和目标纳入签名，拒绝XID及外部Bearer。自有command_deduplication按caller+AUDIT_APPEND+key保存规范请求指纹与字符串auditId，和operation_audit_log追加同事务提交；同键异内容409，业务写失败一起回滚。
防重放复用自有command_deduplication的独立INTERNAL_REQUEST_NONCE类型，短独立事务插入nonce；每次按caller清理超过65秒的最多100个nonce，不删除AUDIT_APPEND业务幂等记录。不增加Redis权限或DDL，Flyway仍V2。来源事件/业务事务结果必须由后续生产端确定；本阶段不声称业务审计投递完成。

f01e1f0接收端VM验收：16项SQL/HTTP门禁通过；新增事实与AUDIT_APPEND回执只在platform本地事务追加，不写其他库。恢复56a77af再回到f01e1f0后57条旧事实所有字段和原命令回执保留。结构仍V2，无新增字段、索引、迁移或数据降级；生产端业务审计尚未接入。


### identity管理员认证审计生产与恢复（已实现）
迁移原ADMIN_LOGIN、ADMIN_LOGOUT、ADMIN_PASSWORD_CHANGE的审计调用位置与内容。业务事务结束后按最终结果生成不可变AuditAppendCommand，在identity自有REQUIRES_NEW事务保存event_outbox。回滚将SUCCEEDED改为FAILED/业务事务已回滚，已有失败原因保留，截断500字符；保存失败只记脱敏错误，不改变业务返回。
HTTP Outbox适配器仅作兼容回退；VM当前RocketMQ适配器领取producer=roamly-identity、eventType=AdminAuditRecorded的已提交事件，网络发送位于事务外，使用事件ID作为稳定消息Key，Broker接受后才确认，租约失效或Broker故障保留重试。platform已使用自身event_consumption与operation_audit_log同事务消费该事件。identity投递已迁入XXL-JOB；`@Scheduled`仅在`ray.job.enabled=false`时作为兼容回退，VM启用XXL时不会重复运行。已持久化命令可恢复；进程在业务完成与afterCompletion保存之间退出，或本地保存失败仍有原单体同类缺口，不宣称零丢失。
不写platform事实表、不变更Flyway，仍V2。新的identity生产私钥与平台receiver公钥配置采用新文件，既有.env不覆盖。

0e95a8f生产验收：真实认证业务产生14条对齐审计；中断/重启恢复和当次测试事件的回执丢失重放通过，平台保持一条事实/原回执。只写各域自有表，V2结构、51表及账号边界不变。原审计本地保存失败不影响业务的边界仍保留。


2026-09-26 RocketMQ恢复验收：`92dd3c0`仅在独立`roamly-verification` Topic追加测试消息；同一存储卷经过两容器重建，原消息ID/队列/偏移保持。无DDL、Flyway、业务库权限或既有Outbox/Inbox修改。旧逻辑Topic名称保留，后续由传输层映射为合法物理名称，不批量改写已提交事件。


RocketMQ ACL 2.0子项开发中：认证/授权元数据保存于Broker独立store/config目录，不占用任何业务MySQL库；业务51表与Flyway V2不变。只追加带InfrastructureVerification标记的Broker测试事件，不领取历史Outbox或写业务Inbox。


2026-09-26 ACL 2.0验收：认证/授权元数据、用户和策略随RocketMQ独立store卷保存；`rocketmq-acl.json`证明容器重建后账号、Topic/Group权限与测试消息保留。无MySQL表、Flyway、业务账号权限、Outbox或Inbox变更。


### 2026-09-26 identity 审计 RocketMQ 发布（无结构变化）

identity 的管理员审计仍只写本服务 `event_outbox`；启用 RocketMQ 后，发布器读取既有 `AdminAuditRecorded` Outbox 行并在 Broker 接受后更新既有投递状态，失败保留租约和 attempts。后续platform消费者只写自身`event_consumption`和`operation_audit_log`，两者在同一本地事务提交；相同eventId重复投递由既有主键去重，不跨库写入。

VM 证据 `docs/verification/identity-rocketmq.json`：首条事件真实查询成功，Broker 停止期间事件保持待重试，恢复后同一 eventId 确认；V2 技术表与 51 张业务表归属保持不变。

2026-10-14 VM证据`docs/verification/platform-rocketmq.json`：真实事件首次消费生成一条Inbox记录和一条审计事实；强制以同一eventId二次发布后仍各一条。没有新增Flyway、列、索引、外键或数据库权限，V2结构与51表唯一归属保持不变。

platform死信子项不新增数据库表或状态行；达到消费重试上限的原消息由独立ACL生产账号写入Broker的`roamly-dead-letter`，只有Broker确认后才ACK原消息。人工重放仍待实现，不能通过修改Inbox或审计事实绕过去重规则。

2026-10-14 Seata结果查询协调器无DDL、Flyway、索引或权限变化。明确终态只更新各服务既有`event_outbox.global_outcome/outcome_evidence`；`Finished`、进行中、未知、查无结果和查询失败均不改行。真实platform库联调仅追加并隔离随机`StorageVerification`测试行，验证提交、取消和失败保持；业务库尚未接入恢复任务。

2026-10-14 双资源超时探针只向`roamly_seata_probe_a/b.probe_entry`追加随机ID的`TIMEOUT`验证行，并使用既有`undo_log`完成AT恢复；无业务库DDL、Flyway、账号授权或51张业务表变化。两库最终值均为300，undo_log均为空。

2026-10-14 UNKNOWN批量恢复基础组件只查询并条件更新既有`event_outbox.global_xid/global_outcome/outcome_evidence`，不新增表、列、索引或权限。真实platform联调仅操作随机`StorageVerification`行并将遗留未决fixture隔离到未来可用时间；业务表未修改。


### 2026-10-14 identity 管理员受控摘要（无结构变化）

`GET /internal/v1/admins/{adminId}` 仅按主键读取 `roamly_identity.admin_user` 的 `id`、`display_name`、`role` 和 `status`。已停用账号仍可用于历史审核展示；该读取不授予登录或业务权限。merchant 只接收最小 HTTP DTO，不持 identity 数据库账号，不共享 Entity/Mapper，不执行跨库 Join。本子项没有新增 Flyway、表、列、索引、外键或 Redis 键，identity 结构仍为 V2。VM 回滚到旧镜像再恢复时，新建验收账号和既有 V2 数据保持可用，未执行数据库降级或删除数据卷。

### merchant 敏感申请查看审计（无结构变化）

platform 复用既有 `operation_audit_log` 和 `command_deduplication`，只为 `roamly-merchant` 调用方的 `platform.audit.merchant` 授权维护申请动作白名单。已验收动作是 `MERCHANT_APPLICATION_SENSITIVE_VIEWED`、`MERCHANT_APPLICATION_APPROVED`和`MERCHANT_APPLICATION_REJECTED`，对象均固定为 `MERCHANT_APPLICATION`。没有新增表、列、索引、Flyway 或数据库权限；merchant 不写 platform 表，由 platform 在自有本地事务追加事实和幂等回执。identity 调用方继续只能写 `ADMIN_USER` 身份域动作。VM回滚恢复期间502条既有审计事实和命令回执保持，未执行结构降级或删除数据卷。

门店治理审计前置不改变结构：白名单只增加`SHOP_SUSPENDED / SHOP`与`SHOP_ACTIVATED / SHOP`，继续写入上述两张platform自有表。共享命令增加`SHOP`对象枚举但不增加列或长度；申请与门店动作交叉组合仍被拒绝。`1ab903d`部署和回滚`876ce7a`再恢复期间Flyway保持V2，旧镜像拒绝命令时零写入，恢复后同键重试保持单事实/单回执；未执行数据库降级、清表或卷删除。

### merchant 入驻审核 identity 范围（无结构变化）

`roamly-merchant`内部服务身份新增`identity.admin.verify`并保留`identity.admin.summary`，只改变签名身份信任范围。没有新增或修改数据库、Flyway、表、列、索引、外键、数据库账号或Redis键；merchant仍不持有identity数据库权限，也不跨库读取`admin_user`。

### merchant 管理端入驻只读查询（无结构变化）

列表与详情只读取`roamly_merchant.merchant_application`、`merchant_account`、`shop_type`、`city`和`district`，不新增Flyway、表、列、索引、外键或数据库账号。媒体摘要通过platform权威接口读取，查看审计由platform在自有`operation_audit_log`和`command_deduplication`中追加；管理员会话及历史摘要通过identity接口读取。merchant不连接platform或identity数据库，不执行跨库Join，也不修改历史申请快照。

### platform申请私有媒体内部读取（无结构变化）

私有内容读取只查询`roamly_platform.business_media_asset`，要求`status=BOUND`、`owner_type=MERCHANT_APPLICATION`、`owner_id`等于请求申请且`purpose`为`LICENSE`或`GALLERY`，随后按该记录的对象定位从私有S3桶读取。该能力不写业务表、技术表或对象，不新增Flyway、表、列、索引、外键、数据库账号或跨库SQL；merchant只接收受控响应头和对象字节，不获得platform数据库或对象存储凭据。

### merchant管理端申请私有媒体读取（无结构变化）

公开读取接口只按主键确认`roamly_merchant.merchant_application`存在，不读取或写入其他merchant表；媒体绑定事实和对象内容由platform权威内部接口提供。该能力不新增或修改Flyway、表、列、索引、外键、数据库账号、Redis键或对象；merchant不连接platform数据库或S3，也不缓存私有媒体字节。

### merchant管理端批准与驳回（无结构变化）

审核命令复用V1既有字段与约束：`merchant_application.review_decision/review_idempotency_key/review_request_fingerprint/reviewer_admin_id/reviewed_at/approved_shop_id/rejection_reason/version`保存唯一决定，`shop.uk_shop_source_application`阻止重复建店，`merchant_account.role/status/shop_id/version`条件更新账号。批准只在merchant本地事务写这三张自有表；驳回只写申请和账号。platform审计通过内部HTTP写platform自有`operation_audit_log`与`command_deduplication`，identity只提供权威摘要；没有跨库SQL、共享事务连接、新表、列、索引、数据库账号或Flyway迁移。本地与VM真实MySQL对齐均已通过；`6c3cd21`回滚到`d35763d`再恢复期间，账号、申请、门店及审核终态计数保持，未执行数据库降级或删除数据卷。

### merchant管理端门店治理（无结构变化）

四条管理端路径只读写`roamly_merchant.shop`、`merchant_account`、`merchant_application`、`shop_type`与`city`。停用/恢复在merchant本地事务内锁定门店与目标账号，复用V1既有`shop.status/suspended_at/suspension_reason/status_changed_by_admin_id/status_command_type/status_idempotency_key/status_request_fingerprint/version`及账号停用来源字段；恢复显式清空门店暂停字段和`SHOP_SUSPENSION`账号的停用字段。platform审计只通过内部HTTP写其自有`operation_audit_log`和`command_deduplication`，identity只提供权限和管理员摘要。没有新增Flyway、表、列、索引、外键、数据库账号、跨库SQL或共享事务连接；`e00d3e1`部署、回滚`ae07246`再恢复及恢复后27项复验均通过；账号、申请、门店和审核终态计数保持，未执行数据库降级、清表或卷删除。

### merchant消费认证点评基线（无结构变化）

隔离单体24项基线只使用既有`shop_review`、`shop_review_media`、`shop`、`user`与`user_voucher`结构。目标微服务仍由merchant唯一写前3张表；identity拥有`user`，trade拥有`user_voucher`，只能通过最小内部接口提供作者摘要、消费者会话和最近核销券ID。单体逻辑删除因非空更新策略未清空`shop_review.content`，目标实现将显式写NULL，不修改唯一约束或状态码。trade只读Mapper按`user_id + shop_id + status=USED`及`use_time,id`倒序读取，VM真实V1/V2库已验证未知组合、仅未使用券和多张已核销券三种结果。identity消费者权限扩展只新增服务公钥配置，复用V1`user`和既有会话Redis；`94a1628`部署及8项真实调用通过。

platform V3新增`media_review_binding_state`技术表，主键`review_id`保证同一点评只有一个当前恢复状态，`operation_id`全局唯一，`previous_media_ids/target_media_ids`为JSON快照，状态仅允许`PREPARED/COMMITTED/ROLLED_BACK`。该表不保存merchant点评事实、不建立跨库外键，也不改变51张业务表归属。准备命令与`media_asset`条件绑定、恢复状态和`command_deduplication`在同一platform本地事务提交；回滚恢复本次新增媒体，提交只删除旧集合减目标集合。真实MySQL已由Flyway从V2前向迁移到V3，VM完成公开上传删除、S3对象、准备/回滚/两次提交和旧对象清理验收。旧V2应用镜像在V3数据库上可健康回退，回退和恢复期间全部媒体行及恢复状态逐行保持；数据库未降级。

merchant点评专用OpenFeign边界不改变数据库归属。消费者会话与摘要只读identity，消费资格只读trade，媒体命令只写platform自有表；merchant仍将唯一写既有`shop_review`、`shop_review_media`和`shop`聚合。

merchant V4只把`shop_review.content`从`NOT NULL`调整为可空，以支持逻辑删除后显式清除正文。迁移不新增表、索引、外键或数据库账号，不修改`uk_review_shop_user`、状态码和历史核销券字段，也不允许删除后重新点评。点评事实、媒体ID关系、门店点评数与十分制评分、`ShopReviewChanged` Outbox在同一个merchant本地事务提交；identity、trade和platform仍只通过最小内部接口参与。V1到V4已由修复镜像`c93e98a`在VM完整启动，列可空性为`YES`；24项业务场景及非空媒体创建、更新、恢复和删除均写入真实独立库并通过。首次缺少ID生成器Bean的镜像已自动回退，旧镜像在V4结构上保持健康，未执行数据库降级或卷删除。

merchant V5在`shop`增加独立`discovery_version`并从治理`version`回填。点评聚合SQL同时重算`comments/score`并递增该版本；治理SQL同时递增治理`version`与发现版本；新建门店从发现版本1开始。完整`ShopDiscoveryChanged`与上述事实同一事务写入既有Outbox，幂等治理重放和已删除点评的幂等删除不会再次递增或追加事件。正式V4→V5、空库V1→V5、版本1..7业务写入、重复/乱序/同版本时间栅栏及Inbox效果回滚均已在VM执行并通过。

### merchant员工域基线（无结构变化）

员工域继续复用V1的`merchant_staff_invitation`以及`merchant_account`员工字段。邀请表保存HMAC摘要、目标手机号/角色、状态、60秒失效时间、签发指纹和接受幂等键；账号表保存门店、角色、状态及停用来源。隔离单体33项基线没有新增或修改表、列、索引、外键、数据库账号、Redis数据库或Flyway。单体启用路径因实体更新忽略`null`而触发`chk_merchant_disabled_fields`；微服务将显式写入`disabled_source/disabled_reason/disabled_at=NULL`，不放宽现有约束。

本地和VM微服务均已在真实数据库验证V1邀请表的摘要长度与十六进制格式，员工启用通过显式`NULL`更新满足`chk_merchant_disabled_fields`。邀请、接受、撤销和启停没有跨库SQL；Flyway仍为V3，数据库账号及51表归属不变。`ae07246`回滚到`76b88e7`再恢复期间，业务行数保持且未执行数据库降级、清表或卷删除。

### merchant门店治理基线（无结构变化）

门店治理复用V1的`shop`和`merchant_account`字段及现有检查约束。`shop`保存经营状态、停用时间/原因、管理员、命令类型、幂等键、64位请求指纹和版本；`merchant_account.disabled_source`区分`SHOP_SUSPENSION`、`ACCOUNT_GOVERNANCE`与`STAFF_MANAGEMENT`。本子项不新增表、列、索引、数据库账号或Flyway；只有merchant可写两表，platform审计仍通过内部命令写入platform自有数据库。

### merchant动态门店摘要（无结构变化，已实现）

动态详情的内部门店摘要只读`roamly_merchant.shop`，返回字符串门店ID、名称、分类ID、图片字段首项、地址与十分制评分。为保持单体历史展示，查询不按`status`过滤，停用或关闭门店仍可读取；缺失门店返回404，由content详情组装为空。本子项不写门店或技术表，不新增Flyway、列、索引、外键、数据库账号、跨库SQL或共享Entity。VM已验证独立content服务身份、真实MySQL、关闭门店读取、首图规则、字符串ID、缺失和溢出错误、跨范围与无签名拒绝、Gateway隔离、夹具清理及旧镜像回退恢复，数据库保持V4。

### platform消费者媒体公开读取（无结构变化）

公开内容读取只按完整路径查询`roamly_platform.media_asset`，复用既有唯一约束`uk_media_storage_path`。状态0（临时）与1（已绑定）允许读取，状态2（已删除）及不存在路径返回404；对象内容继续只存在私有SeaweedFS S3。该能力不写业务表、技术表、Outbox或Redis，不新增Flyway、表、列、索引、外键、数据库账号、跨库SQL或共享Entity。Gateway只转发固定GET路径，不持有platform数据库或S3凭据。

VM已验证真实上传、公开读取、删除后404和未知路径404；platform仍运行Flyway V3，既有媒体、审计和命令回执回归通过。部署与回滚未执行数据库降级、清表或数据卷删除。

### platform动态媒体摘要（无结构变化，已实现）

动态详情的内部摘要查询只读`roamly_platform.media_asset`，以content从自有`post_media`取得的媒体ID批量查询，并按请求顺序返回字符串ID、相对路径、MIME和宽高。历史关系指向的缺失记录按单体组装行为跳过；接口不读取对象内容，不改变媒体状态、绑定关系或清理标记，也不写业务表、技术表、Outbox或Redis。本子项不新增Flyway、表、列、索引、外键、数据库账号、跨库SQL或共享Entity。VM已验证真实MySQL顺序与缺失引用、独立服务身份及范围、无签名和跨范围拒绝、Gateway隔离、夹具清理、V4数据保留及旧镜像回退恢复。

### platform管理端事件票据与SSE（无MySQL结构变化，已实现）

本子项不新增或修改业务表、技术表、Flyway、索引、外键和数据库账号。30秒一次性票据只写platform独占的Redis数据库2，键前缀为`roamly:platform:event-ticket:`，值仅保存管理员字符串ID；消费使用原子`GETDEL`。权限与账号状态不保存在票据中，连接时由identity权威接口重读。Redis票据不是业务事实，不用于资金、库存、订单或权限的离线判断。

### platform实时刷新消费（无结构变化，已实现）

消费者只写既有`roamly_platform.event_consumption`，消费者名固定为`roamly-platform-realtime`，相同eventId由既有联合主键去重；SSE投递不写业务事实。无新增Flyway、表、列、索引、外键或数据库权限。VM真实重复投递后该eventId仍只有一条消费记录。刷新消息只提示客户端回查权威接口，不保存或覆盖订单、退款、结算、门店等事实。

### merchant审核与治理实时Outbox（无结构变化，已实现）

申请批准/驳回继续只写`merchant_application`、`merchant_account`及批准时的`shop`；门店治理继续只写`shop`与受影响`merchant_account`。同一本地事务向既有`event_outbox`追加`MERCHANT_REVIEWED`，不新增Flyway、表、列、索引、外键或数据库权限。事件ID由事件类型、聚合类型、聚合ID和业务幂等键生成稳定SHA-256；业务重放路径不再次追加。Broker确认只更新既有Outbox投递字段，platform继续只写自身`event_consumption`，没有跨库事务SQL。VM已验证消息服务中断不回滚已提交业务，恢复后原eventId完成确认且platform联合主键只保留一条消费记录。

### 管理员SSE会话失效事件（无结构变化，已实现于本实例）

identity复用既有`event_outbox`保存`AdminSessionInvalidated`，platform复用既有`event_consumption`去重；不新增Flyway、表、列、索引、外键、数据库账号或跨库SQL。管理员角色变化、停用、密码重置与`admin_user`修改共享identity本地事务，注销事件使用独立短事务。SSE连接仍只保存在platform进程内存，不成为业务事实。VM已验证Broker中断时账号停用和Outbox事实提交，恢复后沿用原eventId确认；强制重复投递后`roamly-platform-audit + eventId`联合主键仍只有一条消费记录。该结论仅覆盖当前platform实例，不表示多实例连接广播完成。

跨实例会话扇出已实现：仅新增Redis瞬时频道`roamly:platform:admin-session-invalidation`，不新增持久键、MySQL结构或Flyway。Redis频道不受数据库编号隔离，因此载荷除eventId、管理员字符串ID和固定原因外还带独立HMAC；其他内部服务即使持有共享Redis密码也不能伪造有效通知。权威事实仍是identity Outbox与platform Inbox。双实例VM验证真实注销后两个连接关闭而Inbox仍只有一条，伪造消息不改变连接。

业务刷新跨实例扇出子项已实现：新增的瞬时频道`roamly:platform:realtime-refresh`复用同一platform专用HMAC，不新增Redis持久键、MySQL结构、Flyway或数据库权限。共享`event_consumption`仍只保存`roamly-platform-realtime + eventId`一条事实；各实例的10分钟eventId去重只存在进程内存，不是业务数据。双实例VM已验证同一事件只保留一条Inbox事实，两个存活实例各投递一次，重复MQ消息不造成重复SSE提示。

merchant WebSocket子项已实现：连接和shopId映射只存在platform实例内存，复用merchant权威会话查询与既有签名Redis刷新频道，不新增Redis持久键、MySQL结构、Flyway、业务表或数据库权限。双实例VM验证共享`event_consumption`仍只有一条，两个同店连接各收到一次，异店连接不接收。连接、断线、PING/PONG与刷新提示均不修改交易和履约事实。

platform媒体XXL-JOB清理子项已实现：V4为`business_media_asset`新增`idx_business_media_status_expiry(status,expires_at,id)`，避免跨上传者有限扫描退化为全表排序；`media_asset`继续复用既有`idx_media_status_expire`。过期临时行以条件更新推进为已删除，`expires_at`或`expire_time`在对象删除成功前兼作重试标记；对象存储调用不进入数据库或Seata事务。V4、索引三列顺序、真实MySQL行状态、SeaweedFS对象删除、失败标记保留与恢复清除均已在VM验证。

XXL-JOB使用独立系统库`roamly_xxl_job`和独立账号，官方3.4.2脚本定义8张`xxl_job_*`系统表；这些表不计入51张业务表和各服务技术表，不建立跨库外键，也不向platform账号授权。VM已验证系统库初始化、Admin读取、容器重建持久化、`roamly-platform`执行器注册和启用的媒体清理任务；调度事实只写XXL-JOB系统库，媒体事实仍只由platform写入自有库。

2026-10-23虚拟机异常重启恢复时，`xxl_job_log`因原InnoDB页损坏未进入逻辑备份，其余七张系统表和调度配置已保留。部署脚本只接受上述官方表集合的子集，按固定校验的3.4.2脚本补建缺失表；存在集合外表时拒绝继续，不删除、重建或覆盖已有表。VM已核对八张系统表、九个任务定义及三个业务执行器注册。该恢复逻辑不改变51张业务表、服务库Flyway或数据归属；无法恢复的仅为旧`xxl_job_log`历史行。

同次恢复将原MySQL 8.4数据卷完整保留并制作物理副本，使用固定MySQL 8.4.11只读强制恢复实例导出九个业务库，再导入独立恢复卷`roamly-cloud_mysql-data-recovered-20261023`。当前九库表数、product/trade V2与正式下单四库夹具清理均已核对；Seata协调库按版本化脚本重建，业务服务未访问其他服务数据库。原卷和恢复档案仍保留，未执行卷删除或结构回退。

merchant实时Outbox调度切换不新增或修改Flyway、业务表、技术表、索引、外键和数据库账号。`merchantRealtimeDelivery`只领取既有`roamly_merchant.event_outbox`中本服务的`MERCHANT_REVIEWED`，调度定义写入独立`roamly_xxl_job.xxl_job_info`；merchant账号不获得XXL-JOB系统库权限，调度任务也不写申请、门店或账号事实。VM已验证任务停用时新事件保持`PENDING/attempts=0`，启用后确认，Broker中断时保留同一行并在恢复后继续确认；platform Inbox对该事件仍只保存一条消费记录。

merchant点评媒体后台恢复不新增Flyway、表、列、索引、外键或数据库账号。任务有限读取既有`event_outbox`中超过30秒、已提交且没有`ReviewMediaCommit`回执的每个点评最新变更，通过platform权威状态完成幂等确认，再向既有`command_deduplication`写成功回执。旧事件不会覆盖较新点评媒体操作，任务不修改`shop_review`、`shop_review_media`或`shop`事实。VM已验证platform停机期间绑定状态保持`PREPARED`且不生成成功回执，恢复后同一事件推进为`COMMITTED`并只生成一条回执。

merchant入驻提交窗口恢复复用既有`event_outbox`与`command_deduplication`，不新增Flyway或数据库对象。公开提交在platform绑定前以`REQUIRES_NEW`短事务写`MerchantApplicationSubmissionRequested`意图；merchant申请、账号状态和`ApplicationSubmissionRecovery`成功回执仍在同一本地事务提交。确定性4xx拒绝把意图标记为`ROLLED_BACK`，503或进程退出保留原意图。后台只处理每个申请最新、超过30秒且无成功回执的意图，并在锁定申请和账号后重新核对版本、状态与完整媒体集合。VM已验证platform先成功但merchant仍为草稿，以及platform停机两类窗口；恢复后申请与账号原子进入`PENDING`并只生成一条成功回执。

Prometheus指标基础不新增或修改任何MySQL/Redis/RocketMQ业务数据、Flyway、表、列、索引、外键或数据库账号。Micrometer只读取进程运行状态；Prometheus TSDB独占Compose卷`prometheus-data`，不属于51张业务表，也不得反向写入任一服务数据库。指标标签禁止包含Token、密码、手机号、请求正文、业务密钥或不受控业务ID。VM已验证五服务采集和独立卷运行，本子项标记“已实现”。

Grafana内网仪表盘不新增或修改任何业务数据库、Flyway、表、列、索引、账号、Redis数据或消息。其内置SQLite只保存Grafana自身配置与注释，独占Compose卷`grafana-data`，不属于51张业务表；预置数据源只读查询Prometheus，不能反向写入业务服务。VM已通过写入验证注释、强制重建容器、回滚前一SHA并恢复当前SHA证明该卷持续保留，本子项标记“已实现”。

Alertmanager内网路由不新增或修改业务数据库、Flyway、表、列、索引、账号、Redis或消息。告警和静默状态只进入独立`alertmanager-data`卷，不属于51张业务表，也不得作为业务判断依据。VM已验证静默跨容器强制重建、组件回滚和恢复时卷不删除，本路由子项标记“已实现”；当前仍没有外部通知渠道或其凭据。

Loki/Alloy集中日志子项不新增或修改业务数据库、Flyway、表、列、索引、账号、Redis或消息。Loki日志块和索引只进入独立`loki-data`卷，Alloy采集位置和发送状态只进入`alloy-data`卷，两者都不属于51张业务表且不得作为业务判断依据。VM已验证Loki中断恢复、两容器强制重建后的日志保留和Grafana查询，本子项标记“已实现”；没有删除或替换业务及观测数据卷。

Tempo/OTLP基础不新增或修改业务数据库、Flyway、表、列、索引、账号、Redis或消息。Trace WAL和块只进入独立`tempo-data`卷，不属于51张业务表，也不得参与权限、交易或履约判断。VM已验证合成Trace存储查询、强制重建持久化、跨SHA回滚恢复及Grafana代理搜索，本基础子项标记“已实现”；生产对象存储、高可用和异机备份未实现。

Gateway与merchant HTTP链路埋点不新增或修改业务数据库、Flyway、表、列、索引、账号、Redis或消息。Span只经Alloy写入`tempo-data`，不得包含用户、Token、手机号、请求正文、订单号或幂等键，也不得参与任何业务判断。VM已验证同一W3C Trace ID包含两个服务Span且业务响应正文未进入Trace，本首批子项标记“已实现”。

Gateway→platform→identity OpenFeign链路接入不新增或修改业务数据库、Flyway、表、列、索引、账号、Redis或消息。验收只复用identity管理员测试夹具和platform审计只读查询；Span仍只写`tempo-data`，不得携带管理员用户名、Token、请求/响应正文或服务身份密钥。服务证明对Trace上下文的规范化只影响签名字节，不写数据库或改变Outbox/Inbox事实。VM已验证三服务同Trace、两条父子服务边和敏感属性为空，本子项标记“已实现”。

部署产物一致性门禁只读取本地应用JAR和公共模块JAR，不连接MySQL、Redis、RocketMQ或对象存储，不新增Flyway及技术表。校验失败发生在远程上传前，不能修改任何业务事实或远程数据卷。

identity审计RocketMQ Trace传播不新增或修改业务数据库、Flyway、表、列、索引、账号或事件信封。W3C上下文只保存于Broker消息用户属性，platform仍以原eventId在既有event_consumption中去重，并在同一本地事务追加既有operation_audit_log事实；Trace存储仅进入tempo-data，不得覆盖审计事实或参与权限判断。源码、本地测试和VM父子Span与业务事实联合验收均已完成，本子项标记已实现。

XXL-JOB任务Trace不新增或修改业务数据库、Flyway、表、列、索引、账号、调度表或事件信封。五个现有处理器只在执行线程创建新的OpenTelemetry根Span，Trace存储仅进入`tempo-data`，调度结果仍由原`xxl_job_log`记录，业务事实仍由各服务自有数据库写入。VM已验证五个成功根Span、platform媒体失败状态和恢复成功；验收夹具已删除，本子项标记“已实现”。

trade应用Trace不新增或修改业务数据库、Flyway、表、列、索引、账号、Redis键规则或服务身份。消费资格仍只读取`roamly_trade.user_voucher`，Span只写`tempo-data`且不参与资格判断；真实无资格点评保持403且未写`shop_review`，merchant→trade父子Span已在VM验收，本子项标记“已实现”。

merchant实时RocketMQ Trace不新增或修改业务数据库、Flyway、表、列、索引、账号、事件信封或Redis扇出键。W3C上下文只进入RocketMQ消息用户属性，既有`event_outbox`确认与platform `event_consumption`去重继续作为业务可靠性事实。VM已验证申请状态、版本、Outbox确认、单条Inbox与父子Span，测试事实已清理，本子项标记“已实现”。

### content分区目录与关注基线（无结构变化）

content首个运行切片复用V1既有`content_section`与`section_follow`，没有新增表、列、索引或跨库外键。V3以前向迁移写入与单体开发基线相同的5条稳定官方分区字典，固定ID、编码、名称、说明、探店标志、启用状态和排序，不覆盖既有行。`content_section`仅返回`status=1`，按`sort,id`升序；`section_follow`以`user_id,section_id`唯一索引保证并发关注幂等。`user_id`只保存identity返回的权威消费者ID，content不读取identity数据库、不共享用户Entity或会话存储。

VM以`8871033`在真实独立`roamly_content`库完成V1/V2/V3前向迁移，Flyway三版本均成功；实际共8张业务表、4张服务技术表和1张Flyway历史表。5条官方分区与单体基线逐项一致，并发关注后唯一关系为1、重复取消后为0；merchant数据库账号访问content库被拒绝。回退`700d5fc`再恢复`8871033`不修改迁移历史、业务行或数据卷。

### content用户关注基线（无结构变化）

用户关注切片复用V1既有`follow`表和`uk_follow_user_target(user_id,follow_user_id)`，不新增Flyway、表、列、索引或跨库外键。content是关注事实唯一写入方；当前用户ID由identity实时会话返回，共同关注仅在content库对两组关系求交，再用受控`identity.consumer.summary`逐项读取`id/nickName/icon`。外部Bearer不用于摘要读取，identity数据库不被content访问。关注与取消保持幂等，关系写入只进入本地短事务。

VM以`6865a59`验证三个并发关注只形成一条关系、共同关注由content关系与identity三字段摘要联合返回、重复取消归零、自关注和未预校验目标保持单体结果、全部夹具清理。数据库仍为8张业务表、4张技术表及1张Flyway历史表，迁移版本保持V1/V2/V3；本子项标记“已实现”。

### content动态点赞基线（无结构变化，已实现）

动态点赞切片复用V1既有`post`、`post_like`及`uk_post_like_post_user(post_id,user_id)`，不新增Flyway、表、列、索引或跨库外键。content是点赞关系和帖子冗余`liked_count`的唯一写入方；关系首次插入与计数加一、关系真实删除与计数减一分别在同一个content本地事务完成，重复命令不改变计数，减法使用`GREATEST(liked_count - 1, 0)`。列表按`post_like.create_time,id`升序，identity只提供受控用户摘要，历史用户已删除时仍按单体规则显示占位。VM真实V1/V2/V3库验证三个并发点赞最终只有一条关系且`liked_count=1`，加入历史占位关系后重复取消当前用户只把计数从2降到1；全部帖子、关系和用户夹具清理完成，迁移版本和13张含技术元数据表的总量不变。本子项标记“已实现”。

### content评论点赞基线（无结构变化，已实现）

评论点赞复用V1既有`post_comment`、`post_comment_like`及`uk_comment_like_comment_user(comment_id,user_id)`。content唯一写入关系和`post_comment.liked_count`；评论行在本地事务内以`FOR UPDATE`锁定，首次关系插入才加一，真实关系删除才减一且不低于零。没有新增迁移、表、索引或跨库外键。VM真实V1/V2/V3库验证三个并发点赞只有一条关系且计数为1，重复取消后关系和计数均为0；评论、关系、帖子和用户夹具全部清理，迁移历史及表总量不变。本子项标记“已实现”。

### content评论主流程基线（无结构变化，已实现）

评论创建、回复、游标查询和逻辑删除复用V1既有`post`与`post_comment`。content是正文、层级、状态及`post.comment_count`、根评论`reply_count/author_replied`的唯一写入方；根评论创建和动态计数、回复创建和两级计数、回复删除和两级计数分别在同一个content本地事务提交。删除根评论保留行作为仍有有效回复时的展示锚点，正文置空；没有新增迁移、表、列、索引、外键或跨库SQL。VM真实V1/V2/V3库验证创建、嵌套回复、HOT/LATEST与回复游标、删除占位、计数、作者参与、故障期间无写入和全部夹具清理，迁移历史与13张含技术元数据表的总量不变。本子项标记“已实现”。

### content动态删除基线（无结构变化，已实现）

动态删除继续使用V1的`post.status`：`0`为正常、`1`为审核隐藏、`2`为作者删除。删除命令只把当前作者的正常动态条件更新为`2`，保留`post_media`、`post_like`、`post_comment`及冗余计数作为历史事实。本子项不新增迁移、索引或跨库约束。VM真实V1/V2/V3库已验证状态更新、历史关系与计数保留、故障无写入和夹具清理，表总量及迁移历史不变，本子项标记“已实现”。

### content动态详情基线（无结构变化，已实现）

动态详情只读`roamly_content.post`、`post_media`、`post_like`、`follow`和`content_section`。作者、媒体与门店分别由identity、platform和merchant的最小权威查询提供；content不读取其他服务数据库，不写投影，也不建立跨库外键。历史媒体缺失时跳过，历史门店缺失时展示为空，停用分区和非营业门店不覆盖已发布动态的历史展示。本子项不新增Flyway、表、列、索引、数据库账号或跨库事务。VM已验证四个独立数据库只读组装、三类下游故障、事实不变、夹具清理和镜像回退恢复，本子项标记“已实现”。


### content动态更新与platform V5（已实现）

content继续只写既有`post`、`post_media`、`event_outbox`和`command_deduplication`，没有新增content表、跨库外键或跨库SQL。更新在一条本地事务中以`FOR UPDATE`锁定正常动态，条件替换可编辑列与有序媒体关系，并追加`PostChanged` Outbox；platform确认回执写入content既有命令去重表。

platform V5新增`media_post_binding_state`技术表：`post_id`为主键，`operation_id`唯一，保存owner、前一媒体ID JSON、目标媒体ID JSON和`PREPARED/COMMITTED/ROLLED_BACK`状态。`media_asset.bound_type=1`继续表示动态，准备只绑定新增临时POST媒体，提交才把移除项推进为已删除，回滚只释放本次新增项。该表不保存content动态正文或关系事实，不建立跨库外键。VM已前向执行V5，并以真实MySQL和对象存储验证准备、回滚、提交、幂等冲突、权威快照、旧媒体删除、提交窗口恢复与夹具清理；content跨版本回退期间V5不降级且platform保持健康，因此状态为“已实现”。

### content动态发布（已实现）

本子项复用`post`、`post_media`、`event_outbox`和`command_deduplication`，不新增表或迁移。动态ID由content在远程媒体准备前生成并显式写入`post.id`；`post_media`保持媒体唯一约束和有序`sort`。创建事实与`PostChanged(action=CREATED)` Outbox处于同一content本地事务，platform仅持有媒体绑定状态，不写content事实。VM已用真实四库验证普通与探店创建、媒体顺序、Outbox、确认回执、故障无脏写及夹具清理，因此状态为“已实现”。

### product商户空草稿与操作审计（已实现，无结构变化）

公开创建只在product本地事务写既有`voucher_product`和`event_outbox`；草稿使用V1既有字段，审计事件使用V2既有技术表。platform消费成功后只写自身既有`event_consumption`、`operation_audit_log`和`command_deduplication`。没有跨库SQL、共享事务连接、新表、列、索引、外键或Flyway迁移。VM已核对六组商品与Outbox事实、重复eventId只产生一条Inbox和审计事实、Broker中断后的原事件恢复以及夹具清理；product迁移仍为V1/V2，platform保持V5。

### platform V6 团购商品媒体恢复状态（已实现）

`business_media_voucher_binding_state`是platform独占技术表：`product_id`为主键，`operation_id`唯一，保存商户账号、前一封面/详情ID、目标封面/详情ID和`PREPARED/COMMITTED/ROLLED_BACK`状态。准备、媒体条件绑定、命令去重和恢复状态共享platform本地事务；提交只把前一集合减目标集合推进为待对象清理，回滚只把本次新增项恢复为临时媒体。该表不保存商品业务字段、不建立跨库外键，也不改变51张业务表归属。VM已验证V6前向迁移、准备/回滚/替换/幂等恢复、旧媒体清理标记和夹具清理；旧V5应用在V6数据库上健康回退，恢复当前镜像后内部契约可用，未执行数据库降级。

### product商户商品完整快照编辑（已实现，无结构变化）

product更新只写既有七张商品事实表、`event_outbox`和`command_deduplication`。`voucher_product`以`id + shop_id + version + review_status`条件更新并把版本加一、库存恢复为新总库存、审核状态恢复DRAFT；六类子表先按商品删除再按完整请求重建。更新审计与媒体恢复凭据和商品事实同一product本地事务提交。platform只通过V6恢复协议写自有媒体元数据和恢复表，不建立跨库外键或共享连接。本子项不新增表、列、索引、账号或Flyway。VM已核对七张商品事实表、Outbox、去重恢复记录和platform媒体状态；product仍为V1/V2，platform仍为V6，回滚期间未执行数据库降级或删除数据卷。本子项标记“已实现”。

### product商户提交审核（已实现，无结构变化）

提交审核只在既有`voucher_product`中写`review_status`、`sale_status`、`available_stock`、`submission_idempotency_key`、`submission_request_fingerprint`、`submitted_at`和`version`，并在同一product本地事务追加`event_outbox`。套餐完整性只读`voucher_package_item`，不复制媒体、商户或订单事实，不新增表、列、索引或Flyway。VM已核对DRAFT到PENDING事实、可用库存重置、同键并发单写、提交Outbox、platform Inbox与审计单写、故障恢复和夹具清理；product仍为V1/V2，platform仍为V6，回滚期间未执行数据库降级或删除数据卷。本子项标记“已实现”。

### product平台补贴治理（已实现，无结构变化）

平台补贴命令只按`id + version`更新既有`voucher_product.platform_discount_amount`与`version`，并在同一product本地事务追加`event_outbox`。管理员身份和权限来自identity权威接口；历史订单、用户券和财务快照不回写。不新增表、列、索引、外键或Flyway。VM真实MySQL已验证设置、取消、并发和identity故障均只产生允许的事实，product仍为V1/V2、platform仍为V6，回滚与恢复未执行结构降级或删除数据卷。

## 2026-10-22 管理端商品审核查询（已实现，无结构变化）

本切片只读 `roamly_product.voucher_product` 及其既有子表，由merchant权威批量返回 `shop` 与每店 `role=TENANT` 的 `merchant_account` 最小摘要，并由platform返回既有商品媒体摘要。未新增或修改表、字段、索引、外键、初始化数据与Flyway版本；product仍禁止读取merchant或platform数据库。VM已验证GET前后product、merchant和platform目标事实不变，Flyway保持product V2、merchant V4、platform V6。

### product管理端审核决策（已实现，无结构变化）

审核通过与驳回只更新既有`voucher_product.review_status`、`sale_status`、`rejection_reason`、`review_decision`、`review_idempotency_key`、`review_request_fingerprint`、`reviewed_at`、`reviewer_admin_id`和`version`，并在同一product本地事务追加`event_outbox`。未新增表、字段、索引、外键或Flyway；历史审核人名称由identity权威摘要即时读取，不复制到product。VM已核对真实MySQL状态、指纹、版本、审核人、Outbox、platform Inbox与审计事实，Flyway保持product V2、platform V6，回滚与恢复未执行结构降级或删除数据卷。

### product商户商品下架（已实现，无结构变化）

下架命令只更新既有`voucher_product.sale_status`、`review_idempotency_key`、`review_request_fingerprint`和`version`，并在同一product本地事务追加既有`event_outbox`。`review_request_fingerprint`继续使用V1的`char(64)`；为兼容最长500字下架原因，应用对单体的完整幂等语义串再做SHA-256后存储，不扩大字段或修改既有迁移。未新增表、列、索引、外键、账号或Flyway。VM已核对真实MySQL状态、版本、幂等事实、10个商品夹具、5个Outbox事件、platform Inbox和审计事实，清理后无测试夹具残留；Flyway保持merchant V4、product V2、platform V6，三服务回滚与恢复未执行结构降级或删除数据卷。

### product商户草稿删除（已实现，无结构变化）

删除命令由trade自有`voucher_order`权威判断订单存在性，product不读trade数据库。满足从未提交DRAFT且无订单后，product在同一本地事务删除既有`voucher_package_item`、`voucher_product_detail`、`voucher_product_tag`、三张券型规则表和`voucher_product`，并向既有`event_outbox`追加审计事实、向既有`command_deduplication`保存platform媒体确认恢复凭据。媒体确认后删除该临时凭据，platform使用既有`business_media_voucher_binding_state`推进空目标集合并释放旧对象。未新增表、字段、索引、外键或Flyway；VM已核对真实product、trade、platform与merchant数据库事实、七表删除、订单阻断、恢复凭据清理、媒体提交、Inbox与审计，并确认product/trade保持V2、platform保持V6。

## 2026-10-23 product交易权威能力（已实现）

本子项不新增表、列、索引、外键、数据库账号或Flyway。购买快照和三个数量命令只读写product自有`voucher_product`；服务签名nonce与命令成功回执复用product自有`command_deduplication`。库存、销售状态、销量和版本在同一product本地事务提交；trade不能写product表，product不读trade订单表。VM已验证真实MySQL条件更新、同键回执、异请求冲突、双请求并发单赢家、失败事务无成功回执、V2迁移不变、夹具清理及跨版本回滚恢复，因此标记“已实现”。

### 阶段14订单确认只读切片（已实现，无结构变化）

本切片不新增表、列、索引、外键、数据库账号或Flyway。trade只读取自有`voucher_order`与`user_voucher`：按用户和商品汇总`PENDING_PAYMENT`、`PAID`订单数量，并排除已产生`EXPIRED`或`REFUNDED`券的订单，保持单体限购占用口径。identity、product和merchant分别提供消费者会话、商品购买快照和门店营业确认；任何服务都不跨库查询或返回Entity。

VM已核对真实历史限购SQL、确认前后目标表零写入和跨库夹具清理，trade保持V2、merchant保持V4；旧版本回滚和当前恢复均未执行数据库降级或删除数据卷。订单确认子项标记“已实现”，阶段14仍因正式订单、库存事务和延迟关单未完成而保持“开发中”。

### 阶段14正式下单（已实现，无结构变化）

本切片不新增或修改表、列、索引、外键、账号与Flyway。trade在既有`voucher_order`保存订单ID、用户、商品、门店、标题、数量、单价、总价、商户补贴、平台优惠、实付、来源、渠道、待支付状态、售后状态、15分钟支付截止、幂等键、请求指纹与时间；`user_id + idempotency_key`唯一约束作为跨实例幂等最终边界。正式下单限购只按trade自有`voucher_order`统计所有非取消订单，不复用订单确认页会排除过期/退款券的查询。

product仅通过自身`voucher_product`条件更新预占库存并写自身`command_deduplication`；条件新增快照`version`匹配，不改变结构。trade在同一本地分支向既有`event_outbox`追加带Seata XID的`OrderCreated`，全局结果明确前保持`global_outcome=UNKNOWN`。两库各自既有`undo_log`承载AT回滚，服务之间没有跨库SQL、共享连接或跨库外键。VM已验证真实业务库提交、trade分支失败的跨库回滚、末库存并发单赢家、命令回执回滚、undo与协调器活动行清理及四库夹具清理；此下单切片运行时product与trade均为Flyway V2。本创建切片标记“已实现”，过期关单与库存返还补偿已在后续trade V3切片实现，阶段14仍因15分钟延迟关单未完成而保持“开发中”。

### 阶段14过期关单补偿（已实现，trade V3）

trade按既有`voucher_order.status/payment_expire_time`筛选过期待支付订单，以条件更新推进为`CANCELED`；同一trade分支向既有`event_outbox`追加`OrderClosed`。V3只新增`idx_order_status_payment_expire(status,payment_expire_time,id)`，使30秒有限扫描按过滤与排序顺序使用同一索引，不修改字段、业务事实或约束。product复用既有库存返还SQL和`command_deduplication`，以订单ID派生稳定幂等键。两服务通过既有`undo_log`加入Seata AT事务，不新增表、列、外键或数据库账号。XXL-JOB定义只写独立`roamly_xxl_job`系统库。VM已验证V3迁移历史与索引列顺序、依赖中断回滚、恢复后两库原子提交、重复执行去重、夹具清理及跨版本回滚恢复，本子项标记“已实现”。

### 阶段14十五分钟延迟关单（已实现，无结构变化）

正式下单继续只写trade既有`voucher_order`和`event_outbox`，但同一XID下新增一条`OrderCloseScheduled` Outbox；其绝对投递时间等于订单既有`payment_expire_time`。延迟消费者复用trade既有`event_consumption`，主键`consumer_name,event_id`负责重复投递去重；该行与订单条件关单、`OrderClosed` Outbox处于同一本地分支，product仍只写自身`voucher_product`、`command_deduplication`和`undo_log`。没有新增表、列、索引、外键、数据库账号或Flyway，trade仍为V3。VM已核对真实Inbox、订单、Outbox、库存与命令回执，以及Broker/product中断回滚恢复和夹具清理，本子项及阶段14标记“已实现”。

`voucher_order.payment_expire_time`的结构真源为未声明小数位的MySQL `TIMESTAMP`，因此订单快照与`OrderCloseScheduled.payload.deliverAt`统一到秒精度；消费者也按秒核对数据库权威截止时间，避免驱动落库截断后把同一秒内的小数秒事件误判为篡改。`event_consumption.consumer_name`使用真实消费组`roamly-trade-order-delay-consumer`，未改变主键、列或Flyway版本。

### 阶段15支付准备（已实现，无结构变化）

支付准备只按`voucher_order.id + user_id`读取trade自有订单的交易状态、实付金额和支付截止时间，不访问finance数据库，也不写`payment_transaction`、`user_voucher`、`fund_ledger_entry`或任何Outbox。未新增表、列、索引、账号或Flyway，trade仍为V3；VM已验证调用前后订单、券和Outbox行数及内容不变，测试夹具清零。单体支付并发缺陷通过订单行`FOR UPDATE`修正，同样不改变单体结构；微服务支付确认实现时必须沿用该锁顺序并由Seata协调finance、trade和product分支。

### 阶段15 finance运行基线（已实现，无结构变化）

finance应用只加载`roamly-finance/src/main/resources/db/migration`，数据源固定为`roamly_finance`和同名受限账号。V1仍拥有9张资金业务表，V2仍拥有`undo_log`、Outbox、Inbox和命令去重表；本切片不增加迁移、不创建种子数据，也不访问trade或product数据库。VM已确认表集精确匹配、Flyway V1/V2成功、9张业务表均为空，finance账号读取`roamly_trade.voucher_order`被MySQL以1142拒绝。

### 阶段15 finance支付事实与V3（已实现）

finance V3为`payment_transaction`增加存储生成列`completed_order_id`：仅当状态为`SUCCEEDED`、`PARTIALLY_REFUNDED`或`REFUNDED`时映射`order_id`，其他尝试保持NULL；唯一索引`uk_payment_transaction_completed_order`确保不同业务幂等键也不能为同一订单形成两条完成支付生命周期。失败支付仍允许按不同幂等键追加，不改变单体业务状态机。

签名支付命令只写finance自有`payment_transaction`、成功时写一条`fund_ledger_entry(PAYMENT_FROZEN/CREDIT)`，并复用`command_deduplication`保存成功回执和内部nonce。成功分支必须存在调用方传播的Seata XID；失败Mock事实可在finance本地事务提交。VM已完成V3前向迁移、成功与部分退款双行的1062唯一冲突、失败事实/回执同事务、三服务成功提交和末端故障回滚、全部夹具清理、旧V2应用回退和当前恢复。

### 阶段15支付全局编排（已实现，无结构变化）

本切片不新增表、列、索引、账号或Flyway。trade继续只写既有`voucher_order`、`user_voucher`和`event_outbox`：订单行锁串行裁决支付与关单，`uk_user_voucher_order(order_id,sequence_no)`保证订单内每个券序号只发一次，券码及摘要唯一约束处理随机碰撞；每张券固定商品售价、商户补贴、平台优惠和顾客实付分摊，余数进入最后一张。product继续通过既有`voucher_product.sold_count/version`和`command_deduplication`幂等累计销量；finance继续通过既有V3完成支付唯一约束、支付幂等键、`business_event_id=ORDER-{orderId}`账本事实和`command_deduplication`防止重复成功与重复冻结。

finance新增的支付事实解析是只读查询：先按`order_id + idempotency_key`读取首次尝试，未命中才读取该订单的完成支付生命周期；不写数据库。公开幂等键不会直接跨服务传输，trade使用`SHA-256(orderId + "|" + publicKey)`作为finance内部命令键，使不同订单可继续复用相同公开键。VM已验证三库Seata成功提交、末端故障回滚与同键恢复、唯一完成事实、两张用户券、销量、冻结账本、三类Outbox、事务技术表最终清零及夹具清理；支付先锁订单与延迟关单先推进两种顺序也均只提交一个合法结果，且库存命令、Inbox与账本无重复。本验收未新增表、列、索引、外键或Flyway，trade保持V3、finance保持V3、product保持V2。

### 阶段16券码核销预览（已实现，无结构变化）

本切片不新增表、列、索引、数据库账号或Flyway。trade只按`user_voucher.voucher_code_hmac`唯一索引读取券ID、商品ID、门店ID、末四位、剩余次数、状态和有效期，不读取或返回完整券码；product只按主键读取自身`voucher_product`并生成核销展示快照。唯一新增状态是trade独立Redis逻辑库中的`roamly:redemption:preview:{token}`临时键，值仅含券、门店、商户账号ID和核销方式，TTL固定五分钟，不是业务事实。预览不更新`user_voucher`，也不插入`voucher_redemption`、`fund_ledger_entry`或`event_outbox`。VM已验证业务行和Redis夹具全部清理，trade保持V3、product保持V2、merchant保持V4。

### 阶段16固定二维码与扫码预览（已实现，无结构变化）

本切片复用trade既有`user_voucher_qr_code`，不新增表、列、索引、数据库账号或Flyway。消费者第一次打开可用券时按`voucher_id`唯一约束惰性创建固定`token_key`、版本和到期时间，并发首次创建以唯一约束仲裁后读取胜出记录；后续返回同一HMAC签名令牌。商户扫码预览只按`token_key`读取二维码绑定关系，验证签名、到期时间、用户绑定、券状态、门店范围和商品展示快照，再写入五分钟`QR_CODE` Redis预览上下文；不更新用户券，不插入核销、账本或Outbox。VM已核对一券一行、重复签发稳定、预览前后券/二维码/核销/Outbox/账本事实不变，并清理业务与Redis夹具；trade仍保持V3。

### 阶段16确认核销防重（已实现，trade V4）

trade V4为`voucher_redemption`增加可空`preview_token_hash char(64)`和唯一索引`uk_voucher_redemption_preview_token`。仅保存一次性预览令牌SHA-256，不保存明文；历史行保持NULL且MySQL唯一索引允许多条NULL。该索引与既有`uk_voucher_redemption_shop_key`分别约束“同预览不能换键重复核销”和“同门店同幂等键只写一条”。`user_voucher`仍以条件更新递减剩余次数，finance仍只追加既有`fund_ledger_entry`，两库不新增外键、跨库SQL或共享Entity。VM已验证V1至V4前向迁移、索引存在、Redis预览键重现后跨幂等键仍由数据库拒绝、旧trade镜像在V4结构上健康回退以及当前镜像恢复；未执行结构降级或删除数据卷。四库业务夹具清零，本节标记“已实现”。

### 阶段16核销撤销（已实现，无新增DDL）

撤销复用trade既有`voucher_redemption.status/reversal_reason/reversed_by_account_id/reversed_time`和`user_voucher.remaining_use_count/status/use_time`，在核销行与券行`FOR UPDATE`后条件更新；不新增列、索引、表或Flyway版本。用户券事件版本从永久核销记录数与已撤销次数计算，不依赖Outbox保留周期。finance复用既有`fund_ledger_entry`追加`REDEMPTION_REVERSED`和`SERVICE_FEE_REVERSED`，并只读自身`voucher_refund/voucher_refund_item/settlement_item`作为失败关闭门禁。VM已确认trade保持V4、finance保持V3、两库无跨库SQL/外键/共享Entity，提交与注入回滚后`undo_log`及协调器活动行均清零，业务夹具清零；证据见`docs/verification/trade-redemption-reversal.json`。

### 阶段17消费者退款申请（已实现子项）

trade V5只为`user_voucher`增加`refund_anytime`与`refund_expired`两个非空布尔快照，发券时从product购买快照固化；后续退款资格不读取商品当前状态，也不让展示投影覆盖历史规则。finance V4只为`voucher_refund`增加可空`product_title`，申请时由trade订单快照提供。退款预占固定先锁订单、再按券ID升序锁券，trade只写自身券状态和订单售后聚合；finance只写自身退款主表、逐券明细、执行尝试和Outbox。两库不增加外键、跨库SQL、共享Mapper或共享Entity。

本地迁移与五模块307项聚合回归已通过；VM已确认product V2、trade V5、finance V4，退款规则从product购买快照固化到trade发券事实，退款商品标题再从trade订单快照固化到finance。真实双库提交、末端finance插入故障回滚、账号跨库拒绝、技术表清零、夹具清零及上一版本回退/当前恢复均通过，证据见`docs/verification/finance-refund-request.json`。本节仅把退款申请数据切片标记“已实现”；后续Worker租约、渠道结果、资金冲回不在本节范围。独立新库假设下不执行旧生产券规则在线回填。

### 阶段17消费者退款查询（已实现，无结构变化）

退款列表、详情和时间线只读finance既有`voucher_refund`、`voucher_refund_item`和`voucher_refund_attempt`。列表按既有`user_id`、`status`、`created_time`和`id`过滤排序并批量读取明细；详情以`id + user_id`隐藏越权资源；时间线从既有申请、审核和执行时间字段投影。没有新增或修改表、列、索引、外键、账号、初始化数据或Flyway，finance继续保持V4。VM已对全部查询前后业务事实逐行比对且零变化，并完成V4、跨库拒绝、夹具清零、上一finance版本回退和当前恢复；证据见`docs/verification/finance-refund-query.json`，本节标记“已实现”。

### 阶段17管理端退款只读工作台（已实现，无结构变化）

管理端列表、详情和时间线继续只读finance既有`voucher_refund`、`voucher_refund_item`和`voucher_refund_attempt`。工作队列只组合既有`decision_status`与`execution_status`，`PROCESSING`队列包含`PROCESSING/RETRY_WAITING`；列表继续按`created_time DESC,id DESC`分页并批量加载明细。没有新增或修改表、列、索引、外键、数据库账号、初始化数据或Flyway，finance结构版本保持V4。VM已对九笔覆盖全部队列的夹具执行查询前后逐行比对且零变化，并完成V4、跨库拒绝、夹具清零和双服务跨版本恢复；证据见`docs/verification/finance-admin-refund-query.json`，本节标记“已实现”。

### 阶段17管理端退款审核与finance V5（已实现子项）

finance V5新增`refund_order_decision_guard`协调表，只有`order_id`主键和创建时间，不保存退款业务状态。审核事务先按不可变退款快照取得订单ID、锁协调行，再锁`voucher_refund`；取得协调锁后，对同订单其他活动退款使用`FOR UPDATE`当前读，不能沿用锁等待前由普通快照查询建立的旧视图。同订单多笔审核因此按固定顺序串行，避免并发驳回都跳过最终售后汇总。finance继续独占退款、明细、尝试和Outbox，trade继续独占订单与券；服务之间只传字符串ID、审核决定、逐券`redeemed`快照和是否需要重算订单汇总，不存在跨库SQL或共享Entity。

审批通过在同一Seata全局事务中把finance推进为`PROCESSING/MANUAL_APPROVED/WAITING_EXECUTION`、生成唯一执行尝试和版本化Outbox，并由trade确认订单`REFUNDING`且券继续保持预占。驳回把finance推进为`REJECTED/NOT_STARTED`、明细置失败，由trade按快照恢复`USED/UNUSED`；没有其他活动退款时，trade使用自身券事实重算`REJECTED/PARTIALLY_REFUNDED/REFUNDED`。VM已完成V5前向迁移、真实提交、末端失败双库回滚、同订单并发、finance账号跨库拒绝、夹具清零、V4旧镜像兼容和当前恢复；未执行结构降级或删除数据卷，本子项标记“已实现”。

### 阶段17退款渠道执行与账本冲回（已实现，无新增DDL）

本切片复用finance V1既有`voucher_refund_attempt.lease_owner/lease_until/next_retry_at/retry_count`完成短租约、过期恢复和重试，复用`voucher_refund`、`voucher_refund_item`和`payment_transaction`保存结果，不新增或修改表、列、索引、外键、账号或Flyway。执行尝试表的`retry_count`表示实际渠道调用次数，领取租约时递增；退款主表的同名字段表示已安排的重试次数，首次成功保持0，只在待定或可重试失败结果后同步。trade继续只写既有`user_voucher`和`voucher_order`，finance账号不读取trade数据库，trade账号不读取finance数据库。

成功结果向`fund_ledger_entry`追加唯一业务事件：退款主冲回使用`REFUND-{refundId}/REFUND_REVERSED/DEBIT`，已核销逐券收入冲回使用`REFUND-ITEM-{refundId}-{itemId}/REFUND_REVENUE_REVERSED/DEBIT`，服务费返还使用同逐券事件的`SERVICE_FEE_REFUNDED/CREDIT`。既有`business_event_id + entry_type + account_side`唯一约束提供数据库幂等，历史账本不更新。RocketMQ Inbox、Outbox和命令去重继续复用V2技术表；XXL-JOB调度只写独立系统库。VM已验证真实MySQL三类唯一账本、Seata末端故障双库回滚、Broker恢复、重复事件去重和夹具清零，证据见`docs/verification/finance-refund-execution.json`；本节标记“已实现”。

### 阶段18管理端服务费与账本查询（已实现子项，无新增DDL）

本切片只读finance V1既有`fund_ledger_entry`，且只追加/关闭既有`commission_rule`历史规则；幂等更新复用V2 `command_deduplication`。不新增表、列、索引、外键、数据库账号或Flyway，finance保持V5。账本查询以`occurred_time,id`倒序，平台总览按分录类型在finance单库汇总；不读trade、merchant或discovery库，不把投影用于资金判断。VM已核对真实MySQL并发单赢家、V5迁移历史、finance账号跨库拒绝、账本与规则夹具清理以及旧版本回滚/当前恢复；未执行数据库降级或删除数据卷。

### 阶段18商户累计资金与服务费政策（已实现子项，无新增DDL）

商户累计摘要仅按merchant权威返回的`shopId`筛选finance V1 `fund_ledger_entry`；当前服务费仅按同一门店读取finance V1 `commission_rule`，门店规则未命中时读取平台默认规则。无客户端门店参数、跨库Join、共享Mapper、复制Entity或展示投影参与资金判断。VM已核对两门店真实账本隔离、规则优先级、merchant V4、finance V5、finance账号跨库拒绝、四类夹具清零以及旧版本回滚/当前恢复；未执行DDL、数据库降级或删除数据卷。

### 阶段18商户自然日收银与finance V6（已实现子项）

trade日汇总只读自身`voucher_redemption`，以`shop_id + status + redeemed_time`使用V1既有`idx_voucher_redemption_shop_status_time`，在数据库内计算去重券数、正核销次数及六类金额快照。finance只读自身`voucher_refund`和`voucher_refund_item`：成功退款金额按退款主单的`approved_amount`优先、否则`amount`汇总；退款券数另行按逐券明细去重，禁止通过连接重复累计主单金额。finance V6新增`idx_voucher_refund_shop_processed(shop_id,processed_time,id)`，仅优化权威门店闭开自然日区间查询，不修改业务字段、约束、事实或历史迁移。VM已完成V5到V6前向迁移、三列索引存在性、真实多券退款防放大、跨库拒绝、旧镜像在V6结构上启动及当前恢复；未降级数据库或删除数据卷。证据见`docs/verification/finance-merchant-today.json`，状态为“已实现”。

### 阶段18结算批次查询与finance V7（已实现子项）

四条公开列表/详情只读finance V1既有`settlement_batch`，不连接`settlement_item`、`settlement_attempt`或其他服务数据库，不写结算状态。管理员列表按`settlement_date,id`倒序，finance V7为其增加`idx_settlement_batch_date_id(settlement_date,id)`；商户列表以权威`shop_id`过滤并复用既有`uk_settlement_batch_shop_date(shop_id,settlement_date)`。详情的商户门店条件直接进入参数化SQL，跨店与不存在不泄露差异。V7不增加表、列、外键或业务字段。VM已完成V6到V7前向迁移、双列索引顺序、finance账号跨库拒绝、查询前后事实逐列不变、全部夹具清零、V6旧镜像在V7结构上健康回退及当前恢复；未降级数据库或删除数据卷。证据见`docs/verification/finance-settlement-query.json`，状态为“已实现”。

### 阶段18 T+1结算生成与finance V8（已实现子项）

V8仅在`settlement_item(ledger_entry_id)`增加唯一索引`uk_settlement_item_ledger_entry`。原V1的`uk_settlement_item_batch_ledger(batch_id,ledger_entry_id)`只能阻止同一批次内重复，无法阻止并发生成的两个批次重复引用同一账本；V8将“同一不可变账本最多结算一次”下沉为数据库最终栅栏。没有新增表、列、外键、跨库SQL或共享Entity。生成事务先锁定前一自然日且不在任何明细中的合资格账本，再写`settlement_batch/settlement_item/settlement_attempt`；结算渠道调用不持有数据库事务。VM已验证V7存量库前向迁移、唯一索引结构、重复任务不新增批次/明细/尝试、夹具清零、V7旧镜像在V8结构上健康运行及当前恢复；未降级数据库或删除数据卷。证据见`docs/verification/finance-settlement-generation.json`。

### 阶段18结算失败重试（已实现子项）

公开重试复用V1既有`settlement_batch`和`settlement_attempt`，不新增Flyway、表、列或索引。`settlement_attempt.idempotency_key`的全局唯一约束是跨批次并发竞争的最终栅栏；应用同时核对既有尝试的`batch_id`，同键同批次视为重放、同键跨批次返回冲突。新尝试先插入，再将锁定的失败批次条件推进为处理中；唯一键冲突后通过`FOR UPDATE`当前读观察赢家，避免可重复读快照不可见。任一步失败由本地事务整体回滚，不改写`settlement_item`或历史尝试。VM已验证两批次同键并发只有一个成功、败方保持`FAILED`且没有新增尝试或明细，V8不变、跨库读取拒绝、夹具和事件记录清零；证据见`docs/verification/finance-settlement-retry.json`，状态为“已实现”。

### 阶段18 finance同步导出（已实现子项，无新增DDL）

finance导出只读本库V1既有`voucher_refund`、`fund_ledger_entry`和`settlement_batch`，每类查询按主键升序并限制读取10001行，用额外一行判定单次10000行上限。没有新增或修改表、列、索引、外键、数据库账号、初始化数据或Flyway，结构版本继续为V8；不连接merchant、product、trade、platform数据库，不共享Entity，不写任何业务或技术事实。VM已验证真实三类事实、10001行拒绝、V8、finance账号跨trade库1142拒绝、全部夹具清零及旧镜像回退/当前恢复，证据见`docs/verification/finance-export.json`，状态为“已实现”。

### 阶段18 platform审计同步导出（已实现子项，无新增DDL）

platform导出只读本库V1既有`operation_audit_log`，按主键升序最多读取10001行，以额外一行判定单次10000行上限。没有新增或修改表、列、索引、外键、账号、初始化数据或Flyway，platform继续保持V6；不读取identity数据库或其他业务库，不写审计或技术事实。VM已验证真实审计事实、10001行拒绝、V6、platform账号跨identity库1142拒绝、全部夹具清零及旧镜像回退/当前恢复，证据见`docs/verification/platform-audit-export.json`，状态为“已实现”。

### 阶段18 merchant入驻申请同步导出（已实现子项，无新增DDL）

merchant导出只读本库V1既有`merchant_application`的`id`、`merchant_account_id`、`status`、`shop_name`、`city_code`、`submitted_at`和`reviewed_at`，按主键升序最多读取10001行，以额外一行判定单次10000行上限。没有新增或修改表、列、索引、外键、账号、初始化数据或Flyway，merchant继续保持V4；不读取identity、platform或其他业务库，不写业务或技术事实。VM已验证真实申请事实、10001行拒绝、V4、merchant账号跨identity库1142拒绝、全部夹具清零及merchant/Gateway旧镜像回退和当前恢复，证据见`docs/verification/merchant-application-export.json`，状态为“已实现”。

### 阶段18 product商品同步导出（已实现子项，无新增DDL）

product导出只读本库V1既有`voucher_product`的`id`、`shop_id`、`product_type`、`title`、`price_amount`、`total_stock`、`available_stock`、`sold_count`、`review_status`和`sale_status`，按主键升序最多读取10001行，以额外一行判定单次10000行上限。没有新增或修改表、列、索引、外键、数据库账号、初始化数据或Flyway，product继续保持V2；不读取merchant、identity、platform或其他业务库，不写业务或技术事实。VM已验证真实商品事实、10001行拒绝、V2、product账号跨identity库1142拒绝、全部夹具清零及product/Gateway旧镜像回退和当前恢复，证据见`docs/verification/product-export.json`，状态为“已实现”。

### 阶段18 trade交易同步导出（已实现子项，无新增DDL）

trade导出只读本库V1既有`voucher_order`与`voucher_redemption`，分别按主键升序最多读取10001行，以额外一行判定单次10000行上限。没有新增或修改表、列、索引、外键、数据库账号、初始化数据或Flyway，trade继续保持V5；不读取identity或其他业务库，不写业务或技术事实。VM已验证两类真实事实、10001行拒绝、V5、trade账号跨identity库1142拒绝、全部夹具清零及identity/trade/Gateway旧镜像回退和当前恢复，证据见`docs/verification/trade-export.json`，状态为“已实现”。

### 阶段20 support审计调度统一（已实现子项，无新增DDL）

`supportAuditDelivery`仍只领取`roamly_support.event_outbox`中的已提交审计事件，并通过既有租约、attempts和原eventId向platform投递；调度定义只写独立`roamly_xxl_job.xxl_job_info`。本切片不新增或修改Flyway、表、列、索引、外键、数据库账号及跨库授权，也不改变platform的`operation_audit_log/command_deduplication`幂等事实。VM已验证任务停用时零领取、启用后确认、platform中断保留原行及恢复后同eventId恰好一次落库；support保持V2且跨platform库读取返回1142，夹具清零。证据见`docs/verification/support-audit-job.json`，数据边界状态标记“已实现”。

### 阶段20 product审计调度统一（已实现子项，无新增DDL）

`productAuditDelivery`只领取既有`roamly_product.event_outbox`中的已提交商品审计事件，继续通过原租约、attempts和eventId发送RocketMQ；调度定义仅写独立`roamly_xxl_job.xxl_job_info`。不新增或修改Flyway、业务表、技术表、索引、外键、账号和跨库授权，platform Inbox与审计幂等结构也不变。VM已验证product V2、任务停用零领取、Broker中断保留原行、恢复后确认、platform Inbox同eventId单写及三服务夹具清零；证据见`docs/verification/product-audit-job.json`。

### 阶段20调度与观测终验（已实现，无结构变化）

本期终验只读取XXL-JOB系统库任务定义和日志、Prometheus/Tempo/Loki/Grafana运行接口及容器元数据，不新增或修改业务表、技术表、列、索引、外键、数据库账号或Flyway。源码20个处理器与运行库20个启用任务精确一致，6个业务本地回退均与XXL互斥；业务事实库仍由原服务独占，指标、日志和Trace不参与库存、权限、金额、券、退款、核销或结算判断。证据见`docs/verification/observability-final.json`。

### 阶段8消费者注册领域事实（已实现子项，无新增DDL）

消费者注册继续在identity单库事务内写既有`user`、`user_profile`和V2 `event_outbox`，没有新增表、列、索引、账号或Flyway。`UserRegistered`以字符串用户ID作为聚合ID和唯一载荷，复用Outbox主键eventId、投递状态、attempts、租约和确认时间；Broker故障期间只推进既有投递尝试，不修改消费者业务事实。platform共享审计消费组对白名单外Tag不写自身`event_consumption`或`operation_audit_log`。VM已验证Broker中断和恢复、原eventId确认、两条注册事实精确清理、identity/platform数据库边界不变，证据见`docs/verification/identity-registration-event.json`。

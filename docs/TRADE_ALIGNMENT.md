# Trade 业务对齐记录

## 2026-11-04 商户与管理端核销列表/详情（已实现）

本批并行迁移四个公开GET，接入finance独立只读能力。详情与列表共用31字段，保留实际useCount、缺失券/订单关联的null、最新退款展示与任意历史成功筛选的区别；商户资金筛选以每批100条时间/ID游标遍历完整候选后计数分页。经营门禁、门店隔离和TRADE_READ继续由权威服务校验，管理前置门禁保持会话/改密、参数、角色错误顺序。302项聚合（7项环境跳过）及游标修正后19项专项零失败；`4de7da1`仅trade通过14组VM门禁及旧版四操作缺失、当前恢复后完整复验，覆盖123候选跨批、权限/快照、三依赖故障、实际OpenAPI/UI、V5/V8、跨库1142和夹具清零。23组件健康、其余八应用保持，原27项操作及Schema不变，当前31项唯一操作；无DDL或依赖变化。详见[核销列表与详情](REDEMPTION_QUERIES.md)与[验收证据](verification/redemption-queries.json)。全量运行单体对照及跨服务同一时刻快照不由本批保证，阶段21继续开发中。

## 2026-11-04 核销列表/详情资金前置（已实现，trade接线未实现）

finance只读批查及Feign独立运行时契约已实现，分别提供最新退款展示状态、任意历史成功筛选和结算明细存在性；`3ee2e15`仅finance通过10组VM门禁及回退恢复复验。当前trade应用仍未注册新客户端或改变业务入口，商户/管理端核销列表及详情未实现；后续必须先授权本域资源，再加载独立只读凭据批查，并在响应不完整或依赖故障时明确失败。现有trade容器、写权限和原金额/状态机不变。见[核销资金上下文](REDEMPTION_FINANCIAL_CONTEXT.md)。

## 2026-11-04 商户核销收入明细（已实现）

迁移独立的收入快照GET及merchant专用核销读取资格，保持核销员可读、经营门禁先于ID校验、跨店404及八项历史快照不重算。424项聚合零失败（7环境跳过），`63ead07`双服务镜像10组VM门禁、旧版两个新操作缺失及当前恢复后完整复验通过，撤销/零值/大金额、订单权限不提升、状态/注销、停机恢复、只读事实/七类夹具清零、实际OpenAPI/八字段Schema、V4/V5、23组件及其他七应用容器保持通过。原78项操作不变，各新增1项。列表/详情需finance权威退款与结算状态，继续保持未实现；无DDL、新依赖、scope、网关或单体变动，详见[商户核销收入](MERCHANT_REDEMPTION_INCOME.md)及`docs/verification/merchant-redemption-income.json`。

## 2026-11-04 商户订单列表（已实现）

`GET /v1/merchant/orders`保持默认20、门店隔离、六状态精确过滤和原历史紧凑摘要。merchant专用身份能力复用经营门禁和ORDER_READ，停用与缺失门店仍由所有者注销当前Token；trade通过本接口前置拦截保留参数绑定前授权，按本次请求缓存回执，只读本库，不复制权限目录，不读商品、用户资料或资金。413项聚合（7项环境跳过）及10项专项零失败；`16cd7eb`双服务镜像12组VM门禁、旧版两个新操作缺失及恢复后完整复验通过，七类夹具清零、23组件和其余七应用保持。实际OpenAPI、原76项操作不变及新增两项唯一操作已核对，无新依赖、DDL、scope、网关或单体改动；验收与限制详见[商户订单](MERCHANT_ORDERS.md)和`docs/verification/merchant-orders.json`。

## 2026-11-04 消费者券包列表与详情（已实现）

新增`listMyVouchers/getMyVoucher`两个单体兼容GET，先验证当前消费者；保留本人未使用券以数据库NOW()惰性过期、状态不trim、六状态筛选后分页和归属404。当前商品/门店复用已有签名摘要，无新依赖、Flyway、scope或跨库SQL。后续HTTP失败不撤销已提交的惰性过期，不生成二维码、核销或Outbox。242项本地回归零失败（7项环境跳过）；`934b91c`仅trade镜像13组VM门禁、旧版两个GET缺失及恢复后完整复验通过，逐请求事实边界、三依赖故障、NOW等值/并发、八类夹具清零、23组件和其余八应用保持均已验证。运行OpenAPI/UI/Schema已导出补验，详细契约与限制见[消费者券包](CONSUMER_VOUCHERS.md)及`docs/verification/consumer-vouchers.json`；全量运行单体对比仍属阶段21。

## 2026-11-03 消费者主动取消（已实现）

`DELETE /v1/users/me/orders/{orderId}`保持204、归属404、重复/终态409及到期未关闭可取消。订单行锁及条件更新与product返库、USER_CANCELED Outbox处于短Seata事务，沿用既有关单返库幂等键；明确商品缺失保持原500，依赖故障503。`33270f2`仅trade镜像通过14组VM门禁及旧版回退/恢复后完整复验，双库末端补偿、重复并发、支付/取消及真实XXL-JOB关单/取消双向均通过，十类夹具清零、调度恢复、23组件与其余八应用容器保持。232项聚合（7环境跳过）及15项专项零失败，无业务迁移、新依赖或单体改动。详见[消费者主动取消](CONSUMER_ORDER_CANCEL.md)及`docs/verification/consumer-order-cancel.json`；全量运行单体对比与运行韧性仍属后续验收。

## 2026-11-03 消费者订单详情（已实现）

公开`GET /v1/users/me/orders/{orderId}`保留`getMyVoucherOrder`，先消费者归属再取券。订单金额/来源不覆盖，product既有摘要新增当前封面、有效期、使用说明和券型名，merchant继续提供停用门店摘要；管理端紧凑商品空字段保持。用户券按序号、各自关联商品门店读取，失效状态不自动推进、不创建二维码，paymentStatus只按是否发券决定。无DDL、新依赖、网关或内部授权变化。本地342项最终零失败（7项环境跳过），单体同步`6b91e1b`首图修复且1项回归通过；`0879d85`镜像11组VM门禁和回退恢复复验通过，七类夹具清零、23组件就绪和其余七应用容器保持。详见[消费者订单详情对齐](CONSUMER_ORDER_DETAIL.md)及`docs/verification/consumer-order-detail.json`；全量运行单体对比、强杀、断电、多实例和TLS仍未验收。

## 2026-11-03 消费者订单列表（已实现）

迁移`GET /v1/users/me/orders`，operationId保持`listMyVoucherOrders`，默认page=1/size=10，1≤size≤100。身份由identity实时确认，所有trade SQL均绑定当前消费者user_id。`REFUNDING`使用`after_sale_status<>'NONE' OR status IN ('REFUNDING','REFUNDED')`，包含已驳回等非NONE售后历史；其他状态精确过滤，券型支持四类大小写归一，非法参数保留原错误码。

有券型条件时，以商品ID游标从trade分批读取完整候选；product新增只读`/internal/v1/products/order-presentations/{productIds}`，每次最多100个以连字符连接的ID，只返回ID、当前券型、中文名和封面路径。沿用`product.trade.read`及既有服务密钥，GET路径整体签名，仍拒绝查询串、Bearer、正文、XID和幂等键；消费者Token只发identity。空缺商品不返回条目，错误服务回执、额外/重复ID或依赖故障返回503。

全部候选筛选后，匹配ID通过参数JSON数组的`JSON_TABLE`关系参与trade本库COUNT与分页；不先分页再筛选、不跨库访问、不持久化商品投影。无券型条件仅批量读取当前页展示字段，空页跳过product。JSON_TABLE语法依据[MySQL 8.4官方文档](https://dev.mysql.com/doc/refman/8.4/en/json-table-functions.html)，已由VM实际JDBC查询和只读Long边界SELECT验证。历史订单补贴、标题、来源和带货快照保留，当前商品只补封面与券型；关联删除不删除未筛券型的历史订单。

本地聚合通过infrastructure 33项（7项环境跳过）、clients 45项、product 118项和trade 138项；随后批次越界/重复回执门禁等10项聚焦复验通过。VM的trade账号另以只读SELECT验证2^53以上及Long最大值的参数展开精度，没有写入边界ID记录。

`2615311`镜像完成11组VM门禁：102候选商品跨批筛选、全四券型总数/分页、两用户隔离、售后聚合及旧退款状态、真实非零补贴/来源、空和删除关联、非法参数/极大页码、product与identity分别停机及恢复、逐请求只读、实际OpenAPI、V2/V5、跨库拒绝和夹具清理均通过。旧product/trade镜像回退后新接口均不存在，恢复当前镜像后重复完整门禁通过；其余七应用容器ID保持、23组件健康、只读根、受限日志与唯一Gateway 18080门禁通过。证据见`docs/verification/consumer-orders.json`。本接口标记已实现；全量运行单体对比、进程强杀、断电、多实例与TLS仍未验收，无DDL、新依赖、网关或单体业务改动。

## 2026-11-03 管理端订单详情（已实现）

首次VM门禁在停用门店夹具创建时被`chk_shop_suspension`拒绝，原因是漏填原约束要求的停用时间与原因。工具已清理夹具并恢复三个旧版健康镜像；补齐合法夹具元数据后重跑，未修改业务代码、数据库约束或接收端权限。

第二轮已通过真实订单金额隔离、当前未发布商品与停用门店、首图原始空白/逗号/空串检查，随后夹具尝试给`shop.images`写NULL而被既有NOT NULL拒绝，三服务再次自动回退。VM图片用例改为合法的空串和逗号串；空关联与资源删除仍验证空摘要。未放宽数据库约束，也未修改业务实现。

新增原`GET /v1/admin/orders/{id}`，operationId保持当前单体源码的`getAdminOrder`。trade先执行identity实时`TRADE_READ`鉴权，再读取自有订单；历史订单标题/金额/有效期不被当前商品摘要覆盖。product新增`/internal/v1/products/{productId}/order-summary`，merchant新增`/internal/v1/shops/{shopId}/trade-summary`，沿用既有`product.trade.read`与`merchant.shop.trade-read`专用身份，并同时扩展发送/接收精确路径白名单，不传外部Bearer、不参与Seata。关联下架或未审核商品、停用门店仍展示；只有所有者返回明确业务404才省略摘要，服务故障503；空关联和不存在订单不调用无关服务。

公开详情、商品、门店及空券列表使用单体VO结构，包含原商品构造器的五类空数组。当前商品详情、封面或持券人事实不被额外加入。发现原门店图片仅逗号会分割越界，同步修复单体和merchant，首图空白与空字符串保持原值。无DDL、依赖或网关路由变化。

本地聚合通过infrastructure 33项（7项环境跳过）、clients 45项、merchant 158项、product 117项、trade 130项，随后新增网关故障语义并完成详情7项定向复验。三类Feign路径签名、原范围白名单、未发布商品/停用门店摘要、历史快照隔离和空关联均已覆盖。单体首图修复已提交`61a50ba`，编译与1项回归通过。

最终`c944436`三服务镜像完成18组VM验收：真实当前摘要及空数组、源记录变更即时可见、历史订单不变、首图逗号/空串、空关联和删除关联、商品/门店分别停机503及无关依赖跳过、identity停机恢复、三服务运行OpenAPI、原迁移版本、trade跨库读取拒绝和夹具清理全部通过。三个旧版本回退后新路径均不存在，恢复当前三个版本后重复完整门禁通过；其余六应用容器ID保持、23组件健康、只读根、受限日志和唯一Gateway 18080门禁通过。证据见`docs/verification/trade-admin-order-detail.json`。本接口已实现；全量运行单体对比、进程强杀、断电、多实例与TLS仍未验收。

## 2026-11-03 管理端订单列表（已实现）

首次VM验收在测试管理员创建时发现夹具用户名超过既有32字符限制，尚未请求订单列表；工具已清理本次夹具并自动恢复上一健康trade镜像。仅缩短验收用户名后重新执行，业务代码与数据库约束不变。

迁移原`GET /v1/admin/orders`，运行operationId为当前单体源码的`listAdminOrders`。每次查询复用identity权威`TRADE_READ`鉴权，状态空白不筛选，非空支持trim和大小写归一，保留`REFUNDING/REFUNDED`历史值；未知状态返回`INVALID_STATUS`。页码从1开始、每页1至100，按`create_time DESC,id DESC`稳定分页，超大合法页码用long偏移返回空items及真实total。

仅查询trade自有`voucher_order`，不调用商品或门店补全，不读取其他服务库。订单ID和orderNo相同且均为字符串；管理端原摘要构造器固定返回零商家补贴和零平台优惠，即使订单快照存在非零补贴仍保持该展示口径；取消时间只在`CANCELED`时使用更新时间。订单详情和其他订单/券查询不包含在本切片。

本地五项Service和两项Controller测试覆盖鉴权优先级、全部状态、非法参数、极大页码与标准响应；`mvn -pl roamly-trade -am test`通过infrastructure 33项（7项环境跳过）、clients 45项和trade 125项，零失败。Python语法与服务边界检查通过。`745a46b`镜像完成10组VM门禁：独立订单/管理员夹具、真实MySQL分页、快照只读、实时账号限制、identity停机恢复、实际OpenAPI/Knife4j、V5与跨库拒绝、夹具清零、trade单服务旧版回退和当前恢复后完整复验均通过。证据见`docs/verification/trade-admin-orders.json`；本接口标记已实现。没有新增DDL、依赖、服务身份和网关路由；全量运行单体对比、进程强杀、断电、多实例与TLS尚未验收。

本文记录阶段14开始后的交易域迁移边界。公开契约以运行时 OpenAPI 为准，订单与用户券结构以 trade Flyway 为准。

## 当前状态

2026-11-16，Trade V6的Product全局提交回调持久投递已实现并完成VM验收。下单预占、关单返库和支付销量分支随本地Outbox登记同XID投递状态；回滚不留下回调，提交后由数据库时钟租约Worker以原XID重试。正式V5→V6、空库V1→V6、两个执行器竞争、Product停机/恢复、历史积压收敛、旧`21e8c21`应用前向运行及当前`cc19926`恢复均通过；5秒XXL任务已持续启用并产生成功日志，待投递回调为0。公开接口、订单状态机、金额与Product eventId未改变。证据见`verification/trade-global-commit.json`。

`POST /v1/voucher-products/{productId}/order-confirmations`和`POST /v1/voucher-products/{productId}/orders`均已实现并完成虚拟机真实 Gateway、Nacos、MySQL、Seata提交/回滚、并发、依赖故障和跨版本回滚验收。15分钟RocketMQ延迟关单、30秒过期扫描、Seata原子返库与`OrderClosed`也已完成VM故障恢复验收，阶段14标记“已实现”。支付准备以及支付确认、发券、销量、冻结账本、Outbox和支付/延迟关单双向竞态均已完成VM验收，阶段15标记“已实现”。阶段16的券码/二维码预览、固定二维码签发、确认核销、次卡递减、撤销、finance正反向账本和Outbox均已完成VM验收，阶段16标记“已实现”。

## 单体基线

- 请求仍为`VoucherOrderCreateDTO`，`quantity`必填且范围为1至99。
- 成功仍返回`Result<VoucherOrderConfirmationVO>`，业务ID按字符串输出。
- 确认动作不写订单、不占库存，不要求`Idempotency-Key`。
- 先校验消费者会话，再读取商品和门店当前权威状态。
- 商品必须审核通过、销售中、库存大于0，并处于销售时间窗口；门店必须为`ACTIVE`。
- 单次最大数量为99、商品限购量和当前库存三者的最小值。
- 历史占用量只统计`PENDING_PAYMENT`和`PAID`订单；存在`EXPIRED`或`REFUNDED`用户券的订单不再占用限购。
- 总价、商户补贴和平台优惠均按每份金额乘数量计算；实付额为总价减两类优惠，支付截止时间为服务时间后15分钟。

## 微服务处理边界

trade是唯一编排方。它通过消费者Bearer调用identity会话接口，通过`product.trade.read`读取商品购买快照，通过新增`merchant.shop.trade-read`读取仅含门店ID的营业确认，再从自身`voucher_order`和`user_voucher`汇总历史限购事实。三个内部调用分别使用专用Ed25519身份，禁止携带外部Bearer到product或merchant，也不传播`TX_XID`和幂等键。

本切片不启动本地或Seata事务包裹远程调用。trade只执行一条本库只读汇总SQL；任一身份、商品或门店权威依赖不可用时明确返回503，不使用缓存或投影作购买判断。

## 本地验证

- infrastructure：32项，7项环境测试跳过。
- clients：34项，新增真实HTTP签名的`ShopTradeClientRuntimeTest`。
- merchant：149项，新增trade专用门店scope和营业状态测试。
- trade：11项，覆盖成功金额、限购、销售状态、金额溢出、折扣、SQL口径、Controller响应和校验错误。
- `mvn -pl roamly-merchant,roamly-trade -am test`与相关聚合编译通过。
- 依赖树确认trade只经`roamly-clients`引入Spring Cloud OpenFeign 5.0.3和Feign 13.6.1，未出现同组件多版本。

## 虚拟机验收

提交`7415933`已定向部署identity、merchant和trade，并完成11组检查：真实消费者登录、三项权威读取、金额和15分钟窗口；活动订单计入且已退款券订单排除的历史限购；400、401、404和409；确认前后库存、订单及用户券零写入；实际OpenAPI、Knife4j和Gateway内部路径隔离；identity、product、merchant逐一停机时明确503且恢复；trade保持Flyway V2；跨库夹具清理；三个服务上一版本回滚及当前版本恢复；容器只读根、受限日志和仅Gateway发布18080。

最终merchant镜像为`sha256:4b512318bde71d9232ff17cf873218f61a551e3e15901b55e28f9d6b1c728966`，trade镜像为`sha256:683485d0bbfb01f1f9b5038c50c3608b912086418c77f84d0ad1817280b9b3dd`。证据见`docs/verification/trade-order-confirmation.json`及两服务实际OpenAPI。

## 正式下单实现（已实现）

公开路径、`quantity`请求、8至128位`Idempotency-Key`、201响应和`VoucherOrderVO`保持单体契约。trade先校验消费者会话，再获取`userId + productId`的Redisson锁；相同用户与幂等键使用`productId + quantity`指纹，同请求返回原订单，异请求返回`ORDER_IDEMPOTENCY_CONFLICT`。锁只降低并发冲突，`voucher_order(user_id,idempotency_key)`唯一约束仍是最终兜底。

缺少`Idempotency-Key`继续由Spring请求绑定阶段返回单体既有的400/`INVALID_PARAMETER`，不会进入身份校验、分布式锁或Seata事务。VM首次全链路验收实际结果与单体一致，原验收脚本误写的`MISSING_REQUEST_HEADER`已更正，并由Controller测试固定具体错误码。

门店活动状态和商品购买快照在全局事务前由权威服务同步确认。短Seata事务内，trade把商品快照版本随库存命令传给product，product只在审核、销售期、库存和版本都匹配时条件预占；trade按自身所有非取消订单复核正式下单限购，保持单体与订单确认页不同的统计口径，随后保存价格、两类补贴、实付、标题、来源、渠道和15分钟支付截止快照，并在同一trade本地分支写`OrderCreated` Outbox。XID作为签名上下文传递给product，外部Bearer不进入product请求。

Outbox带XID时先保持`UNKNOWN`，只有全局事务切面正常返回后才写入明确提交证据；提交证据更新失败时事件继续保留，由后续恢复任务处理，不把未知结果当成成功。消息发送不进入全局事务。本创建切片已实现。

过期补偿按`payment_expire_time,id`稳定排序，每批最多100笔。trade V3增加`status + payment_expire_time + id`索引支持有限扫描。每笔使用独立Seata全局事务：trade条件关单，product以`order-expiry-restore:{sha256(orderId)}`幂等返库，trade追加聚合版本1的`OrderClosed`；任一分支失败整笔回滚并由下一轮重试，其他候选继续执行。支付已先推进状态时条件关单返回0，不返库也不追加事件。该补偿能力已标记“已实现”。

## 十五分钟延迟关单（已实现）

正式下单的同一trade事务分支会同时保存`OrderCreated`和`OrderCloseScheduled`，二者共用Seata XID，只有全局提交后才能发布。延迟事件载荷只含订单ID和绝对`deliverAt`，其值来自已落库的`payment_expire_time`；专用发布器把该时间设置为RocketMQ消息的绝对投递时间，避免应用进程持有15分钟本地定时任务。

消费者先校验Topic、事件类型、生产服务、聚合类型、订单ID和截止时间，再以`trade-order-delay + eventId`写入trade既有Inbox。Inbox、订单条件关单、product幂等返库和`OrderClosed`同处一次Seata调用；product失败时Inbox和订单状态一起回滚，Broker随后重试。重复事件、已支付/已取消订单不会二次返库，早于数据库截止时间的消息返回重试。原30秒扫描不删除，继续覆盖延迟消息丢失、积压和消费失败窗口。

本地测试已覆盖双Outbox、绝对投递时间、重复/提前/终态消费和回滚边界，RocketMQ依赖统一为5.3.1。真实Delay Topic、最小权限账号、准时投递、Broker与product故障恢复、任务注册和容器隔离均已通过VM验证，阶段14标记“已实现”。

本地聚合测试通过infrastructure 32项（7项环境测试跳过）、clients 34项、product 105项和trade 27项。依赖树确认product/trade使用Alibaba BOM解析的Seata 2.5.0，trade使用Redisson 3.52.0，未手工覆盖Seata版本。测试覆盖版本化预占、正式下单非取消订单限购口径、幂等冲突与展示重放、金额快照、XID签名、事务注解、Outbox最小载荷、锁失败、Controller 201与校验错误。

VM提交`f929d2c`完成11组检查：真实product/trade分支提交；trade SQL故障后库存与命令回执回滚；不同用户末库存并发仅一个合法结果；同键重放、异指纹冲突和正式限购；Seata停机失败关闭且无业务写入；undo与协调器活动行清理；实际OpenAPI、Knife4j与必填幂等头；两库V2；四库夹具清理；上一镜像回滚和当前恢复；只读根、受限日志和唯一Gateway 18080。最终product镜像为`sha256:f38a5eea2915a7e5be25caf78fc11853612b93d229316eb30d121781762c574f`，trade镜像为`sha256:10a4bf4f11e7046bf31d99eaf166d0b6a1f33cf79073820bd9350b4d0d25efa6`。证据见`docs/verification/trade-order-create.json`及两服务实际OpenAPI。

过期补偿最终以提交`7b5c922`完成7组VM检查：product停机时订单、库存和Outbox由Seata完整回滚；恢复后仅一次取消订单、返还库存并提交`OrderClosed`；重复任务不产生第二次返库或事件；失败/恢复日志与后续调度保持有效；trade在旧镜像回滚和当前镜像恢复后重新发布执行器心跳，V3迁移与任务配置保持。最终trade镜像为`sha256:c0c83cdfc25bf6cf8645db715eb4216040f9150025b273ecb86e91d6775b6a1d`，证据见`docs/verification/trade-order-expiry.json`。

延迟关单最终以提交`745a223`完成8组VM检查：短时等价事件到期前不可见、到期后一次关单；Broker中断保留原Outbox事件并恢复；product中断触发Seata回滚Inbox、订单和返库，恢复后重试一次提交；Inbox与product命令双重去重；夹具清零；上一镜像回退和当前恢复；只读根和唯一Gateway 18080。最终trade镜像为`sha256:74fbab6115106d76a1439fb9570e898dcb544cdb322e4616957810abc2e75688`，证据见`docs/verification/trade-order-delay.json`。

## 支付准备（已实现）

公开路径、消费者Bearer、字符串订单ID、`VoucherPaymentVO`和`MOCK/WECHAT/DISABLED`模式保持单体契约。trade只读取自身`voucher_order`并以`id + user_id`隐藏他人订单；订单必须为`PENDING_PAYMENT`且当前服务时间严格早于数据库支付截止时间。准备接口无本地事务和Seata事务，不创建支付尝试、不推进订单、不发券、不累计销量、不写账本。

本地测试覆盖可用与禁用模式、他人订单隐藏、非待支付和到期冲突、Mapper用户范围以及Controller路径与字符串ID；完整回归通过infrastructure 33项（7项环境跳过）、clients 34项和trade 51项。提交`9bc70f1`完成9组VM检查，覆盖真实Gateway与identity会话、业务错误、订单/券/Outbox零写入、identity停机失败闭合与恢复、Flyway V3、夹具清理、镜像回滚恢复、只读根和唯一Gateway端口。实际OpenAPI确认成功信封为`ResultVoucherPaymentVO`且`data`引用`VoucherPaymentVO`，修复了固定名`Result<T>`指向订单模型的问题；最终镜像为`sha256:708de423eeadc8112a6876a20471cd9c95f58fa5042907a750c2e5db8282f3bd`。支付准备标记“已实现”，阶段15因支付确认、发券、销量和冻结账本未实现继续标记“开发中”。

## 后续范围

- 核销、次卡、撤销及对应资金账本编排。
- 进程强杀、断电、多实例重试和TLS。

## 支付确认（已实现）

公开路径仍为`POST /v1/users/me/orders/{orderId}/payments`，请求仍为`VoucherPaymentDTO`，响应仍为`VoucherPaymentVO`，`Idempotency-Key`仍限制8至128位。trade先查询finance首次支付事实；当前键未命中时回退订单已有完成事实。相同公开键的场景从`MOCK_FAILURE`改成`MOCK_SUCCESS`仍返回首次失败，不会创建成功支付；不同键在已有成功事实后返回同一成功支付。公开键按订单做SHA-256后才进入内部路径和finance命令，避免不同订单复用相同公开键冲突。

新支付由trade发起`roamly-pay-voucher-order`十秒全局事务。锁顺序固定为trade订单行、finance支付/账本、trade券实例、product销量：订单锁定后再次读取finance事实以关闭不同幂等键的并发窗口，该只读请求显式绑定并签名当前XID；订单必须仍为`PENDING_PAYMENT`且未到截止时间；成功分支写finance支付和冻结账本、条件推进订单、按数量发券、幂等确认销量，并追加`PaymentSucceeded`、`VoucherIssued`和`PAYMENT_UPDATED` Outbox；失败分支只保留finance FAILED事实。任一成功分支写入失败均抛出异常触发全局回滚，不允许返回“支付成功但券或账本稍后补”。

用户券保持单体口径：一份一券，订单内序号唯一，12位随机券码最多重试三次，摘要只保存SHA-256；`FIXED_RANGE`使用商品固定起止，`DAYS_AFTER_PURCHASE`从支付时间计算；次卡`total_use_count`同时初始化为剩余次数。商品售价、商户补贴、平台优惠和顾客实付分别按数量均分，整除余数只加到最后一张券。完整本地回归为clients 35项、trade 61项和finance 19项，无失败；VM验证前本节不标记“已实现”。

第五次VM验收已实际进入finance成功命令，证明trade事务内二次事实解析和XID签名可用；随后finance的`JOIN ... FOR UPDATE`触发Seata 2.5.0解析异常，整笔支付按全局事务失败返回。finance已改为单表锁支付生命周期并在同一事务单独读取冻结账本门店，trade编排、锁顺序和业务结果均不变。失败运行已自动恢复旧服务并清理夹具，修复版本待重新部署。

finance拆分查询后的本地回归为20项，连同infrastructure 33项（7项环境跳过）全部通过；trade源码未变化，VM全链路仍待复跑。

第六次VM运行已通过订单、券、三类Outbox、销量、冻结账本、支付重放、失败支付、末端故障全局回滚及同键恢复断言。第七次分类诊断确认业务undo和分支锁均在回滚请求内清零，只有`roamly-pay-voucher-order`全局会话保留到约70秒后的协调器后台收尾。验收改为最多等待120秒且要求最终全零，不改变支付或事务实现，仍待再次完整运行后标记完成。

提交`55d9c07`最终通过10组VM检查并恢复当前版本：成功支付返回前订单、两张用户券、销量、finance支付与冻结账本、三类Outbox均已提交；同键改变场景和跨键重放不重复发券；末端Outbox故障回滚三服务后原键恢复成功；认证、校验、实际OpenAPI、事务行清理、夹具清零和支付版本间回滚恢复均通过。最终trade镜像为`sha256:027d9b0897247fe07740f404d77552077ba207ab8c49f1b19afd91093912db9c`，finance镜像为`sha256:495444e380df6af94234e14a7d9ef3f44e9e94a03c2f6970b9ff3e514c661067`，证据见`docs/verification/trade-payment.json`。

真实竞态验收继续使用同一应用版本、真实`roamly-order-delay`、专用消费组和XXL-JOB 5秒发布任务。支付优先场景在trade订单行已锁定后跨过截止点，延迟关单最终只提交Inbox而不返库存；关单优先场景先条件取消并幂等返库，支付随后以409拒绝且不形成支付、券、销量或账本事实。两种顺序的三库undo、Seata global/branch/lock行最终全部清零，夹具清零，证据见`docs/verification/trade-payment-race.json`。阶段15标记“已实现”。

首次竞态夹具尚未进入支付裁决：延迟Outbox由任务领取后持续保留重试。发布器把运行异常映射为不含地址、凭据、签名和正文的稳定失败码后，VM确认`CLIENT_14`对应Broker磁盘保护下的`SERVICE_NOT_AVAILABLE`；清理未被任何验收记录引用的旧可重建发布目录后，根分区由98%降至64%，Broker自行记录`mark disk ok`并恢复写入。原eventId、5秒重试与Outbox状态机不变，未删除任何Docker数据卷。本地trade回归为62项。

## 2026-10-25 券码核销预览（已实现）

阶段16首个切片保持单体`POST /v1/merchant/redemptions/previews/by-code`路径、十二位券码校验、成功信封、字符串券ID和错误码。trade先通过独立签名MerchantClient实时校验商户Token、`ACTIVE`状态与门店，再只按SHA-256摘要读取自身`user_voucher`最小事实；其他门店券以404隐藏，非`UNUSED/PARTIALLY_USED`券和有效期外券分别返回原409错误。

product新增`product.trade.read`范围内的核销展示快照，商品域统一生成券型标签、权益、有效期和使用规则文案，不用当前上下架或库存拒绝已经发放的券。trade只保存`voucherId|shopId|accountId|MANUAL_CODE`五分钟Redis临时上下文；不写用户券、核销记录、账本、Outbox或跨库事实。clients 35项、product 106项和trade 67项测试通过。

提交`f62e955`完成9组VM检查：真实商户会话、券码摘要、已下架商品展示、五分钟Redis上下文、券/核销/账本/Outbox零写入、400/401/403/404/409、merchant与product停机失败闭合及恢复、实际OpenAPI、Gateway内部隔离、夹具清理、旧merchant/product/trade回滚和当前恢复全部通过。最终product与trade镜像分别为`sha256:9c6763240378aaa543621de4ee8c86e1fa11bc2a88695298467a93cb86b21b66`和`sha256:eabdf483560593c87d984c93525de88f44368ea21cffd6114df28c612a5dcde9`；证据见`docs/verification/trade-redemption-preview.json`。本接口标记“已实现”，阶段16因其余核销能力保持“开发中”。

## 2026-10-25 固定二维码与扫码预览（已实现）

保持单体的惰性签发时机：支付成功只发券，消费者首次调用`POST /v1/users/me/vouchers/{voucherId}/qr-tokens`时才创建`user_voucher_qr_code`，以后返回同一固定令牌。trade实时校验消费者、券归属、`UNUSED/PARTIALLY_USED`状态和有效期；二维码使用`rq1.tokenKey.signature`，HMAC载荷固定包含tokenKey、voucherId、userId、版本和UTC到期秒，密钥不得进入响应或日志。并发首次签发由既有`voucher_id`唯一约束仲裁，不重复创建二维码。

`POST /v1/merchant/redemptions/previews/by-qr-token`先以恒定时间比较验证完整二维码签名和过期时间，再校验二维码用户绑定、商户门店范围、券状态与有效期，最后复用product核销展示快照和五分钟Redis上下文，方式记为`QR_CODE`。扫码预览不更新券、二维码、核销、账本或Outbox。基础设施33项（7项按环境跳过）、clients 35项、trade 74项通过。

提交`3e4766b`在VM完成9组检查：消费者惰性签发和重复稳定、归属/状态/有效期、商户扫码只写Redis上下文、格式/篡改/过期/绑定/跨店拒绝、identity/merchant/product停机失败闭合与恢复、实际OpenAPI与Knife4j、Gateway内部隔离、夹具清理、旧trade回滚和当前恢复、只读根文件系统及仅Gateway端口公开均通过。二维码密钥使用独立600权限文件，未进入Git、镜像、日志或证据；最终trade镜像为`sha256:a66e60cb4a46d054f4630de893ddffd7bae6a1779f8f1670c10874c81655de5f`，证据见`docs/verification/trade-qr-preview.json`。两个接口标记“已实现”，阶段16仍因确认核销、次卡账本和撤销未完成而保持“开发中”。

## 2026-10-25 确认核销与次卡账本（已实现）

已本地实现原`POST /v1/merchant/redemptions`。公开幂等重放先按`shop_id + idempotency_key`返回原记录，不要求Redis预览仍存在；首次确认校验五分钟预览的门店和操作人，trade V4保存预览令牌SHA-256并以唯一索引阻止同一预览用不同幂等键重复核销。Redis令牌仅在Seata成功返回后尽力删除，finance或其他分支失败时仍可用原预览重试。

trade在10秒Seata短事务内锁定用户券，按`remaining_use_count`条件递减，最后一次推进`USED`并写`use_time`，此前保持`PARTIALLY_USED`；同一本地分支保存核销商品、门店、操作人、订单来源和收入快照，并追加版本随使用次数递增的`VoucherRedeemed`及实时刷新Outbox。finance按单体算法把售价、商户补贴、平台优惠、顾客实付和整券服务费分别除以总次数，余数只进入最后一次核销，追加`REDEMPTION_RECOGNIZED/CREDIT`和`SERVICE_FEE_RECOGNIZED/DEBIT`两条不可变账本。任何分支失败均不得递减券或留下账本。

完整回归已通过infrastructure 33项（7项环境跳过）、clients 36项、merchant 149项、product 106项、trade 85项和finance 26项，覆盖预览解析/失效、商户归属、公开幂等重放、全局事务声明、次卡第二次使用、finance默认/门店费率与最后一次余数、内部签名范围和V4唯一索引。

首次VM候选镜像因`FinanceRedemptionClient`未进入trade应用入口白名单而启动失败，门禁自动恢复旧镜像；修复提交`82e5005`新增生产注册和回归测试。最终候选完成11组检查：单次券完整响应和默认500基点、三次券门店650基点与末次余数、相同幂等键重放、Redis键重现后的预览摘要唯一防重、末端trade分支注入失败后的trade/finance Seata回滚和原预览恢复、finance中断后失败关闭与恢复、真实OpenAPI/Knife4j和Gateway隔离、trade V4、每次核销两条不可变账本、四库夹具清理、上一四服务版本回退及当前恢复。最终trade镜像为`sha256:41e02034189e7ffd6fc0beddb4df471ccd4ef7319182fb0f865c57a06ff49f2d`，证据见`docs/verification/trade-redemption-confirmation.json`。本子项标记“已实现”；撤销、退款/结算竞态、多实例竞争、进程强杀、断电和TLS未验证，阶段16仍为“开发中”。

## 2026-10-25 核销撤销与券状态恢复（已实现）

已本地实现原`POST /v1/merchant/redemptions/{id}/reversal`。入口保持字符串ID、`Idempotency-Key`、商户会话与原成功信封；核销员仍禁止撤销，跨店记录继续按404隐藏。trade在10秒Seata事务中依次锁定核销记录和用户券，只有`SUCCEEDED`且券为`USED/PARTIALLY_USED`时才恢复一次剩余次数；单次券恢复`UNUSED`，次卡恢复`PARTIALLY_USED`，已撤销重放不再次恢复。

finance以确定性内部键`reversal:{redemptionId}`锁定原`REDEMPTION_RECOGNIZED`和服务费账本，校验订单、券、门店、退款和结算边界后追加`REDEMPTION_REVERSED/DEBIT`及`SERVICE_FEE_REVERSED/CREDIT`，不覆盖历史分录。trade随后条件推进核销为`REVERSED`并追加领域和实时Outbox；任一分支失败必须整体回滚。用户券事件版本从永久核销事实计算，避免未来Outbox清理造成版本回退。

本地聚合回归通过infrastructure 33项（7项环境跳过）、clients 37项、trade 90项和finance 29项；单体同时增加核销/券行锁、退款门禁以及退款申请按券ID有序加锁，修复并发重复恢复和退款/撤销双重冲回窗口。提交`879ffb8`在VM完成12组检查：核销员权限拒绝、单次券和次卡恢复、公开重放、两条不可变反向账本、退款/结算门禁、末端trade故障双库回滚、finance停机失败关闭与恢复、事件版本3、实际OpenAPI/Knife4j、Gateway内部隔离、Flyway版本不变、Seata技术表清理、夹具清理、上一双服务版本回退及当前恢复均通过。最终trade镜像为`sha256:ab78a1227714edac76267219699dd900f46204e9f101ce4e935261b12a8849b4`，证据见`docs/verification/trade-redemption-reversal.json`。本接口与阶段16标记“已实现”；退款/结算能力实现后的真实并发竞态、进程强杀、断电、多实例竞争和TLS仍待后续阶段验证。

## 阶段17消费者退款预占（已实现子项）

新增签名内部命令`POST /internal/v1/refunds/reservations`，仅允许`roamly-finance`持有`trade.refund.write`范围调用，并强制绑定活动XID、幂等键、正文、追踪上下文和精确路径。trade从自有订单与用户券权威判断归属、已支付状态、未使用状态、发券时退款规则和申请时有效期；单券入口可由不可变券归属解析订单，多券必须显式指定同一订单。锁顺序固定为订单优先、券ID升序，成功后将选中券置为`REFUNDING`并推进订单售后聚合。

V5在发券时固化`refund_anytime/refund_expired`，避免退款时跨服务读取product或用当前规则改写历史资格。回执只返回finance落退款快照所需的ID、商品标题、金额分摊和决策状态，不返回Entity或券码。命令以调用方、类型、幂等键和请求指纹去重，同键异请求稳定冲突。本地trade 95项、clients 38项及相关聚合回归通过；提交`e580b72`完成VM最小权限签名、V5迁移、Seata提交/末端finance失败回滚、identity/trade停机恢复、实际OpenAPI、Gateway内部隔离、夹具与技术表清零及四服务跨版本恢复。证据见`docs/verification/finance-refund-request.json`。该预占子项标记“已实现”，阶段17整体仍因执行Worker和资金结果缺失保持“开发中”。

## 阶段17退款审核交易状态命令（已实现子项）

新增`POST /internal/v1/refunds/decisions`，复用finance专用`trade.refund.write`身份但将签名绑定新的精确路径、XID、幂等键和正文。trade始终先锁订单，再按券ID升序锁券。审批只确认订单进入`REFUNDING`，不释放券；驳回只从`REFUNDING`恢复为申请快照指定的`USED/UNUSED`。finance确认不存在其他活动退款时，trade从自有全部券事实重算订单`REJECTED/PARTIALLY_REFUNDED/REFUNDED`，不接受finance传入派生状态。

提交`7f31ffe`已在VM验证审批保持券预占、驳回恢复未使用/已使用券、末端finance故障时trade分支回滚、原键恢复、同订单两笔并发驳回最终稳定汇总、内部路径外部拒绝、夹具清零及trade旧镜像回退/当前恢复。证据见`docs/verification/finance-admin-refund-decision.json`，本命令子项标记“已实现”。

命令必须存在活动Seata XID，同键同指纹返回首次回执、同键异指纹冲突；外部Bearer、查询串、非POST和错误服务范围继续拒绝。Controller、过滤器、真实Feign签名和状态服务定向测试均已通过。VM实际双库提交/回滚、故障恢复、内部路径隔离和跨版本验收未完成，因此本内部能力保持“开发中”。

## 阶段17退款渠道结果命令（开发中）

新增`POST /internal/v1/refunds/results`，只接受具有`trade.refund.write`范围的finance服务身份、调用方Seata XID和业务幂等键。trade固定先锁订单、再按券ID升序锁券；成功只把`REFUNDING`券推进`REFUNDED`并用trade全部券事实计算`PARTIALLY_REFUNDED/REFUNDED`，人工处理只把订单推进`REFUND_FAILED`且不释放券。finance只传退款ID、订单ID、结果、券ID和完成时间，不传Entity或资金派生状态。

结果完成时间不参与业务指纹，避免数据库结果事务恢复时因观察时间变化把同一渠道结果误判为幂等冲突；首次成功时间仍用于券和订单事实。Feign签名运行时、Controller委托、XID门禁、固定锁顺序、成功与人工处理测试已通过。该内部命令仍待VM实际OpenAPI、最小服务身份、Seata回滚和跨版本恢复验收，状态保持“开发中”。

## 阶段18订单与核销同步导出（已实现）

- `POST /v1/admin/orders/export`与`POST /v1/admin/redemptions/export`由Gateway字面精确路由到trade；platform通配导出不再读取这两类trade事实。
- 两类资源均实时要求`TRADE_READ`，管理员Bearer只用于identity权威会话校验，trade使用独立最小`identity.admin.verify`服务身份签名；失败关闭，不信任Gateway注入角色。
- 订单列保持`id,userId,shopId,productId,productTitle,quantity,payAmount,status,createTime,payTime`，核销列保持`id,voucherId,shopId,merchantAccountId,useCount,status,redeemedTime,reversedTime,reversalReason`。
- 查询只读trade自有`voucher_order`与`voucher_redemption`，按主键升序读取10001行以执行10000行同步上限，不跨库、不写事实；XLSX文本单元格拦截公式前缀。
- 本地定向测试为Gateway 5项、trade 9项；完整回归为infrastructure 33项（7项环境跳过）、clients 41项、Gateway 5项和trade 114项，零失败。
- 提交`962b128`完成10组VM检查，覆盖最小权限、两类真实XLSX、10001行门禁、identity故障恢复、实际OpenAPI/Knife4j、V5、跨库拒绝、夹具清零、三服务回退恢复及容器隔离；证据见`docs/verification/trade-export.json`。本子项标记“已实现”。


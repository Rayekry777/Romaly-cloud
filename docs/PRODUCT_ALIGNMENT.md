# 商品域对齐记录

## 当前状态

阶段12已实现。消费者公开店铺商品列表和商品详情包括：

- `GET /v1/shops/{shopId}/voucher-products`
- `GET /v1/voucher-products/{productId}`

商品媒体内容、商户商品只读列表与详情、空草稿创建、完整快照编辑、商品复制、草稿删除、提交审核、主动下架、管理端查询/决策及补贴，以及交易所需购买快照、库存预占/返还和销量确认均已完成虚拟机验收。商品同步导出也已完成VM验收。单体不存在商户主动上架接口，微服务不新增该业务动作；阶段12和阶段18 product导出子项均标记“已实现”。

阶段20已把商品审计Outbox唤醒统一到XXL-JOB：新增`productAuditDelivery`和独立product执行器，启用后关闭原进程内轮询；原RocketMQ消息、租约、eventId、ACL、批量上限和保留重试语义不变。本地194项聚合回归零失败；VM 18组检查覆盖停用门控、真实商品事实、Broker中断、原事件恢复、Inbox去重、跨版本失败/恢复和容器隔离。证据见`docs/verification/product-audit-job.json`，本子项标记“已实现”。2026-11-16终审另发现Seata UNKNOWN Outbox终态恢复尚未互斥，现已新增`productGlobalOutcomeRecovery`并在XXL启用时关闭本地轮询；源码与5项聚焦测试通过，VM任务注册与运行验收前该新增子项保持“开发中”。

## 管理端商品同步导出（已实现）

`POST /v1/admin/{resource}/export`中的`vouchers`、`voucher-products`和`voucher_products`三个字面资源由Gateway精确路由到product；其他资源仍进入platform通配兜底。product先校验资源名，再以identity权威管理员会话要求`VOUCHER_REVIEW`，未知资源不触发身份或数据库访问。

导出只读`voucher_product`的ID、门店ID、券型、标题、售价、总/可用库存、销量、审核状态和销售状态，按ID升序读取10001行并强制10000行上限。输出列、别名文件名、媒体类型、公式注入防护和`EXPORT_RESOURCE_INVALID/EXPORT_TOO_LARGE/EXPORT_FAILED`语义与单体一致。本地完整回归通过infrastructure 33项（7项环境跳过）、clients 41项、Gateway 5项和product 110项；无新增依赖或Flyway。提交`d09043c`的10组VM检查已覆盖真实权限、XLSX、10001行、OpenAPI、identity故障恢复、V2、跨库拒绝、夹具清零和双服务回退恢复，证据见`docs/verification/product-export.json`。

## 商户商品复制（已实现）

公开契约保持`POST /v1/merchant/voucher-products/{productId}/copies`和201响应。product实时校验ACTIVE的TENANT/MANAGER及门店归属，允许复制任意审核/销售状态的源商品；目标商品使用预分配全局Long ID，在一个本地短事务中复制主表、套餐明细、详情分段、标签及三类券规则。标题沿用单体的`（副本）`后缀与120字符截断，平台补贴、销量、审核/销售/提交/审核人事实重置，库存恢复为总库存。

platform新增仅供`platform.media.product-write`身份调用的媒体复制命令：先读取源商品已绑定私有对象字节，为每个目标媒体生成不同object key和媒体ID，再通过既有V6准备/提交/回滚协议绑定目标商品。对象读写不进入product数据库事务；product事务失败时按同一操作号回滚新媒体。

VM提交`4f62baa`完成11组检查：权限、账号状态、跨店隐藏和非法ID，已审核在售源商品由同店另一MANAGER复制，显式目标ID与七表完整快照，生命周期与120字符标题重置，三个媒体ID/object key及真实字节独立，源对象不变，RocketMQ审计恰好一次，platform停机前置失败与恢复，实际双服务OpenAPI/Knife4j、Gateway隔离、V2/V6、夹具清理、上一镜像回滚和当前恢复、只读根及唯一Gateway 18080。首轮验收发现并修正Feign签名白名单遗漏复制路径。证据见`docs/verification/product-copy.json`；进程强杀窗口、断电、多Broker切换和TLS未验证。

## 数据与服务边界

product 只读写 `roamly_product` 的七张商品事实表。门店名称、分类、封面、地址、评分和当前状态由 merchant 新增的 `GET /internal/v1/shops/{shopId}/product-snapshot` 返回，product 不持有门店 Mapper、Entity 或数据库凭据。

内部调用使用 product 专用 Ed25519 服务身份、`merchant.shop.product-read` 单一范围、请求 ID 和追踪上下文。客户端仅允许无正文、无查询串、无外部 Bearer、无事务头和无幂等头的精确 GET，且失败不重试。门店权威服务不可用时公开查询返回 503，不使用缓存状态执行公开资格判断。

## 业务对齐

店铺列表保持单体顺序和判定：先确认门店存在，再校验公开接口的 `status` 只能为空或 `ON_SALE`；门店非 `ACTIVE` 时返回空列表。候选商品必须审核通过，并同时满足原销售状态为 `ON_SALE`、库存大于零、已到开售时间且未超过结束时间，最后按商品 ID 升序返回。

详情必须同时满足相同公开资格，否则统一返回 `VOUCHER_PRODUCT_NOT_FOUND`。返回模型保留字符串 ID、分为单位的金额、有效期和使用规则文案、套餐项、详情分段、标签、代金券规则、折扣券规则、次卡规则及门店摘要。四类券型和历史事实没有被重新解释。

商品封面继续生成单体兼容路径 `/v1/voucher-products/{productId}/media/{mediaId}/content`。该接口已完成实际对象字节、权限和故障恢复验收，详细边界见 `docs/PRODUCT_MEDIA_ALIGNMENT.md`。

商户只读管理保持单体的门店隔离和角色规则：每次请求使用外部商户 Bearer 调用 merchant 权威会话，只有状态为 `ACTIVE` 且具有门店的 `TENANT`、`MANAGER` 可读，`VERIFIER` 无权访问。列表支持审核状态、券型、标题关键词和页码分页，按更新时间、ID倒序；详情对不存在和跨店商品统一返回 `VOUCHER_PRODUCT_NOT_FOUND`。product组合七张自有商品事实表，媒体ID仍来自商品历史事实，platform使用独立 `platform.media.product-read` 范围验证绑定状态、商品归属和封面/详情用途后返回有序摘要。该切片不写商品、媒体或商户数据。

本地验证已通过 infrastructure 32项（7项环境跳过）、clients 28项、platform 75项（18项环境跳过）和product 26项；相关模块编译通过，无DDL或Flyway变化。首次VM真实SQL验收发现product未注册MyBatis-Plus分页拦截器，`selectPage`未执行数据库分页；现已加入3.5.17同版本`mybatis-plus-jsqlparser`和MySQL分页拦截器，依赖树确认JSqlParser 5.2且无同库多版本。

最终提交`90e01ed`完成14组VM检查：TENANT/MANAGER可读，VERIFIER、停用和未登录账号按单体规则拒绝；状态、券型、关键词、页码和每页条数校验及更新时间/ID倒序真实分页通过；七张product事实、platform封面和详情媒体顺序、字符串ID、跨店与缺失隐藏一致。实际product/platform OpenAPI、Gateway内部路径隔离、merchant/platform中断失败关闭与恢复、三库夹具清理、上一版本回滚和当前镜像恢复均通过。三个服务均为只读根且无主机端口，仅Gateway发布18080。两个商户GET接口标记“已实现”，阶段12仍因写管理、审核、库存和交易能力未完成而保持“开发中”。证据见`docs/verification/product-merchant-read.json`及更新后的实际OpenAPI。

## 本地验证

- infrastructure：32 项，7 项环境测试按设计跳过。
- clients：26 项全部通过，其中 2 项为商品门店签名客户端真实 HTTP 测试。
- merchant：145 项全部通过，新增门店商品快照和专用范围门禁测试。
- product：13 项全部通过，覆盖公开路由、字符串 ID、销售资格、门店状态、四类结构化展示事实、错误映射及真实 Spring 构造器装配。
- product 聚合依赖编译通过；未修改 Flyway，仍使用既有 V1/V2。

前三次部署分别发现构造器选择、旧 JAR 复用和超出 `TIMESTAMP` 上限的验收夹具问题；每次均自动恢复上一版 merchant 并停止首次 product，未修改或删除数据卷。对应修复增加真实 Spring 装配测试、部署前强制聚合打包及执行时间后七天的待售夹具。

## 虚拟机验收

提交 `e4e6459` 已在虚拟机部署，13 组检查全部通过：

- 实际 Gateway 返回四类券型完整结构，库存、审核、销售时间和门店状态过滤符合单体规则。
- 400、404、503 错误、字符串 ID、封面兼容路径、实际 OpenAPI 和 Knife4j 均已核对。
- product 保持 Flyway V1/V2，共七张业务表和五张技术表；product 与 merchant 数据库账号双向越界访问均被拒绝。
- Gateway 拒绝 `/internal/**`；暂停 merchant 时商品查询明确失败关闭，恢复后正常返回。
- 首次版本回滚会停止 product 并恢复上一 merchant；随后恢复当前 merchant/product，镜像身份、路由和健康均通过。
- 两个容器均使用只读根文件系统，无主机端口；仅 Gateway 发布 `18080`；测试夹具已清理。

证据为 `docs/verification/product-public.json`、`docs/verification/product-deployment.json` 和 `docs/openapi/product-deployed.json`。本公开查询切片标记“已实现”，阶段 12 因其余商品能力未迁移而继续“开发中”。

## 商品媒体虚拟机验收

提交`33c1a87`完成12组检查：已审核但下架且库存为零的商品仍可读取真实SeaweedFS媒体字节；待审核、归属不符、用途不符和缺失媒体统一隐藏为404；专用签名范围、跨范围拒绝、Gateway内部路径隔离、实际双服务OpenAPI均通过。platform停机返回媒体服务不可用，对象存储停机在platform 10秒总超时后透传`OBJECT_STORAGE_UNAVAILABLE`，两类故障恢复后均重新读取成功。

测试夹具和对象已清理，上一platform/product版本回滚确认新路由不存在，当前版本恢复后镜像、健康、只读根、无服务主机端口及唯一Gateway 18080均通过。商品媒体子项标记“已实现”，阶段12仍保持“开发中”。证据为`docs/verification/product-media.json`及更新后的两服务OpenAPI。

## 2026-10-22 product商户空草稿创建（已实现）

已按单体迁移`POST /v1/merchant/voucher-products`：请求只含四类券型，product实时校验merchant权威会话，使用账号门店生成券型不可变、零库存、零销量、零限购、空规则且审核状态为`DRAFT`的商品。公开接口保持`201`、字符串ID和原错误结构，不新增公开幂等头；重复创建仍按单体语义生成不同草稿。

空草稿没有封面和详情媒体，响应直接组装空媒体快照，不调用platform。只有已存在媒体引用的商品查询才读取platform权威摘要；因此创建请求的本地事务只包含商品和Outbox，提交后也不存在会把成功创建误报为媒体依赖失败的窗口。

商品和`OperationAuditRecorded` Outbox在product同一本地事务提交，载荷只含商户账号ID、固定动作、商品ID、结果和请求追踪ID。事务外发布器只领取`roamly-product`的该事件，Broker确认后才确认Outbox；失败保留原eventId。platform审计消费者继续兼容identity的`AdminAuditRecorded`，并新增product生产者与`MERCHANT / VOUCHER_PRODUCT / MERCHANT_VOUCHER_DRAFT_CREATED`固定白名单，其他生产者、动作和对象组合拒绝。

本地14项商品测试、7项platform消费测试及相关模块编译已通过。非法券型JSON已补齐单体的`400 INVALID_REQUEST_BODY`映射。专用`roamly-product-audit`账号的真实发送、跨权限拒绝和Broker保留卷重建复验已通过。

VM最终提交`18890c6`完成13组检查：TENANT/MANAGER创建、VERIFIER/停用/未登录拒绝、必填与非法券型、四种券型精确默认值、重复请求生成不同草稿、商品与Outbox同事务事实、Broker确认、platform Inbox与审计落库、同eventId重复投递去重、Broker中断期间业务成功与原事件恢复、platform不可用不影响空媒体草稿、实际OpenAPI、Gateway内部路径隔离、V1/V2不变、夹具清理、上一product/platform镜像回滚和当前恢复均通过。两个服务保持只读根且无主机端口，仍仅Gateway发布18080。证据见`docs/verification/product-draft-create.json`及更新后的实际OpenAPI。本接口标记“已实现”，阶段12因编辑、复制、提交审核、上下架、库存与交易内部命令仍未完成而继续“开发中”。

## 2026-10-22 product商户商品编辑前置媒体协议（已实现）

platform V6新增`business_media_voucher_binding_state`，以商品ID串行化完整封面和详情媒体集合。product使用版本化`product-media-v2`身份及`platform.media.product-write`范围调用准备、提交、回滚和恢复查询；原v1只读身份继续保留用于旧镜像回退。准备只绑定新增临时媒体并保留原集合，product本地提交后才删除移除项，失败则恢复新增项为临时状态。命令使用服务身份、业务幂等键和请求指纹去重，外部Gateway继续拒绝全部内部路径。

本地infrastructure 32项（7项环境跳过）、clients 29项和platform 78项（19项环境跳过）通过，相关聚合编译通过。VM已完成V6前向迁移和9项专项，覆盖真实MySQL准备、回滚、两次提交、幂等冲突、旧媒体清理标记、v1只读身份拒绝写命令、恢复快照、Gateway隔离和夹具清理；完整platform回归通过。上一`18890c6`镜像可在V6数据库上健康运行且不暴露新路由，恢复`499847a`后新路由与只读容器均正常，仍仅Gateway公开18080。本前置标记“已实现”；公开PUT与product本地事务仍为“开发中”。

## 2026-10-22 product商户商品完整快照编辑（已实现）

已接入`PUT /v1/merchant/voucher-products/{productId}`、单体兼容完整DTO和`updateMerchantVoucherProduct` OpenAPI操作。product实时校验merchant权威会话和门店范围，只允许ACTIVE门店下的TENANT/MANAGER编辑DRAFT或REJECTED商品；跨店和不存在统一404，状态及乐观锁冲突保持409。券型不可切换，四券型字段边界、补贴合计、销售时间、有效期、预约、营业日时段、排除日期、套餐明细和媒体去重规则均保持单体结果；平台补贴不接受商户请求覆盖。

处理顺序为platform准备完整媒体目标集合、product本地短事务锁行并覆盖七张商品事实表、追加`MERCHANT_VOUCHER_DRAFT_UPDATED`审计Outbox和媒体恢复凭据，事务提交后再确认platform媒体。媒体准备失败不会写product；本地失败会回滚本次媒体准备；本地已提交但远程确认响应不确定时，相同账号和相同请求指纹可使用既有操作ID向前恢复。文件、内部HTTP、对象清理和消息发送均不进入product事务。

本地infrastructure 32项（7项环境跳过）、clients 29项、platform 78项（19项环境跳过）和product 41项测试通过，覆盖公开DTO校验、单体规则归一化、版本冲突、七表替换编排、媒体准备/提交顺序和审计追加；product/platform聚合编译通过。

VM提交`a229c5d`完成11组检查：权限和跨店隐藏、REJECTED恢复DRAFT、平台补贴保留、七张商品事实表完整替换、更新审计Outbox、媒体恢复回执、已完成旧版本重放409、券型冲突与缺失媒体无写入、platform中断失败关闭与恢复、RocketMQ审计恰好一次落platform Inbox、实际OpenAPI、Gateway内部路径隔离、V1/V2与V6不变、夹具清理、上一product/platform镜像回滚和当前恢复均通过。两个服务保持只读根且无主机端口，仅Gateway发布18080。本接口标记“已实现”，阶段12因删除、复制、提交审核、上下架、管理员审核、库存、销量和交易快照仍未完成而继续“开发中”。证据见`docs/verification/product-draft-update.json`及更新后的实际OpenAPI。

## 2026-10-22 product商户提交审核（已实现）

已接入`POST /v1/merchant/voucher-products/{productId}/submission`、原`submitMerchantVoucherProduct`操作ID、版本DTO和8至128位`Idempotency-Key`。product在本地短事务内锁定门店商品，只允许完整DRAFT提交；完整性规则保持单体的标题、封面、金额、库存、限购、销量、销售期、有效期、七天使用时段、预约和四券型明细约束。成功时将审核状态推进为PENDING、清空销售状态、重置可用库存、保存提交幂等键与`productId:version`指纹、记录提交时间、版本加一，并与`MERCHANT_VOUCHER_SUBMITTED`审计Outbox同事务提交。同键同指纹重放返回既有PENDING事实，异键或异指纹保持409。

定向24项测试通过，覆盖Controller头部和DTO、完整与缺失使用日规则、状态推进、库存重置、审计聚合版本、同键重放和异键冲突；完整聚合回归通过infrastructure 32项（7项环境跳过）、clients 29项、platform 78项（19项环境跳过）和product 50项。

VM镜像`80282de`完成12组检查：实际Gateway权限和跨店隐藏、资料不完整与陈旧版本无写入、短幂等键校验、同键并发只产生一份PENDING事实和一条提交Outbox、同请求重放、异键与异指纹冲突、platform在本地提交后的响应故障及恢复、RocketMQ审计恰好一次落platform Inbox、实际OpenAPI、Gateway内部路径隔离、product V1/V2与platform V6、夹具清理、上一版本回滚、当前恢复、只读根和唯一Gateway 18080均通过。本接口标记“已实现”，证据见`docs/verification/product-submission.json`。删除草稿暂缓：在trade下单编排迁移前，仅做“先查订单再删除”存在并发下单窗口，不能满足单体的原子业务结果。

## 2026-10-22 product平台补贴治理（已实现）

`PUT /v1/admin/voucher-reviews/{productId}/platform-subsidy`已迁移。该命令使用identity权威管理员会话和`VOUCHER_REVIEW`权限，只在product本地事务更新平台补贴与版本，并以Outbox异步记录管理员审计。金额上限、精确版本、合计优惠不超过售价、0取消以及不改历史订单的结果保持单体规则。本地32/29/79/58项聚合测试通过，其中基础设施7项、platform 19项按环境跳过。

VM提交`a58d346`完成12组检查，覆盖权限、校验、金额边界、设置与取消、不限审核/销售状态、同版本并发单写、identity停机无写入、RocketMQ审计恰好一次、实际OpenAPI、Flyway、夹具清理、上一版本回滚与当前恢复、只读根和端口隔离。该接口标记“已实现”；阶段12整体仍为“开发中”。证据见`docs/verification/product-platform-subsidy.json`。

## 管理端商品审核列表与详情（已实现）

`GET /v1/admin/voucher-reviews` 和 `GET /v1/admin/voucher-reviews/{productId}` 已完成本地实现。identity提供实时管理员权限，product读取自有商品事实，merchant以单次批量内部查询提供门店与TENANT主账号摘要，platform提供详情媒体。列表保持审核状态、券型、门店、标题/副标题关键词筛选及 `submitted_at,id` 倒序分页；详情保持单体完整字段、当前门店状态参与的销售状态重算和三类专属规则字段为空的既有响应。

内部请求只允许签名GET，查询字符串按实际传输编码纳入签名，最多100个正整数门店ID；不传外部Bearer、XID或幂等键。本地完整聚合回归通过32（7项环境跳过）/30/147/65项。VM提交`b365938`完成14组检查，覆盖管理员权限、四类筛选、稳定分页、销售状态、完整详情和媒体顺序、单体固定空字段、400/401/403/404/503、三类下游中断恢复、GET只读、实际双服务OpenAPI/Knife4j、非目标UI关闭、内部路由隔离、V2/V4/V6、夹具清理、旧镜像回滚和当前恢复。merchant/product均为只读根且无主机端口，仅Gateway发布18080。两条接口标记“已实现”，阶段12继续“开发中”；无数据库结构、依赖和消息变化。证据见`docs/verification/product-admin-review-read.json`。

## 管理端商品审核通过与驳回（已实现）

两条公开POST已完成本地实现。每次请求先由identity实时校验管理员会话与`VOUCHER_REVIEW`，product本地事务再锁定商品、核对PENDING和精确版本、保存8至128位幂等键及SHA-256请求指纹，并将审核事实与`OperationAuditRecorded` Outbox原子提交。同键同指纹返回首次结果，异键、异指纹或相反决策返回单体原409；原因先trim，空白原因按400拒绝。审核通过保留单体实际的空`sale_status`结果，不自动上架。

返回结果中的历史审核人显示名使用identity最小管理员摘要，已停用管理员仍可展示，已删除管理员返回空。product v2身份范围限定为`identity.admin.verify`和`identity.admin.summary`；platform只接受ADMIN/VOUCHER_PRODUCT下的`VOUCHER_APPROVED`、`VOUCHER_REJECTED`固定动作。本地聚合测试通过。

VM提交`c0453a5`完成13组检查：权限、幂等头和DTO校验、陈旧版本、通过与驳回事实、原审核人重放、确定性冲突、相反决策并发单写、identity故障关闭、RocketMQ Inbox和审计恰好一次、实际OpenAPI/Knife4j、Gateway隔离、V2/V6迁移、夹具清理、旧版本回滚、当前恢复和端口隔离均通过。两个接口标记“已实现”，阶段12继续“开发中”。证据见`docs/verification/product-review-decision.json`。

## 商户商品主动下架（已实现）

`POST /v1/merchant/voucher-products/{productId}/off-sale`已完成本地实现。每次命令先实时校验merchant账号为ACTIVE、已绑定门店且角色为TENANT或MANAGER，再在product本地短事务以`id + shop_id`锁定商品。只允许审核状态APPROVED且销售状态为空、ON_SALE或SCHEDULED的商品推进为OFF_SALE；精确版本、跨店隐藏、原因trim和单体错误码保持不变。成功状态、幂等事实、版本加一与`MERCHANT_VOUCHER_OFF_SALE`审计Outbox原子提交，远程认证和消息发送均不进入事务。

单体实现把`SHA256(productId:version)`继续拼接`|OFF_SALE|reason`，但单体和微服务结构真源都把目标列定义为`char(64)`，非空原因会超过字段长度。微服务对这条完整语义串再做SHA-256，外部仍保持同键同版本同原因重放、原因或键变化冲突，仅修正内部存储表示。null原因和trim后的空原因按单体得到相同指纹，但审计原因仍分别保存为null和空字符串。定向27项及完整product 83项测试通过。

VM提交`7dd94ea`完成14组检查，覆盖权限、跨店隐藏、参数、版本、状态、原因边界、重放冲突、同键并发、merchant故障关闭、platform停机与RocketMQ恢复后恰好一次消费、实际OpenAPI/Knife4j、Gateway内部隔离、Flyway版本、夹具清理、三服务回滚恢复、只读根和端口隔离。10个商品夹具与5个审计事件已清理；merchant V4、product V2和platform V6保持不变。接口标记“已实现”，未覆盖断电、多Broker故障切换和TLS，阶段12继续“开发中”。证据见`docs/verification/product-off-sale.json`。

## 商户从未提交草稿删除（已实现）

`DELETE /v1/merchant/voucher-products/{productId}`已完成迁移。merchant权威会话和门店范围先于业务写入校验，product只允许`review_status=DRAFT`且`submitted_at IS NULL`；trade新增`GET /internal/v1/products/{productId}/order-existence`，只向持有`trade.product-order.read`的roamly-product返回商品ID和订单存在性，已有任意订单保持`VOUCHER_PRODUCT_HAS_ORDERS`。

删除采用“platform媒体准备空集合 → product本地删除与审计/恢复事实提交 → platform媒体确认”的恢复协议。product事务覆盖六张子表、商品主表、审计Outbox和`command_deduplication`恢复凭据，不把HTTP、对象清理或RocketMQ发送放进数据库事务。确认结果未知时同一商户和门店可恢复媒体清理，完成后移除恢复凭据，后续普通重复删除保持单体404。单体基线10项及微服务clients 31项、trade 4项、platform 79项（19项环境跳过）、product 89项通过，覆盖Controller、编排、子表清理、trade最小DTO/签名与scope交叉拒绝、platform动作白名单和服务边界。

VM提交`7bf2c29`完成12组检查，覆盖权限和跨店隐藏、状态限制、真实订单阻断、trade/platform停机失败关闭与恢复、七表删除、媒体提交、普通重放404、RocketMQ Inbox和审计恰好一次、三服务实际OpenAPI、Gateway内部隔离、Flyway、四库夹具清理、旧版本回滚、当前恢复、只读根和端口隔离。部署中发现当前清单错误回退到只读`product-media-v1`，已恢复版本化`product-media-v2`写身份并复验通过。接口标记“已实现”，VM尚未注入媒体提交响应丢失、断电、多Broker故障切换和TLS。证据见`docs/verification/product-delete.json`。

## 交易域内部商品权威能力（已实现）

固定内部契约为`GET /internal/v1/products/{productId}/purchase-snapshot`以及三个POST：`stock-reservations`、`stock-restorations`、`sales-confirmations`。Long ID以字符串返回，数量限制1至100；POST强制8至128位幂等键。快照不输出Entity，也不包含门店活动判断。预占条件、SOLD_OUT推进、库存返还、销量累计和版本递增均直接对齐单体Mapper。

本地已完成DTO、签名OpenFeign客户端、product服务身份门禁、数据库nonce、命令去重、Mapper条件SQL和服务测试。完整回归为infrastructure 32项（7项环境跳过）、clients 33项和product 103项。VM提交`e3d49ce`完成12组检查，覆盖签名和重放、最小快照、库存/销售状态/销量、幂等、失败回滚、两请求并发、实际OpenAPI、Gateway隔离、V2、夹具清理、旧镜像回滚和当前恢复。首次启动装配失败和MySQL无符号二次减法均已修复并形成回归约束；处理顺序改变但业务结果不变。证据见`docs/verification/product-trade-authority.json`。单体不存在商户上架接口，本项目不新增该业务动作。

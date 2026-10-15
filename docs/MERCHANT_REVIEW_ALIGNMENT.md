# 消费认证点评迁移对齐

状态：已实现

## 公开接口

- `GET /v1/shops/{shopId}/reviews`
- `POST /v1/shops/{shopId}/reviews`
- `PUT /v1/shops/{shopId}/reviews/me`
- `DELETE /v1/shops/{shopId}/reviews/me`

## 固定业务规则

- 列表公开访问，只展示`NORMAL`点评，支持`LATEST`与`HIGHEST_SCORE`，排序后分页；停用或不存在门店统一返回`SHOP_NOT_FOUND`。
- 写操作只接受identity消费者会话。创建前必须由trade权威确认当前用户在本店存在`USED`券，并保存最近核销券ID快照；merchant不能读取trade数据库或用投影判断资格。
- 同一用户与门店终身只有一条点评行；已删除点评不能重新创建。评分为1至5，正文去除首尾空白后1至2000字，媒体最多9个且不能重复。
- 创建、更新和删除必须重算merchant自有`shop.comments`与十分制`shop.score`。更新完整替换正文、评分和媒体顺序；删除为逻辑删除并移除媒体关系。
- 作者与当前用户身份只来自identity最小摘要和权威会话；媒体状态、归属与受控读取只来自platform。下游失败时写命令失败关闭，不能把过期投影当作资格或媒体事实。
- platform文件操作不进入merchant数据库事务。媒体准备、提交和清理使用稳定内部命令与可恢复状态，避免数据库回滚后文件已删除或进程崩溃后永久半完成。

## 单体真实基线

隔离单体MySQL/Redis已完成24项场景，覆盖非法ID、停用门店、分页与排序校验、公开空列表、消费者认证、真实核销资格、评分/正文/重复媒体校验、最近核销券快照、唯一点评、公开与本人可编辑标记、两种排序、更新、评分聚合、幂等删除及删除后禁止重建。

单体存在一个已确认的持久化缺陷：删除时调用`setContent(null)`，但`updateById`的非空策略忽略该赋值，导致`DELETED`行仍保留正文。微服务将使用显式SQL把正文清空；逻辑删除、唯一点评和聚合结果不变。该修复与员工启用的显式NULL修复采用同一原则，不放宽业务状态机。

## 实现前置

- identity：复用已实现的消费者会话校验和最小摘要；merchant独立Ed25519密钥只包含`identity.consumer.verify`与`identity.consumer.summary`，不复用管理员Bearer或现有管理员审核密钥。`94a1628`已部署，8项真实Nacos/OpenFeign检查覆盖真实注册、会话、最小摘要、管理员范围拒绝、注销即时失效、缺失用户404及Gateway双路径隔离。
- trade：只读权威接口已实现并在VM验收，按消费者与门店返回最近已核销券ID；调用只接受merchant的单一scope和Ed25519签名，并拒绝匿名、重放、错误签名/调用方/密钥、外部Authorization、Seata事务头、幂等命令头及未知内部资源。不开放订单、券Entity或数据库账号。
- platform：点评临时媒体上传/删除和三段式准备、提交、回滚已完成VM验收，继续由platform唯一写`media_asset`；消费者会话校验和点评命令分别使用独立最小权限身份。
- merchant：只写`shop_review`、`shop_review_media`与`shop`聚合，使用本地短事务、唯一约束和行锁；不启用跨库Join或远程文件事务。

当前已完成单体基线及trade、identity、platform三个跨服务前置。platform沿用`POST/DELETE /v1/media/images`和单体字段，文件仍限制10MB及JPEG/PNG/WebP，但不引入经营媒体的320像素下限。内部固定使用`binding-preparations → binding-commits / binding-rollbacks`：准备会锁定新增媒体但保留旧绑定，提交后才把被替换媒体标记删除，回滚则把本次新增媒体恢复为临时状态；`media_review_binding_state`保存操作ID及前后集合，首次并发准备以点评ID串行化，所有命令继续使用`command_deduplication`。

VM已完成25项真实Gateway、identity、SeaweedFS、签名、幂等和MySQL检查：匿名、错误类型、越权删除、重放、错误签名、无权限调用方、外部Bearer和XID均被拒绝；回滚恢复临时媒体，两次提交正确替换集合并删除旧对象。旧镜像回退和当前镜像恢复期间，全部媒体行与V3恢复状态保持，数据库未降级。platform前置标记“已实现”。

## merchant专用客户端边界

merchant源码现已使用三条互相隔离的内部客户端。`consumerIdentityClient`只允许消费者会话和正整数ID摘要路径：会话签名必须绑定唯一Bearer，摘要请求禁止携带Bearer；`tradeEligibilityClient`只允许最近核销资格GET；`reviewMediaClient`只允许四个点评媒体POST，并要求准备、提交、回滚携带幂等键，状态查询不得携带幂等键。三者都要求请求ID与追踪上下文、关闭Feign重试，并拒绝查询串、正文或事务头等不属于各自契约的内容。

入驻和头像继续使用`platformMediaClient`及原经营媒体密钥，点评命令已从该客户端白名单删除。消费者、trade与点评媒体网关只接收最小DTO并将下游不可用转换为明确503，不回退到本地投影或过期结果。当前客户端14项真实HTTP测试通过。

## merchant本地实现

四条公开接口、DTO、实体、Mapper和编排服务已实现。创建在trade确认最近核销券后预分配全局Long点评ID；platform先准备完整目标媒体集合，merchant再在本地短事务写点评、媒体ID关系、门店聚合与`ShopReviewChanged` Outbox，最后确认platform媒体。更新和删除沿用相同顺序，数据库失败会立即回滚准备状态并尝试恢复旧媒体集合。公开列表按原排序后分页，只从identity读取作者摘要，可选消费者会话只用于`editable`。

merchant V4将`shop_review.content`改为可空，使删除命令能显式写NULL；唯一键、状态码、历史核销券快照、索引和表归属不变。删除SQL同时删除媒体关系并重算聚合，已删除点评重放仍返回204且不重复追加事件。

本地验证已通过：Python部署与场景脚本语法检查、Java编译、14项clients测试、28项infrastructure测试（7项需显式数据库环境而跳过）及103项merchant测试。修复镜像`c93e98a`已在VM完成真实Gateway/OpenAPI、完整V1到V4启动和24项业务场景；23项与单体结果一致，删除正文按既定语义显式清理。

非空媒体恢复探针另经公开Gateway验证：正常创建保持媒体顺序；platform准备后、merchant提交前的窗口由相同更新请求继续提交；merchant点评、媒体关系和Outbox提交后、platform确认前的窗口沿用原eventId和operationId补齐确认回执；platform停机时更新返回503且merchant事实不变，恢复后相同目标成功。被替换媒体最终为`DELETED`，当前媒体为`BOUND`，删除点评后正文和最终媒体均完成清理。

本专题及阶段9标记“已实现”。无人值守后台扫描仍归阶段20，不作为阶段9公开业务结果的完成条件；详细证据为`docs/verification/merchant-review.json`和`docs/verification/merchant-review-recovery.json`。

首次VM部署预检在修改容器前发现identity当前Compose使用后续合并的信任文件，而非merchant生成的中间文件路径。部署检查已改为按Compose `env_file`覆盖顺序解析最终公钥集合，并精确核对调用方、keyId和scope；同样核对platform与trade的有效信任内容。该次预检没有替换容器或执行V4。

修正预检后的首次镜像启动暴露运行时装配缺口：MyBatis-Plus默认ID生成器可由框架内部使用，但不是可注入的Spring Bean。V4已在真实MySQL成功执行且`shop_review.content`确认为可空，应用在业务接口开放前因缺少Bean而失败，脚本随后恢复`e00d3e1`且旧镜像在V4上健康。merchant增加条件Bean复用MyBatis-Plus默认雪花生成器后，`c93e98a`重新部署并完成上述全量验收。

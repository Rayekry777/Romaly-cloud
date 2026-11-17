# identity管理员认证审计投递（已实现）

## 已有业务规则与本期范围

仅接入AdminAuthServiceImpl中原单体的登录、注销和改密审计位置。登录失败先更新原失败计数，再记录失败；未找到账号用规范化用户名SHA256前32位代替用户名，已找到用账号ID，第6次及后续锁定窗口请求使用空actorId与摘要。登录成功、退出成功记录原动作；改密在业务校验前注册审计，校验或事务失败转FAILED/“业务事务已回滚”。原API、Token、权限、错误码、失败窗口、密码版本及强制改密规则保持不变。

IdentityAdminAuditService复制原afterCompletion规则：已提交保留原结果；其他事务完成状态把结果转FAILED，原SUCCEEDED时覆盖回滚原因，原FAILED保留原因；原因按Java原规则截断500字符。无事务立即调用独立writer。尚未迁移的管理员写治理、商户业务和实时断连不算本期完成。

## 持久化与传输

IdentityAuditWriter通过REQUIRES_NEW在identity.event_outbox保存AdminAuditRecorded。eventId为稳定技术UUID，也作为平台Idempotency-Key；AUDIT_COMMAND聚合技术ID是同一事件ID，version=0，属于不可变追加事实，不参与业务投影覆盖。occurredAt记录本次持久化时刻，producer=roamly-identity，topic沿用roamly.domain-event。payload为原审计字段，不包含Token、密码、原用户名；原单体traceId为空时保持为空，投递追踪使用独立信封traceId。

RocketMQ适配器已实现且支持条件启用。VM 当前显式设置`RAY_AUDIT_TRANSPORT=rocketmq`，IdentityAuditPublisher领取同一事件并通过ACL账号`roamly-identity-audit`发送合法物理Topic；Broker接受后才确认。HTTP适配器仅领取本producer+eventType的COMMITTED/PENDING或过期SENT，短事务领取30秒租约，释放事务后经Nacos/OpenFeign调用platform，再用当前租约条件确认。成功回执才CONFIRMED，超时/5xx/404/429延后5秒重试；其他4xx保留1小时并记录需人工检查（不是已接入死信队列）。再次投递保留事件ID和payload、重新签名，平台去重返回原auditId。不存在双通道同时发布；后续Broker接入必须先完成按eventType的传输交接，禁止通用publisher同时领取这些事件。

每轮最多20条。未启用XXL-JOB时保留临时@Scheduled每秒唤醒；启用`ray.job.enabled`后该兼容调度不创建，由`identityAuditDelivery` Bean任务每5秒串行唤醒同一个有限批量服务。ray.audit.delivery-enabled只控制兼容调度，不关闭审计保存。调度器能区分空队列、Broker确认和保留待重试结果，存在保留事件时向XXL-JOB报告失败，同时继续沿用原eventId、数据库租约及5秒可用时间。

## 故障边界与数据归属

网络调用不进入业务事务或Seata，不让平台不可用改变登录/改密结果。平台接收无需回调identity验证已登出的操作者，从而避免循环调用。

已成功持久化的命令可在进程重启、租约失效、平台恢复和丢失回执后重试。与原单体一样，业务完成到afterCompletion保存之间的进程退出，以及本地审计存储失败仍可能丢失审计；失败仅脱敏日志，不回滚业务。这里不承诺零丢失，也不把原SQL业务库写失败改成认证成功。

仅增加identity自有event_outbox数据，无Flyway、字段、索引或跨库权限变化。平台仅追加自身operation_audit_log与自身命令回执。实际跨库SQL只存在验收脚本，分别使用两域独立账号。

## 配置与部署

identity内部出站caller=roamly-identity、key-id=identity-audit-v1，独立INTERNAL_PRIVATE_KEY。受信平台配置合并公钥到新的内容哈希receiver文件；identity的incoming identity权威查询密钥保持不变。平台先部署生产公钥，再部署identity生产私钥。旧.env不覆盖，新凭据文件0600。

沿用已有OpenFeign/Cloud BOM，无新第三方版本。identity新增roamly-clients依赖，实际OpenAPI没有增加公开/内部操作；仍22项公开及3项内部。默认dev开启投递，IDEA需要VM数据库/Redis和独立出站私钥；未启用discovery时显式配置platformAuditClient.url进行本地调试，测试自动禁用轮询。

## 验收

单体固定提交61530c8运行16项共同场景，包含14条审计事实；覆盖未知账号/已停用/密码错误、限频、成功登录、退出、改密回滚和成功、DTO失败不产生审计。微服务使用同一场景比较结果、actor/object ID语义、动作、结果、原因、空trace字段与重复数量，不比较自然变化的数据库自增ID和实际发生时间。

本地真实事务测试覆盖afterCompletion前不可见、提交/回滚、已有失败原因及500字符边界、审计持久化失败不影响业务提交；限定Outbox领取不消费其他producer，旧租约不能确认。单元测试覆盖原载荷重试、非法回执、旧版本404和冲突409处理。

VM验证脚本还将停止platform后完成登录、保留待投递事件、重启identity、恢复platform、模拟仅当前新fixture的本地回执丢失并重放，要求事实与回执不重复。故障演练不删除卷、不覆盖真实.env、不更改已有账号或未知事件。最终状态须以远程实际证据为准。

本地验收：identity原39项及新增7项测试均已运行通过（新增第4项publisher用例单独复验），4项Feign与8项基础设施测试通过，零跳过。隔离单体16项认证/审计场景、14条审计事实基线采集通过；实际identity OpenAPI重新导出且无操作/响应结构变化。compile、dependency:tree、package及边界检查通过，VM新SHA验收待执行。


### 管理员认证审计生产子阶段最终验收（已实现）

identity与platform运行`0e95a8f`，Gateway保持`7cf6a39`。ADMIN_LOGIN、ADMIN_LOGOUT、ADMIN_PASSWORD_CHANGE已由真实identity请求产生，经本域Outbox和独立Nacos/OpenFeign服务身份投递到platform，包含改密事务成功和回滚。16项单体/微服务共同场景中的14条审计事实逐字段语义一致，未记录原始用户名、密码或Token。

本地46项identity测试、4项Feign与8项基础设施测试通过且零跳过；实际OpenAPI重新读取，identity仍22项公开+3项内部、platform仍1项公开+1项内部，公开契约无变化。编译、依赖树、打包、Python编译、51表归属与服务边界通过；Flyway保持V2。

VM的5项故障恢复验证通过：platform停止时管理员登录仍成功，Outbox保留失败尝试；identity重启后保留同一事件和会话；platform恢复后自动确认；仅对当次fixture模拟本地回执丢失并重投，平台仍为原auditId及一条事实。身份服务还回滚至上一已验证`1a78442`再恢复`0e95a8f`，原账号保持可用。22项消费者安全（部署时）、21项管理员会话、35项管理员查询、23项审计查询对比均通过。

实际生产私钥/受信公钥与单一platform.audit.identity范围已核对；Gateway/identity/platform均通过真实Nacos发现，无固定平台地址覆盖或跨服务库凭据。待投递审计为0，6容器健康，仅Gateway18080公开，受限最近日志与私钥泄露检查通过。临时单体基线依赖已停止，数据卷和原单体仓库未修改。

限制保持明确：VM当前identity管理员审计使用RocketMQ Outbox生产端，platform专用消费者Inbox已在后续子项实现；HTTP仅保留兼容回退。XXL-JOB投递与身份审计死信处理已实现，完整观测仍待后续阶段；afterCompletion本地保存前崩溃或保存失败仍保留原单体同类缺口，不承诺零丢失。管理员会话跨platform实例实时断连已由后续子项完成；其他业务域与完整资料未完成，阶段8/10/20整体继续开发中。

证据：`docs/verification/identity-audit.json`、`identity-audit-operations.json`、`identity-audit-tests.json`、`identity-rollback.json`及既有接口回归文件。


2026-09-26：identity新增条件RocketMQ发布配置与5项发布器测试，默认HTTP行为不变。生产账号只允许`roamly-domain-event`发布，凭据由VM安全目录生成并只读挂载；真实管理员审计、Outbox确认和Broker不可用重试已在VM验收，详见文末证据。


### 2026-09-26 RocketMQ 真实生产与恢复验收

identity 公开管理员认证接口保持不变。通过真实 Gateway 登录产生的 `AdminAuditRecorded` Outbox 事件已被 Broker 接收，`queryMsgByKey` 返回消息定位信息；停止 NameServer/Broker 后再次登录，事件保持未确认且 attempts 增长；恢复两个容器后同一 eventId 重试并变为 `CONFIRMED`，再次查询成功。

本轮证据为 `docs/verification/identity-rocketmq.json` 和更新后的 `docs/verification/identity-deployment.json`。该次验收只确认identity生产端；后续platform消费、Inbox去重及审计落库证据见`docs/verification/platform-rocketmq.json`。RocketMQ延迟/死信、Seata结果适配、NameServer客户端鉴权、TLS、断电/强杀和跨版本回滚仍未验证。

## 2026-10-15 会话失效事件复用发布器（已实现）

RocketMQ模式下，identity发布器在`AdminAuditRecorded`为空时继续领取`AdminSessionInvalidated`，复用同一最小ACL账号和`roamly-domain-event`，不扩大Topic权限。审计HTTP兼容路径不领取会话事件。platform审计消费组按事件类型分流：审计仍落库，会话事件写Inbox后通过签名Redis通知关闭所有存活platform实例的SSE。

首轮VM的14项检查覆盖真实注销、仅显示名更新、角色变化、停用、重复投递和Broker中断恢复。停用业务在消息服务不可用时仍提交；恢复后原eventId完成确认，Inbox只有一条记录并关闭原连接。后续双platform实例14项检查验证真实注销关闭两边连接、伪造Redis通知被拒绝且Inbox仍为一条。密码修改与密码重置由本地事务测试覆盖。XXL-JOB调度已由后续子项实现；完整观测仍待后续阶段。证据见`docs/verification/admin-session-invalidation.json`与`platform-session-fanout.json`。

## 2026-10-15 XXL-JOB投递任务（已实现）

identity已加入独立`roamly-identity`执行器和`identityAuditDelivery`任务。本地兼容调度与XXL-JOB调用同一`IdentityAuditDeliveryService`，每轮最多20条；发布器新增不含载荷的`EMPTY/CONFIRMED/RETAINED`结果供调度观测，不改变原布尔兼容入口、Outbox状态机、RocketMQ ACL或公开接口。启用XXL-JOB时旧本地轮询自动关闭，避免两个调度源重复领取。

本地identity及上游共70项测试通过，23项需显式真实环境的集成测试按设计跳过；其中批量服务3项、发布器6项和双调度互斥3项全部通过。VM镜像`07931f0`完成13项检查：停用XXL任务时审计事件保持`PENDING/attempts=0`且无任务日志，证明旧调度未运行；启用后由`http://identity:9998`确认。Broker中断时任务返回失败并保留原eventId，恢复后同一事件从1次尝试增加到3次并确认，Broker按原Key可查询。任务继续启用，容器全部健康，受限日志无凭据且仍只公开Gateway 18080。本子项标记“已实现”，证据见`docs/verification/identity-xxl-job.json`。

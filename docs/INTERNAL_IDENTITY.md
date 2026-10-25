# 内部服务身份与Feign（开发中）

## 已实现代码范围

- identity新增GET /internal/v1/consumers/session与GET /internal/v1/consumers/{userId}，分别要求identity.consumer.verify与identity.consumer.summary权限。消费者会话仍执行StpUtil.checkLogin，逐次读取user；不新增单体没有的消费者停用字段。
- 服务请求凭据独立于外部Bearer和Gateway地址签名，Ed25519每调用方私钥与keyId、公钥、caller及权限白名单绑定。接收服务只持公钥，可并存多个keyId支持轮换准备；实际轮换演练尚未执行。
- 签名绑定接收服务、caller、方法、原始路径/查询串、requestId、traceparent、Authorization、XID、幂等键及正文SHA256。30秒前后时间窗、随机nonce，接收方Redis SET NX保留65秒防重放。上下文头缺失或重复、签名篡改、旧签名、未知caller拒绝401，越权限403，防重放存储不可用503。
- 目前开放五个GET权威查询，带请求体和其他方法拒绝；尚未实现跨服务业务命令与Seata传播，协议预留签名字段不等于已验收这些能力。
- 新roamly-clients模块仅包含Feign契约和传输配置，不含Entity/Mapper；DTO位于roamly-api。客户端配置仅作用identity，禁用隐式重试与请求日志，连接2秒/读取3秒配置用于验收进程，实际业务调用方必须显式继承同等超时约束。不存在身份成功降级。
- 一个一次性verification/internal-call-probe调用进程使用自身roamly-verification凭据，经Nacos和OpenFeign调用真实identity；不提供HTTP服务，不冒充已迁移业务域。私钥仅注入调用进程，受信公钥及只读权限注入identity，均在VM受限独立文件中，不修改已有core.env。
- OpenAPI当前27项原公开操作+5项internal，消费者与管理员session安全声明为服务签名AND对应Bearer；消费者摘要仅id/nickName/icon，管理员摘要仅id/displayName/role/status，ID始终字符串。Gateway的internal拦截不变，prod继续关闭文档。

## 验证与状态

21项identity单元/真实HTTP/MySQL/Redis测试通过，另1项服务防重放Redis故障测试通过。新1项Ed25519签名字段/正文/时钟篡改测试、2项真实Feign HTTP测试验证有效签名和超过JS安全范围的字符串ID、503及超时均不重试或返回有效身份。编译、依赖树和服务边界反例通过。

依据https://docs.spring.io/spring-cloud-openfeign/reference/spring-cloud-openfeign.html ：使用客户端级RequestInterceptor、Retryer.NEVER_RETRY、connectTimeout/readTimeout、SpringDecoder及LoadBalancer。BOM解析OpenFeign5.0.3/Feign13.6.1；Swagger注解2.2.47保持实际Springdoc传递版本。框架运行由真实HTTP测试确认，VM Nacos/Feign调用已通过，证据见verification/internal-feign.json。

## 范围限制

此期内部HTTP仅用于隔离Compose网络，外部只Gateway18080；尚未配置mTLS、完整分区策略或全链路OpenTelemetry。traceparent和requestId已签名/传递，但不能宣称完整分布式追踪已实现。商户权威身份、业务资源归属及命令去重需后续领域迁移；管理员内部授权已完成本轮VM验收；服务身份不授予用户角色或资金权限。

IDEA：identity必须显式注入INTERNAL_TRUSTED_KEYS_JSON；测试脚本自动生成临时公私钥。内部验收进程同时需要Nacos受限账户与INTERNAL_PRIVATE_KEY，不允许将私钥复制到identity服务配置。VM配置生成器只首次创建、权限600且拒绝覆盖不一致内容。停止验收进程不会删除测试账号或数据卷。

远程验收：90ff159 identity健康部署；verification/internal-call-probe以独立roamly-verification凭据通过Nacos/OpenFeign调用真实identity，创建账号、读取session和最小摘要、验证注销即时失效、缺失用户404，并确认Gateway直接internal为404。探针无监听端口，结束后不删除测试数据。


## 管理员权威授权（已实现）

- `GET /internal/v1/admins/session?permission=AUDIT_READ`要求独立服务scope `identity.admin.verify`和有效admin域Bearer同时成立。调用参数必须为`[A-Z][A-Z_]{0,63}`；原始查询串绑定签名，不能替换目标权限。
- 每次读取当前ACTIVE账号、角色和force_password_change。未知/不足权限403 ADMIN_FORBIDDEN；强制改密403 PASSWORD_CHANGE_REQUIRED；停用/注销/跨登录域401。参数缺失/非法400，服务防重放存储故障503；客户端不降级或重试授权成功。
- DTO仅字符串id、role和不可变permissions列表；其他服务仍负责资源归属、门店范围和业务状态，不用本接口替代这些检查。
- 新独立验收caller `roamly-admin-verification`仅获得管理员scope；既有消费者caller仍只有consumer.verify/summary。两者互调必须403。签名私钥各自只注入对应验收进程。
- `scripts/internal_admin_env.py`首次生成独立凭据（600权限），将接收端合并公钥写入按内容哈希命名的新文件；不覆盖原consumer配置、凭据或core/.env，旧镜像回滚继续引用旧文件。
- `scripts/verify_internal_admin_feign.py`使用身份库自有账号创建临时测试管理员，经Gateway登录后从VM内部Nacos/Feign验收；Token只写入随机命名600权限临时文件并在finally删除，镜像和证据不保存Token。探针无端口、无常驻进程，不代表platform已迁移。
- 本地39项identity测试与4项Feign测试通过；运行时OpenAPI已同步，实际VM部署与探针验收待源码提交后执行。IDEA启动仍使用原profile和必填配置，管理员探针需额外选择`ray.verification.mode=admin`并注入测试会话，仅用于验收。


远程验收补充：ff08b10的9项管理员内部Nacos/Feign、消费者内部调用、35项管理员查询、21项管理员安全及22项消费者安全均通过。受限日志发现Nacos客户端默认user.home指向不可写目录，导致日志Appender报错；identity与有限验收探针显式设置Java user.home=/tmp，沿用现有64MB临时内存目录。该日志为开发验收临时诊断，不替代阶段20持久化采集；待修正配置的新SHA部署、日志与回滚复验。


最终验收：54c7438已部署，9项管理员Nacos/Feign、原消费者调用和双向服务范围隔离通过。回滚4ab4e25再恢复通过，39项identity与4项Feign测试0跳过；公开接口78项回归通过。临时凭据清理、只开放18080、真实OpenAPI与日志修正已验收，详见verification/internal-admin-feign.json、internal-admin-operations.json。平台审计、实时联动、商户权威身份及命令仍未实现。


## 管理员受控摘要（已实现）

- `GET /internal/v1/admins/{adminId}` 使用独立 `identity.admin.summary` 范围和 ServiceIdentity，不携带或接受外部 Bearer。请求继续绑定接收服务、调用方、路径、requestId、traceparent、时间戳与 nonce。
- 响应固定为字符串 `id`、`displayName`、`role`、`status`。接口允许读取已停用账号以保持历史审核展示，不把摘要结果当作当前授权；当前授权仍必须调用 `/internal/v1/admins/session`。
- `roamly-clients` 仅放最小 Feign 契约；merchant 后续管理端入驻查询只能通过该接口解析审核人，不得读取 `admin_user`。错误、超时或服务不可用不伪造审核人。
- 本地真实 MySQL/Redis 验证：identity 48 项、client 5 项通过；摘要覆盖有效和停用账号、错误 scope、Bearer 拒绝、非法/不存在 ID，实际 OpenAPI 为 27 项公开和 4 项内部操作。VM 的 `roamly-merchant` 调用身份、Nacos/OpenFeign、Gateway 外部拒绝及跨版本回滚均已验证。

管理端入驻只读查询需要同一商户调用方先通过`identity.admin.verify`实时校验当前会话，再按需用`identity.admin.summary`解析历史审核人。部署脚本为此生成新的`merchant-identity-review-v1`不可变身份，只授予上述两个范围；旧的摘要专用密钥保留但不覆盖。identity `21f56d9`已定向部署，7项真实Nacos/OpenFeign检查及跨版本回滚恢复通过，合并信任标记已实现。


最终验收：identity运行`21f56d9`，双范围探针版本`63bd4d7`。`identity.admin.verify`与`identity.admin.summary`完成7项真实Nacos/OpenFeign检查，并在回滚恢复后重复通过；公开认证与管理员治理回归保持。证据见`docs/verification/identity-admin-summary.json`、`identity-deployment.json`、`identity-rollback.json`及`identity-audit-operations.json`。该能力已由merchant管理端入驻列表与详情使用；审批和驳回仍未实现。

finance管理端退款只读工作台使用独立`finance-identity-admin-v1`身份，仅包含`identity.admin.verify`，不复用消费者会话或trade退款命令私钥。VM已验证财务角色通过、无权限角色403、identity停机时finance明确503、恢复后原管理员会话继续可用，以及双服务前后版本恢复；凭据只存在远端0600文件，证据见`docs/verification/finance-admin-refund-query.json`和`identity-deployment.json`。

## 管理员按ID权威复验（已实现）

- `GET /internal/v1/admins/{adminId}/authority`只接受持有`identity.admin.verify`的服务身份，显式拒绝外部Bearer。它用于一次性SSE票据消费后重新读取账号事实，不能从票据中的旧权限快照恢复授权。
- 返回仍为字符串`id`、当前`role`与固定`permissions`；账号不存在或已停用返回401。角色变更立即反映，强制改密状态不阻断已签发票据的复验，这与单体`currentAdminById`保持一致；强制改密账号在票据签发入口已被拒绝。
- 本地真实数据库集成测试已覆盖角色变更、停用、错误scope、Bearer拒绝和OpenAPI。identity与platform镜像`1e83907`已通过真实签名、Nacos/OpenFeign、角色和停用状态复验；证据见`docs/verification/admin-sse.json`。

## content 动态更新专用范围（已实现）

动态更新新增三组最小权限：`identity.consumer.content-profile` 读取作者当前城市，`merchant.post.placement` 解析普通/探店位置，`platform.media.post-write` 执行媒体准备、提交、回滚与状态查询。三组调用分别使用独立轮换后的密钥 ID，并保留旧只读公钥供已部署版本回滚；调用端私钥继续只存在 VM 的 0600 文件。VM已验证三组独立身份、范围拒绝、Nacos/Feign、Gateway内部路径隔离和完整更新链路，凭据未写入仓库或证据，状态为“已实现”。

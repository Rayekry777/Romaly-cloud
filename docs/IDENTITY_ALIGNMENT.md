# Identity 迁移记录

阶段8开发中。本次闭合消费者认证、账号安全、消费者摘要与签到子集，业务源码来自单体61530c8，仅复制identity自己的User/UserProfile和Mapper，不引入其他业务Entity或Mapper。来源哈希见 `verification/identity-auth-source.json`；框架组装采用Boot4，Hutool保持原5.8.43。

## 已验证子项

- 短信场景：仅已注册用户可请求LOGIN，REGISTRATION拒绝已有手机号，60秒发送间隔，验证码2分钟有效且仅可使用一次。
- 注册在identity本地事务写入user、user_profile及UserRegistered Outbox；载荷只有字符串userId，不含手机号、密码或Token。事件写入失败时账号和资料一并回滚，原验证码可重试。BCrypt成本10，会话保留opaque Bearer。
- `UserRegistered`现由identity既有RocketMQ发布器精确领取；审计、会话失效和注册三类事件使用线程安全的轮转领取起点，单类内部仍按Outbox创建时间FIFO，持续审计流量不能饿死注册事实。继续使用原eventId、30秒租约、Broker确认后再确认Outbox的语义；HTTP审计兼容模式不领取注册事件，避免把非审计载荷误投platform HTTP接口。平台审计消费组订阅共享Domain Topic但对白名单外Tag执行成功空操作，注册事实保留给后续领域消费者。9项发布器测试与VM真实注册、Broker中断和恢复后的同eventId确认均已通过；本注册事实投递子项标记“已实现”。
- 密码登录按手机号与客户端地址累计失败，15分钟内达到5次后锁定；正确密码也不能绕过锁定窗口。
- 注销仅使当前Token失效；无Token、伪造Token、重复登出返回原401结构。
- 真实MySQL/Redis与生产配置运行测试4项通过；另移植原ConsumerAuthServiceImplTest，7项业务边界断言通过，共11项。
- 实际 `/doc.html`、swagger-config、`/v3/api-docs` 通过；5项operationId、安全声明、响应状态集合对齐完整单体运行结果，所有Schema引用可解析。
- 独立V1由专属账号校验；未新建或改写其他服务表。只添加隔离测试账号，不重置数据库。

## 未完成能力

管理员治理、跨服务头像/城市/公开资料、审计与实时失效联动、Outbox实际消息发布与跨服务消费尚未完成；消费者摘要与签到、权威内部身份接口已完成子项验收，不能把这些子项作为完整identity域已实现的证据。没有启用任何无身份保护的内部接口。

本地使用IDEA运行 `IdentityApplication`，设置独立数据库和Redis环境变量。默认dev使用Mock短信；prod关闭短信发送与OpenAPI数据。虚拟机为隔离测试环境，显式dev，仍关闭SQL自动初始化且由Flyway校验V1。

生产配置运行验收覆盖doc.html、API数据、swagger-config与其他UI均404，Mock短信503。当前Flyway同时校验V1/V2。业务源码的唯一处理扩展为注册事务内调用事件端口；来源清单哈希表示原单体文件，不代表加入Outbox后文件仍逐字相同。

部署显式设置JVM为Asia/Shanghai，JDBC强制本服务MySQL会话使用相同的+08:00时区，避免容器默认UTC改变自然日业务含义；不修改数据库全局时区或既有数据。真实连接断言数据库NOW与+08:00一致。

接入Gateway后，密码失败窗口的客户端地址必须由可信入口转发和服务端明确校验，不能直接相信任意外部X-Forwarded-For；该跨进程地址对齐仍待完成，不因直连HTTP测试通过而宣称网关登录限流已对齐。

## 2026-09-19 账号安全子项（已实现）

新增4项原有接口：POST `/v1/users/me/phone-change/sms-codes`、PUT `/v1/users/me/phone`、POST `/v1/users/me/password-change/sms-codes`、PUT `/v1/users/me/password`。迁移原账号安全Service、DTO、当前用户提供器；不引入其他服务依赖。来源哈希见 `verification/identity-security-source.json`。

- 保持旧密码、确认密码、手机号占用、原值不变、验证码场景/有效期/冷却与错误码；数据库提交后注销该用户全部会话。
- 17项测试通过：7认证单测、5账号安全单测、4真实dev运行测试、1真实prod配置测试。新增真实测试检查改密前两个会话同时失效、换绑后旧号消失新号可登录、错误验证码场景不写数据。
- 单体隔离数据库实际执行22项账号安全请求并保存 `baseline/identity-security-samples.json`；同一场景脚本用于VM部署验收，不保存手机号、密码或Token。
- OpenAPI现在实测9项操作，保留单体 `UserController_method` 标识、安全声明和DTO。原单体四个安全接口文档成功状态200错误；真实HTTP已确认204，新文档修正204并补充真实404/短信503，不改变业务响应。
- 未新增依赖或Flyway版本；仍仅操作identity.user及原Redis键。账号安全提交后Redis注销若失败的恢复行为沿用单体，本轮不扩展新业务保证。

资料、管理员和内部身份接口仍未实现；网关可信客户端地址与中间件发布仍待后续补齐。

远程验收：e1f1a30在192.168.126.129的Gateway入口通过22项与单体完全相同的场景；见verification/identity-security-parity.json。

可信地址开发验证：18项既有及新运行测试通过；新增有效签名/重放/伪造/独立失败窗口验证。入口proof原子去重使用独立Redis前缀roamly:identity:gateway-proof:，不改变原手机号+地址失败键算法；待当前源码SHA部署后补验收。

可信地址远程验收已完成（f47de0d），22项账号安全场景回归通过；参见verification/gateway-address.json。

截至7cf6a39：认证/账号安全共9项操作子集已实现；19项单元与运行测试通过。VM Nacos真实注册和LB转发下22项账号安全对齐及可信地址验证通过；资料、管理员、内部身份和消息发布仍未完成。

## 2026-09-19 消费者摘要与签到子项（已实现）

迁移 `GET /v1/users/me`、`GET /v1/users/{userId}`、`PUT /v1/users/me/check-ins/today` 与 `GET /v1/users/me/check-ins/streak`。摘要只读取 `roamly_identity.user`，公开响应仅包含字符串 `id`、昵称和头像；不存在用户继续返回 `USER_NOT_FOUND`。签到使用单体相同的 `roamly:user:sign:{userId}:{yyyyMM}` Redis 位图、上海自然日、重复签到幂等和低位连续统计，不新增业务表或跨库调用。

- 本地真实 MySQL/Redis 运行测试共23项通过，覆盖认证、账号安全、用户摘要、签到、OpenAPI和内部门禁；`mvn -B -pl roamly-identity -am test` 构建成功。
- 运行时 OpenAPI、操作基线和 `docs/baseline/API_ALIGNMENT.md` 已同步；四项操作状态更新为“已实现”。
- `07817d8` 已按提交 SHA 构建并部署到 `192.168.126.129`，仅更新 identity/Gateway；Gateway 公开摘要、未知用户 `USER_NOT_FOUND`、重复签到幂等、连续签到和 external internal 拒绝均通过，证据见 `verification/identity-user-summary.json`。旧单体和中间件数据卷未修改。

## 2026-09-19 管理员认证子项（已实现）

新增管理员独立会话域的最小闭环：`POST /v1/admin/auth/login`、`GET /v1/admin/auth/me`、`POST /v1/admin/auth/logout` 与 `PUT /v1/admin/auth/password`。管理员只读取和写入 identity 自有 `admin_user`，使用 `StpLogic("admin")` 与消费者会话隔离；登录失败按用户名和可信客户端地址使用 Redis 15 分钟窗口，停用账号与错误密码保持 `AUTHENTICATION_FAILED`，达到阈值返回 `ADMIN_ACCOUNT_LOCKED`。角色权限集合沿用单体固定映射，HTTP ID 保持字符串。

本地编译与测试共24项通过，OpenAPI 操作基线和快照已同步；提交 `9bbaf7a` 已按 SHA 部署到虚拟机。Gateway 真实回归覆盖管理员登录、角色和字符串 ID、管理员/消费者令牌互斥、注销失效、停用账号和 `ADMIN_ACCOUNT_LOCKED` 失败窗口，证据见 `verification/identity-admin.json`。管理员登录成功结构不把密码、服务密钥或内部凭据写入日志。

## 2026-09-19 消费者私有资料子项（开发中）

迁移 `GET /v1/users/me/profile`、`PUT /v1/users/me/profile` 与 `PUT /v1/users/me/nickname`。实现只访问 `user`、`user_profile` 两张 identity 自有表，保留字符串 ID、`USER_PROFILE_NOT_FOUND`、上海自然日生日校验、昵称每日一次条件更新和原错误码；头像、城市偏好和公开主页统计依赖 platform/merchant/content，留在后续服务阶段，不通过跨库查询或零值假成功替代。

本地 25 项测试（含环境跳过的真实测试）和 compile 通过，三项基线状态暂为“开发中”；待当前 SHA 部署后验证资料更新、未来生日拒绝和昵称二次修改限频，再改为“已实现”。

## 2026-09-20 资料行为基线与运行时文档修正（开发中）

隔离单体21项真实资料场景已采集到 `baseline/identity-profile-samples.json`；`scripts/identity_profile_scenarios.py`复用于微服务Gateway验证，覆盖匿名拒绝、空值字段省略、性别/生日写后读取、失败无副作用、昵称修剪与原值校验优先级、跨账号隔离和并发限频。未来生日HTTP错误是VALIDATION_FAILED；birthday=null保留原日期，不借迁移修正现有业务语义。

管理员登录401文档缺失在真实运行验收中发现并修正；登录保持security空数组。25项测试0失败0跳过，验证实际OpenAPI安全声明、JSON ErrorResult、所有引用和20项公开操作。未新增依赖，尚待新SHA虚拟机部署与21项对比通过。

## 2026-09-20 消费者私有资料远程验收（已实现）

1b5ea0d已在VM部署并健康。21项Gateway用例与隔离单体相同，涵盖匿名401、非法参数400与错误码、资料持久化、空值更新保留原值、另一账号隔离、昵称当日429及双请求竞争仅一成功。实际部署OpenAPI已保存至openapi/identity-deployed.json；SSH内网验证文档UI、引用、20项公开操作和2项内部操作、错误状态与登录安全声明。证据见verification/identity-profile.json；SHA取自正在运行的镜像。三项资料操作已实现，不代表完整身份域完成。

## 2026-09-20 管理员故障与改密边界（开发中）

修正移植时遗漏的Redis故障处理：读取、累加、TTL或清理失败均抛503/ADMIN_AUTH_SERVICE_UNAVAILABLE，坏计数按单体规则清理；7项定点注入测试确保失败不签发会话。登录503 OpenAPI改为application/json的ErrorResult，避免误引用成功响应。32项测试全部通过（0跳过），实际OpenAPI重新采集。隔离单体21项新增基线覆盖用户名校验/大小写、强制改密摘要、密码复杂度、错误原密码、相同密码、两会话注销、版本递增、停用与锁定窗口；新SHA部署后使用相同脚本对比。审计写入已在后续platform RocketMQ Inbox子项实现；SSE断开仍未实现，不宣称实时副作用已对齐。

## 2026-09-20 管理员边界远程验收（已实现）

b9e0c3c已部署。`verification/identity-admin-security.json`记录21项与隔离单体一致的会话/改密行为和数据库断言；新增测试管理员不依赖历史硬编码账号，不修改既有账号。`verification/identity-runtime-tests.json`记录32项测试0失败0跳过，Redis故障为本地定点注入而非共享VM停机实验。21项资料、22项账号安全与实际部署OpenAPI再次通过。admin_user无DDL变化；platform审计/实时联动、管理员治理与完整身份域保持未完成。

## 2026-09-20 管理员只读治理（开发中）

新增GET /v1/admin/users和GET /v1/admin/users/{adminUserId}，保留原分页结构与中文角色/状态、字符串ID、关键字修剪、LIKE通配符和ID升序。查询由本域Repository使用参数化JDBC实现，不引入分页依赖或共享Entity；计数后超出页保持原页码和空items，页偏移用long避免溢出。

管理员写治理已实现：POST创建、PUT编辑、POST启用、POST停用和POST密码重置均只写identity.admin_user，使用当前管理员权威权限、版本条件更新、最后平台超级管理员保护和目标会话失效；每个动作沿用单体的ADMIN_USER_*审计动作，经本域Outbox投递platform。真实Gateway验收覆盖首次改密、版本冲突、停用/启用和审计到达；完整身份域仍为开发中。

管理员已连接SSE失效联动已完成跨实例验收：注销、本人改密、角色变化、停用和密码重置会写入最小`AdminSessionInvalidated` Outbox事实，platform Inbox提交后经签名Redis通知关闭所有存活实例连接。显示名修改和账号启用不产生断连事件，保持单体语义。首轮14项VM检查直接覆盖注销、显示名、角色变化、停用、重复投递和Broker恢复；后续14项双实例检查覆盖伪造拒绝、真实注销双连接关闭和单Inbox记录。改密与重置由本地事务测试覆盖。

原管理员请求门禁迁移至服务端：每个请求读取账号状态与强制改密标记，只有PLATFORM_ADMIN拥有ADMIN_USER_MANAGE，权限判断早于目标ID解析。36项本地测试全执行通过；35项隔离单体基线涵盖正常/非法分页、交叉筛选、显示名搜索、SQL注入字面量、三角色403、强制改密403和角色/停用即时生效。管理员写治理随后已完成VM对齐，新增五项操作已纳入27项identity公开OpenAPI和审计证据。管理员会话跨platform实例实时断开已完成；业务刷新跨实例分发仍待实现。

## 管理员只读治理最终验收（已实现）

4ab4e25已部署并通过Gateway的35项单体对比，证据 `verification/identity-admin-query.json`。已部署OpenAPI重新采集到 `openapi/identity-deployed.json`；包含22项公开操作及2项内部操作，文档UI、引用和新接口200/400/401/403/404响应验证通过。本轮36项测试全运行通过；既有管理员认证/改密21项与消费者安全22项Gateway回归通过。无新依赖、表或迁移；只读治理已实现，创建/编辑/启停/重置及审计、实时联动仍未实现。


### 2026-09-20 管理员内部授权本地验收（开发中）

39项identity测试全部执行通过（0失败、0错误、0跳过），覆盖服务范围、签名重放/篡改/过期、必填权限参数、消费者Token隔离、权限变动/停用即时生效及强制改密。4项Feign真实HTTP测试验证查询串签名、最小DTO和503/超时不重试；相关模块compile、Python语法、51表归属与服务边界检查通过。实际OpenAPI为22项公开操作+3项内部操作，新增管理员操作声明ServiceIdentity AND BearerAuth。无新增依赖或Flyway；待提交SHA后部署并完成真实Nacos/Feign管理员探针及既有公开接口回归。


### 管理员内部权威授权最终验收（已实现）

源码`ff08b10`及部署修正`54c7438`已交付，VM当前identity运行`54c7438`。39项identity测试和4项Feign测试全部通过（0跳过）；真实Nacos/OpenFeign的9项管理员检查通过，原消费者调用及双向scope拒绝通过。35项管理员查询、21项管理员认证/改密、22项消费者安全共78项Gateway对比通过。已部署OpenAPI含22项公开操作+3项内部操作，服务签名AND管理员Bearer、最小DTO与Knife4j均已核对。

回滚至上一已验证版本`4ab4e25`再恢复`54c7438`通过，回滚前账号仍可用；恢复后的内部调用和管理员公开接口复验通过。5个既有测试容器健康，只有Gateway公开18080；identity受限日志和两类探针无ERROR，临时会话文件已清理，旧.env和数据卷未覆盖/删除。Nacos客户端改用现有/tmp临时目录，持久化日志与完整观测仍属阶段20待实现。

本子项可供后续platform调用，不代表platform已迁移。下一范围为platform审计接收与原审计查询，再接管理员写治理；实时联动、商户身份、其他业务服务以及Seata/RocketMQ/XXL-JOB保持未完成。证据见`docs/verification/internal-admin-feign.json`、`internal-feign.json`、`internal-admin-operations.json`与`identity-rollback.json`。

## 2026-10-15 点评消费者服务范围（已实现）

在既有消费者会话与最小摘要接口上为merchant新增独立Ed25519密钥，范围严格为`identity.consumer.verify`和`identity.consumer.summary`。该密钥不包含管理员校验或管理员摘要权限，也不复用入驻审核的管理员范围私钥。接收端只保存公钥，调用端私钥仅存在虚拟机0600受限文件；没有新增HTTP路径、Flyway、数据库账号或跨库查询。

`94a1628` identity镜像部署后，既有注册与22项账号安全基线通过。一次性只读探针经真实Nacos/OpenFeign完成8项检查：注册消费者、Bearer会话校验、`id/nickName/icon`最小摘要、管理员范围拒绝、Gateway两种internal路径拒绝、注销即时失效和缺失用户404。探针未发布端口，证据不保存Token或私钥；这只完成点评的identity前置，不代表merchant点评公开接口已经实现。证据见`docs/verification/identity-review-consumer.json`。

## 2026-10-20 content 城市资料前置（已实现）

新增 `GET /internal/v1/consumers/{userId}/content-profile`，仅向 `roamly-content` 返回字符串 `userId` 与 `currentCityCode`，范围固定为 `identity.consumer.content-profile`。接口不暴露手机号、生日、账号安全字段或 Entity；用户不存在保持 `USER_NOT_FOUND`。本地实现与最小 DTO 测试通过，VM已验证独立服务身份、Nacos/Feign、真实消费者城市及动态更新链路；identity既有注册、会话撤销和账号安全回归保持通过，状态为“已实现”。

## 2026-11-16 注册领域事实运行验收（已实现）

提交`7d7179b`按不可变SHA构建并只更新identity。两次真实Gateway注册分别生成且仅生成一条`UserRegistered`；事件为`COMMITTED`，逻辑Topic固定`roamly.domain-event`，载荷严格只有字符串`userId`，不包含手机号、密码、Token或资料字段。首次事件在Broker接受后才由Outbox确认；第二次在NameServer/Broker停止期间保持未确认并记录失败尝试，恢复后以原eventId确认，未生成替代事件。

共享platform审计消费者对`UserRegistered`执行成功空操作，既未写`event_consumption`也未写`operation_audit_log`，避免把领域注册事实误解释为管理员审计。验收同时完成`f9cfa09 -> 7d7179b -> f9cfa09 -> 7d7179b`定向部署/回滚、只读根和唯一Gateway 18080门禁；两个用户、资料和identity Outbox夹具精确清零。证据见`docs/verification/identity-registration-event.json`。未来真正订阅注册事实的业务消费者、断电、多Broker、TLS和阶段21全量对齐不由本子项声明完成。

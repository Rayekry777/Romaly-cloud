# Platform 审计查询对齐（已实现）

## 当前范围与原业务

本子阶段新增真实Boot4 platform进程，只迁移 `GET /v1/admin/audit-logs`。只读本服务数据库operation_audit_log，按create_time DESC、id DESC排序，先统计再分页，溢出页保持原页码和空items。所有ID以字符串返回；null字段省略，时间使用原本地日期时间格式。ADMIN/MERCHANT/SYSTEM记录均展示，不新增筛选或更改可见范围。

查询阶段之后，身份域受限审计接收已完成，见[AUDIT_INGESTION.md](AUDIT_INGESTION.md)。管理员认证的提交/回滚审计投递已接入，见[identity投递](IDENTITY_AUDIT_DELIVERY.md)。临时经营媒体已在后续子项实现，见[经营媒体对齐](PLATFORM_MEDIA_ALIGNMENT.md)；管理员写治理联动、媒体绑定/清理与实时连接仍未实现。管理员认证审计现由真实identity生产；查询对比仍使用明确fixture，其他业务审计链路尚未完整。

## 跨服务权限与故障

platform使用独立roamly-platform/platform-v1签名密钥，只获identity.admin.verify。identity只持公钥，不向platform提供数据库账号或Redis会话读取权限。原消费者和管理员探针范围保持不变。

单体先验证会话和强制改密，再进行MVC参数校验，最后服务层检查AUDIT_READ。platform入口通过各固定角色共有的DASHBOARD_READ获得权威摘要，MVC校验完成后检查摘要的AUDIT_READ；每次请求重新读取，不缓存授权、不信任外部角色头。该取舍依赖现有四种固定角色都持DASHBOARD_READ，角色模型改变须重新验收。

服务身份失败、identity超时或不可用统一明确503 ADMIN_AUTH_SERVICE_UNAVAILABLE，不误报用户401、不重试或回退到成功。合法身份的401 UNAUTHORIZED、403 PASSWORD_CHANGE_REQUIRED和ADMIN_FORBIDDEN保留；不透传Feign异常中的请求头或Token。

签名携带请求ID和traceparent；格式合法上下文可沿用，无效时新建。完整OpenTelemetry不在本期。Feign与MVC编解码器存在启动依赖，WebMvcConfigurer使用ObjectProvider在请求时取得授权服务，未开启循环依赖。

## 配置、数据和依赖

Boot4.0.8/Cloud2025.1.3/Alibaba2025.1.0.0沿用已核验BOM；JDBC Starter由Boot BOM管理，其余Nacos/OpenFeign/Flyway/Springdoc/Knife4j与identity既有版本相同。无新第三方版本覆盖。独立库账号roamly_platform，Flyway保持V2、禁止自动SQL初始化/clean；不引入Sa-Token或Redis读取到本服务。

`application.yml`保存共享配置和必填PLATFORM_DB_PASSWORD/INTERNAL_PRIVATE_KEY占位符，默认dev；discovery启用内部Nacos，prod关闭文档。IDEA运行PlatformApplication，显式注入数据库连接、独立私钥与identityClient地址或discovery配置；经营媒体仅在显式启用S3配置时加载。

`platform_service_env.py`创建600权限的独立平台凭据，将合并公钥写入新的哈希命名接收配置，不修改旧.env。先部署identity新公钥配置，再部署platform；镜像按Git SHA、仅内部网络、不映射主机端口。首次部署失败仅停止新platform，后续失败恢复上一已验证platform镜像与Compose，数据不降级。

## 本地验收

- 23项原单体真实HTTP基线，完整错误body对比，覆盖默认分页、倒序时间/ID、超大页/ID、空字段、三非平台角色、强制改密优先级、会话注销/停用/角色改变和消费者域隔离。
- 5项platform运行测试0失败0跳过：真实HTTP/MySQL/Flyway、跨库拒绝、真实Feign签名与故障存根、503/超时不重试、OpenAPI完整引用、Knife4j唯一UI、prod文档关闭。存根结果仅验证本服务边界，真实服务间调用须VM补足。
- compile和dependency:tree通过；Python编译、51表归属与服务边界通过。当前实际OpenAPI导出于openapi/platform.json。
- 本地验收后已完成56a77af部署、23项真实链路对比和恢复验收，见下方最终记录。


审计时间对齐修正（开发中）：VM逐字段比对发现TIMESTAMP相差8小时。platform取消单体未使用的forceConnectionTimeZoneToSession，沿用单体连接时区设置，并使用JDBC LocalDateTime读取，避免Timestamp转JVM时间。验收保留原SQL时间逐字段断言，不放宽比较；本地测试按本次fixture排序位置读取，兼容保留的历史验收数据。无DDL/OpenAPI结构或权限变化。

本次修正本地验证：5项platform运行测试全部通过（0失败/错误/跳过），compile、dependency:tree、package和51表/服务边界检查通过，实际OpenAPI重新导出且契约无变化。新源码远程验收待部署，不提前标记完成。

VM时间字段已逐项对齐；完整错误响应比对发现容器英文默认locale导致5项校验提示不同。显式配置spring.web.locale=zh_CN，并保留Accept-Language协商；运行测试强制英文JVM验证默认中文提示，原错误码/字段/校验顺序不变。新修正待远程验收。


### 2026-09-20 阶段10审计查询子项最终验收（已实现）

platform运行`56a77af`，identity运行`1a78442`，gateway保持`7cf6a39`。`GET /v1/admin/audit-logs`已通过真实Gateway → Nacos → platform → 签名Feign → identity链路；23项单体对比包含完整错误响应，时间/排序/分页与SQL事实逐字段一致。5项platform运行测试在英文JVM下零失败零跳过，compile、dependency:tree、package、51表归属和服务边界检查通过；实际部署OpenAPI与本地运行导出完全相等。

部署中发现并修复两项差异：TIMESTAMP读取额外会话时区造成8小时偏差；Linux默认locale造成校验提示语言变化。保留单体连接设置与LocalDateTime读取，默认中文同时保留Accept-Language协商；没有放宽对比、改变业务规则或修改既有DDL。

平台停止/启动后21条既有审计记录保持不变，恢复后23项对比通过；6个测试容器健康，Gateway/identity/platform各有1个健康Nacos实例，仅Gateway发布18080，无固定上游覆盖。21项管理员会话及35项管理员查询回归通过，消费者安全22项已随identity公钥配置部署回归通过。受限最近日志无ERROR及敏感头标记，平台凭据权限0600，不持identity数据库或Redis凭据。

这是platform首个验收通过的版本：失败停止路径、停止/启动恢复已实测；跨版本回滚尚未验证，不能当作已完成。审计接收、业务提交/回滚结果投递、管理员写治理联动、媒体及实时连接未实现，阶段10整体仍开发中。证据：`docs/verification/platform-audit.json`、`platform-deployment.json`、`platform-operations.json`及`docs/openapi/platform-deployed.json`。

## 2026-10-14 RocketMQ 审计消费

后续`988e2cc`已为管理员认证审计接入专用RocketMQ消费组。Broker显式注册`roamly-platform-audit`，账号只拥有domain-event Topic和自身Group的订阅权限；消费者在共享Topic上按Tag过滤，并对目标事件校验producer和完整信封。

platform在自身数据库事务内同时写`event_consumption`和`operation_audit_log`，事务提交后才返回消费成功。真实Gateway登录事件完成端到端写入；同一eventId强制二次投递后，Inbox和审计事实仍各一条。公开审计查询、受限HTTP兼容接收、业务规则、OpenAPI与Flyway均未改变。证据：`docs/verification/platform-rocketmq.json`。

该结果只覆盖identity管理员认证审计。临时经营媒体和受限死信重放已在后续子项实现；媒体绑定/清理、实时连接、其他领域审计、业务Seata编排和完整观测仍未实现，阶段10整体继续开发中。

同日后续版本加入三次有限重试和固定`roamly-dead-letter`发布。独立只写账号获得最小Topic权限；毒消息真实进入死信一次且未生成Inbox成功记录，正常审计与重复投递去重回归通过。人工重放、告警和其他领域消费者仍待开发。

公钥合并后的回归补充：9项管理员内部Nacos/Feign检查、原消费者内部签名调用和双向scope拒绝均通过，探针临时会话凭据已移除。审计查询按独立服务身份运行，未新增公开探针端口。

## 2026-10-14 商户申请审核动作（已实现）

既有`roamly-merchant`调用身份和`platform.audit.merchant`范围继续复用，接收白名单由敏感查看扩展为敏感查看、批准、驳回三种明确动作，三者对象类型均固定为`MERCHANT_APPLICATION`。平台不会接受门店治理、财务、身份域或任意自定义动作，也不会依据外部Bearer放行。

本地真实MySQL/HTTP测试验证三种允许动作各自只追加一条事实，并继续覆盖同键重放、指纹冲突、失败回滚、签名正文绑定、nonce防重放、跨scope拒绝和无关商户动作拒绝。`c51b3c8`在VM使用生产商户服务身份完成7项签名与SQL检查，三种动作各有一条事实和回执；回滚`102eccb`再恢复后509条历史事实、命令回执、实际OpenAPI、23项查询与端口隔离保持，恢复后的同组检查再次通过。本扩展标记已实现。

## 2026-10-15 门店治理审计动作（已实现）

门店停用与恢复继续复用现有商户调用身份和审计范围，只增加`SHOP_SUSPENDED / SHOP`、`SHOP_ACTIVATED / SHOP`两个固定组合。申请与门店动作的对象类型不可互换，identity调用方不能写入任一商户动作，持有scope也不能提交未列入白名单的门店动作。没有新增数据库结构、调用身份或公开接口。

共享内部命令的Validation和实际OpenAPI已增加`SHOP`对象类型。本地真实MySQL/HTTP 14项测试零失败零跳过，覆盖五个允许组合、语义重放、交叉对象拒绝、双向跨域拒绝、事务回滚和生产文档关闭。`1ab903d`定向部署后，8项生产商户身份检查确认五个允许组合各自只有一条事实和回执，Gateway继续拒绝内部路径。

跨版本演练恢复`876ce7a`，旧Validation返回400且旧OpenAPI不含`SHOP`，数据库没有门店审计事实；恢复当前镜像后同一命令首次写入并在重试时返回原回执。随后五组白名单再次通过，platform/Gateway健康、V2结构、数据卷和仅Gateway 18080公开均保持。本前置能力标记“已实现”，证据见`docs/verification/merchant-audit-ingestion.json`与`platform-shop-audit-rollback.json`。

## 2026-10-27 审计同步导出（已实现）

单体通配导出中的`audits`、`audit-logs`和`audit_logs`归platform本地实现。入口先验证资源白名单，再调用既有identity权威管理员会话并要求`AUDIT_READ`，因此未知资源不触发身份调用，合法资源继续失败关闭。查询只读`operation_audit_log`的八个单体字段，读取10001行判断10000行上限，按ID稳定输出；别名下载文件名、XLSX二进制媒体类型、XML转义和公式前缀保护均已固定。

4项Service和1项Controller测试通过；11项依赖真实运行环境的platform测试在本机按条件跳过。无DDL、依赖、跨库SQL或新Gateway路由。提交`5ddfda7`完成9组VM检查：权限和未知资源前置拒绝、三别名权威XLSX、公式防护、identity故障关闭与恢复、真实10001行超限、实际OpenAPI和内部隔离、platform V6与跨库拒绝、夹具清零、旧镜像回退和当前恢复，以及容器只读根和唯一Gateway端口。证据见`docs/verification/platform-audit-export.json`，本子项标记“已实现”；进程强杀、断电和TLS不在本次范围。

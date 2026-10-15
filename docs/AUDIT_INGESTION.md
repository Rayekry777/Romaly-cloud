# 平台审计接收与幂等（已实现）

接收端阶段完成后，管理员认证生产业务已接入，见[identity投递](IDENTITY_AUDIT_DELIVERY.md)。其余业务生产端仍待迁移。独立受限验收进程发送显式fixture，不将它当作identity业务已迁移。

## 与单体的边界

单体AdminAuditServiceImpl/MerchantAuditServiceImpl在afterCompletion后调用REQUIRES_NEW写入：原成功遇回滚变FAILED/“业务事务已回滚”，失败原因保留，reason截断500字符，写入异常不改变业务返回。本接收端只保存已确定结果，不自行猜测事务状态或执行身份域业务，不调用identity造成循环。下一阶段在生产服务实现这些原规则和持久化恢复。

## 内部契约与授权

POST /internal/v1/audit-logs返回200及字符串auditId。需要独立Ed25519服务签名、X-Roamly-Caller、X-Roamly-Request-Id、traceparent和8至128位Idempotency-Key。签名绑定实际JSON字节、目标、方法、路径、幂等键和上下文；30秒时间窗、65秒nonce保留。拒绝任何外部Authorization、TX_XID、查询串、重复安全头；网关两种internal入口均拒绝。已认证请求最大16KiB。

首个scope为platform.audit.identity，仅允许ADMIN/ADMIN_USER与原8项动作：ADMIN_LOGIN、ADMIN_LOGOUT、ADMIN_PASSWORD_CHANGE、ADMIN_USER_CREATE、ADMIN_USER_UPDATE、ADMIN_USER_ACTIVATE、ADMIN_USER_DISABLE、ADMIN_PASSWORD_RESET。当前配置分别授权roamly-audit-verification探针和独立identity-audit-v1生产密钥，均只有platform.audit.identity范围。空公钥配置默认拒绝所有写入。actorId允许原失败登录/注销的null，否则必须正Long字符串，不支持超出Long范围。

服务资格在事务开始前验证。允许提交操作者已登出或账号已停用后的历史审计，不能用“当前用户会话”代替生产服务资格；错误记录本身也需要保存。接收端不会修改用户账号、退款或其他业务数据。

## 自有数据库与幂等

无新增DDL，沿用V2。command_deduplication中(caller,AUDIT_APPEND,key)唯一，指纹来自按DTO固定字段序列规范化的JSON，空白/字段顺序变化不影响重试。请求字段含义改变返回409 AUDIT_IDEMPOTENCY_CONFLICT。首次追加operation_audit_log和回执同一本地事务，失败全部回滚；重复返回原ID，不更新时间、结果或原因。

INTERNAL_REQUEST_NONCE类型仅存短期签名nonce，与AUDIT_APPEND类型隔离。清理和领取分别短事务提交，避免并发清理的范围锁与新插入相互等待；每请求按caller清理超过65秒的最多100项nonce。记录已消费签名不因业务失败而回滚，重试需新签名和原业务幂等键。没有后台任务或Redis依赖；无请求时过期nonce可暂留到下次调用，业务幂等记录不清理。

旧operation_audit_log记录保持原样；不补写历史、覆盖或重建。创建时间为首次接收持久化时间，保留原写入时生成时间的语义。原因截断属于生产端原规则；本接收端校验上限500，拒绝不合法输入。

## 配置、部署及规范取舍

ray.internal.audit-trusted-keys由AUDIT_TRUSTED_KEYS_JSON注入，默认空对象只拒绝写入，原查询继续可用。新receiver-内容哈希.env只保存公钥；独立probe.env持私钥，文件0600，脚本拒绝覆盖已有不同内容。platform不读取identity数据库或Redis。

共享API仅record DTO，jakarta.validation-api沿用Boot BOM，无Entity/Mapper或版本覆盖。调用方统一PlatformAuditClient（Nacos/OpenFeign），无自动重试、不记录请求正文/Token；业务重试由后续生产端调度。实际OpenAPI同时含公开查询和内部追加，生产环境文档关闭。IDEA运行PlatformApplication时注入原数据库/出站私钥；要调试接收需另注入可信公钥配置。

## 验收范围

11项platform运行测试含原公开查询、文档及生产配置，新增6项覆盖规范重试、6并发追加一次、签名/正文/范围/重放、非法ID/500字边界、追加后异常回滚及nonce存储故障关闭写入。故障测试在本地应用使用真实VM自有MySQL与受控注入，不破坏共享服务。

VM脚本verify_audit_ingestion.py检查真实接收/SQL事实；verify_audit_feign.py执行有限Nacos/Feign探针；部署成功前同时运行原23项查询对比和写入门禁。跨版本回滚与完整生产审计投递验收分别记录，不因接收端通过而标记完整链路已实现。

本地验收：11项platform真实HTTP/MySQL运行测试全部执行通过（零失败/错误/跳过），含6项接收端事务/并发/防重放测试；实际OpenAPI重新导出，公开查询与内部命令分别声明权限。compile、dependency:tree、package、Python编译及51表/服务边界检查通过。jakarta.validation-api解析3.1.1，由现有BOM管理。VM提交SHA验收待执行，接收端仍开发中。


### 审计接收子阶段最终验收（已实现）

源码`f01e1f0`已部署。11项platform真实HTTP/MySQL运行测试零失败零错误零跳过；其中6项新增测试覆盖签名/正文/上下文、scope、6并发幂等、内容冲突、500字校验、业务写后故障回滚与nonce存储503。实际OpenAPI已从本地和部署容器分别导出；声明必要签名头、内部ServiceIdentity和400/401/403/409/413/415/500/503，不改变公开查询权限。

VM通过16项签名接收/SQL检查及5项真实Nacos/OpenFeign检查，原23项公开审计查询与单体一致。虚拟机只信任独立验收调用方的身份域scope，生产identity尚未接入。审计请求必须在生产端事务结果确定后调用，本阶段不验证或宣称业务提交/回滚投递完成。

跨版本演练：恢复已验收的`56a77af`并比对运行镜像及实际旧OpenAPI，再恢复`f01e1f0`。57条原审计事实所有字段完整保留，同一命令重新签名后返回原回执；恢复后23项公开查询对比通过。6个容器健康，仍只有Gateway 18080公开；最近受限日志无ERROR/敏感头标记，未降级数据库或删除数据卷。旧版本没有接收接口，后续生产端须在回滚期间保留待投递命令。

证据：`docs/verification/audit-ingestion.json`、`audit-feign.json`、`platform-rollback.json`、`platform-runtime-tests.json`、`platform-audit.json`及`docs/openapi/platform-deployed.json`。生产端审计记录、提交/回滚转换、可靠投递与失败不影响业务、商户/其他领域scope、媒体和实时仍待开发；阶段10整体继续开发中。

## 商户审计范围

为管理端入驻详情新增第二个最小范围 `platform.audit.merchant`。只有 `roamly-merchant` 可用该范围写入动作 `MERCHANT_APPLICATION_SENSITIVE_VIEWED`、对象 `MERCHANT_APPLICATION`；actor 仍必须是正 Long 管理员 ID，result 仍为 `SUCCEEDED|FAILED`。调用方与动作、对象类型是联合白名单，不能仅凭持有任一审计 scope 写入其他领域。

merchant 的 identity、media、audit OpenFeign 各自读取独立签名凭据，配置缺省时才回退原全局属性。部署脚本创建新的不可变商户审计密钥并合并公钥信任，不修改既有密钥文件。platform `d9dfd7e` 已部署；6项 VM 检查验证允许动作、稳定回执、双向跨域拒绝、Gateway 隔离及 platform 自有库单事实/单回执，跨版本回滚恢复后复验通过。商户详情生产调用将在管理端查询子项中验收。

门店治理前置能力已实现：复用同一 `roamly-merchant` 身份和 `platform.audit.merchant` 范围，精确增加 `SHOP_SUSPENDED / SHOP` 与 `SHOP_ACTIVATED / SHOP` 两个组合。共享命令只扩展 `objectType=SHOP` 的校验和OpenAPI枚举，最终授权仍由调用方、动作、对象类型联合白名单决定；申请动作搭配`SHOP`、门店动作搭配`MERCHANT_APPLICATION`以及任意其他动作都返回403。本地真实MySQL/HTTP 14项测试通过；`1ab903d`部署后8项生产身份/SQL检查通过。回滚`876ce7a`时旧Validation和OpenAPI均拒绝`SHOP`且未写事实，恢复当前镜像后同键重放只产生一条事实和回执，健康、V2和仅Gateway 18080公开保持。

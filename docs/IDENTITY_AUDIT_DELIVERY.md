# identity管理员认证审计投递（开发中）

## 已有业务规则与本期范围

仅接入AdminAuthServiceImpl中原单体的登录、注销和改密审计位置。登录失败先更新原失败计数，再记录失败；未找到账号用规范化用户名SHA256前32位代替用户名，已找到用账号ID，第6次及后续锁定窗口请求使用空actorId与摘要。登录成功、退出成功记录原动作；改密在业务校验前注册审计，校验或事务失败转FAILED/“业务事务已回滚”。原API、Token、权限、错误码、失败窗口、密码版本及强制改密规则保持不变。

IdentityAdminAuditService复制原afterCompletion规则：已提交保留原结果；其他事务完成状态把结果转FAILED，原SUCCEEDED时覆盖回滚原因，原FAILED保留原因；原因按Java原规则截断500字符。无事务立即调用独立writer。尚未迁移的管理员写治理、商户业务和实时断连不算本期完成。

## 持久化与传输

IdentityAuditWriter通过REQUIRES_NEW在identity.event_outbox保存AdminAuditRecorded。eventId为稳定技术UUID，也作为平台Idempotency-Key；AUDIT_COMMAND聚合技术ID是同一事件ID，version=0，属于不可变追加事实，不参与业务投影覆盖。occurredAt记录本次持久化时刻，producer=roamly-identity，topic沿用roamly.domain-event。payload为原审计字段，不包含Token、密码、原用户名；原单体traceId为空时保持为空，投递追踪使用独立信封traceId。

当前尚无RocketMQ发布器。HTTP适配器仅领取本producer+eventType的COMMITTED/PENDING或过期SENT，短事务领取30秒租约，释放事务后经Nacos/OpenFeign调用platform，再用当前租约条件确认。成功回执才CONFIRMED，超时/5xx/404/429延后5秒重试；其他4xx保留1小时并记录需人工检查（不是已接入死信队列）。再次投递保留事件ID和payload、重新签名，平台去重返回原auditId。不存在双通道同时发布；后续Broker接入必须先完成按eventType的传输交接，禁止通用publisher同时领取这些事件。

每轮最多20条，临时@Scheduled每秒唤醒。ray.audit.delivery-enabled只控制投递调度，不关闭审计保存；测试在进程环境禁用调度以隔离故障注入。该临时调度须在阶段20迁到XXL-JOB/消息唤醒，不能作为最终消息栈已完成的证据。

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

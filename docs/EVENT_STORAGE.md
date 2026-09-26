# 事件与命令持久化子项

阶段6开发中。`roamly-api` 只存放不可变事件信封；`roamly-infrastructure` 提供每个服务本地使用的Jdbc组件和 RocketMQ 传输适配器，不含业务Entity或跨服务Mapper。

## 已实现并在真实InnoDB验证

- Outbox必须加入相同DataSource的业务事务；业务回滚时事件一并消失。全局XID非空时初始结果为UNKNOWN，不能领取发送。
- 只有可信事务适配器提供明确提交或回滚证据才解除UNKNOWN；UNKNOWN、超时、查无记录都不能当成功。回滚事件变CANCELLED。
- 发布领取使用短事务行锁与SKIP LOCKED。领取后为SENT，Broker调用应在事务外；确认后为CONFIRMED。发送后进程崩溃允许同eventId再次投递。
- 发布租约包含随机令牌和到期时间。过期持有者无法确认或延后新租约；重试保留eventId。CONFIRMED仅表示Broker已接受，不表示消费者已处理。
- Inbox自主管理本地事务，拒绝加入外层事务，保证方法成功返回后才能ACK。去重记录和消费副作用一起提交或回滚。
- 命令按调用方、类型、幂等键保存请求指纹和结果。并发同键返回同结果，不同指纹抛明确冲突，由领域层映射原业务错误码。
- 真实并发测试发现“重复INSERT取得共享锁后升级FOR UPDATE”会死锁，改用无副作用upsert直接取得排他锁；6个并发命令只执行一次。

## 已执行的验证

9个独立服务库已执行V2，各增undo_log、event_outbox、event_consumption、command_deduplication，共36张技术表；原51张业务表字段与索引保持一致。5项真实MySQL测试覆盖本地回滚、UNKNOWN保持、明确回滚、租约过期、消费回滚、6路重复消费、6路同键命令与指纹冲突。

## 尚未接通

Seata全局结果适配器、RocketMQ Broker生产消费、死信重放、各业务投影版本条件、Feign服务身份及链路追踪仍未实现。当前已加入 `RocketMqEventTransport`（5.3.1）和 `OutboxDispatcher`：使用事件ID作为消息Key，发送成功才确认，异常沿用同租约重试；4项协议与派发单元测试通过，但没有启动后台发布器，不宣称业务链路已接通。

业务服务必须只使用自身的DataSource。`append`的globalXid由可靠事务适配器提供，不能由外部请求直接指定。调用方身份必须先经过内部身份验证，不能从外部任意请求头直接填入命令去重键。


2026-09-26：Broker内网部署及隔离测试Topic的真实发送、查询、重建后持久化已通过。既有HTTP审计发布器保持运行；没有领取历史通用Outbox。真实客户端拒绝逻辑Topic中的句点，传输适配器仍需按ROCKETMQ_ALIGNMENT.md实现固定物理名称映射后才能接业务。此次不是Outbox→Broker→Inbox全链路验收；ACL、重复/乱序、延迟和死信验证尚未完成。


2026-09-26 ACL与适配器子项：RocketMqEventTransport已使用五个逻辑Topic的固定物理白名单，6项单元测试和真实ACL探针通过。真实探针只发布/消费InfrastructureVerification事件，不领取历史业务Outbox；业务生产端、Inbox去重、投影版本、延迟/死信仍未接通。


identity生产发布开发中：RocketMqEventTransport已接入IdentityAuditPublisher条件分支，仍保留原eventId、逻辑Topic和租约确认语义。未启用配置时继续HTTP；启用后不同时领取双通道。真实Broker账号和业务审计行为待VM验证。

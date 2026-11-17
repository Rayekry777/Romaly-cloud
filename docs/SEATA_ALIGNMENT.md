# Seata 对齐记录

2026-11-16 Prometheus exporter子项已实现并被采集器真实纳管：协调器使用官方`seata.metrics`配置启用compact注册器、Prometheus exporter与内部9898端口，不映射宿主机。双资源AT探针完成提交、显式回滚、超时回滚和技术行清理后实际读到`seata_transaction`，并把探针SHA写入远程及本地部署证据。Prometheus独立采集作业为`UP`，PromQL返回事务序列，运行镜像、证据、只读根与端口隔离门禁通过。

## 固定版本与边界

- Spring Cloud Alibaba `2025.1.0.0` 实际解析 `org.apache.seata:seata-spring-boot-starter:2.5.0`，服务端固定为 Apache Seata `2.5.0`，不单独覆盖客户端版本。
- 协调器仅加入 Compose 内部网络，不映射主机端口；Nacos 使用 `roamly-dev` 命名空间、`SEATA_GROUP` 组和现有受限客户端账号。
- 协调器状态写入独立 `roamly_seata` 系统库和独立数据库账号。业务服务不能读取该库，协调器账号不能访问业务库。
- `roamly_seata` 的五张表以官方 `v2.5.0/script/server/db/mysql.sql` 为基线并固定 SHA-256；另以独立、固定校验值的兼容迁移把 `lock_table.pk` 扩为 ASCII 512、`row_key` 扩为 ASCII 1024，以承载业务表复合主键生成的 AT 锁键。迁移只允许在协调器活动表为空时执行。各业务库的 `undo_log` 继续由本项目 Flyway V2 管理。
- 容器使用官方镜像固定摘要构建非 root 运行镜像，只读根文件系统、受限内存、独立日志卷，不在镜像或仓库保存密码。

## 事务规则

1. Seata 仅包围多个服务的短数据库操作；RocketMQ、对象存储、第三方渠道、导出和实时推送不进入全局事务。
2. 全局提交、回滚或未知状态必须有协调器查询证据。超时、`UNKNOWN` 和 `NOT_FOUND` 均不能作为提交依据。
3. Outbox 含 XID 时先保持 `global_outcome=UNKNOWN`。事务适配器获得持久、明确结果后，才可写入结果证据并开放发布或取消事件。
4. AT 模式不提供跨服务全局读隔离；库存、金额、状态和幂等仍依赖条件更新、行锁、唯一约束和既定锁顺序。
5. 业务服务只修改自身数据库；全局事务不能成为跨库 SQL、共享 Mapper 或反向调用编排入口的理由。

## 分阶段验收

协调器部署子项：**已实现**。双资源AT探针：**已实现**。结果查询与Outbox严格协调基础组件：**已实现**。阶段6业务全局事务能力：**开发中**。

单节点测试协调器已验证版本、Java21、独立系统库、双向数据库隔离、Nacos注册、无公开端口、非root、只读根文件系统和重启恢复。有限事务探针使用两个专用验证库和各自`undo_log`，真实通过双资源成功提交、第二资源SQL失败后的全局回滚、完成状态查询及最终清理。通用结果协调器已接入状态来源、2.5.0全部21种状态名的严格映射和查询失败保持策略；同一映射由VM探针真实查询复验，真实InnoDB测试也验证了证据持久化、释放、取消和失败保持。

## 已验证的结果时序

- 提交API同步返回`Committed`时，两库均已提交；随后的独立查询先返回`AsyncCommitting`，阶段二清理完成后返回`Finished`。
- 回滚API同步返回`Rollbacked`时，两库事实已恢复且`undo_log`已删除；独立查询仍可能持续返回`Rollbacking`，本次协调器活动行约60秒后才清零。
- `Finished`不包含提交或回滚方向，`UnKnown`和查无记录也不是提交证据。Outbox适配器只能接受明确`Committed`或`Rollbacked/TimeoutRollbacked`，其他状态保持`UNKNOWN`并重试或转人工处理。
- VM证据位于`docs/verification/seata-transactions.json`。探针不持业务库账号、不开放HTTP入口，测试事实保留在两个专用验证库。

## trade正式下单业务接入（开发中）

trade与product已引入Alibaba BOM管理的Seata starter 2.5.0，并默认以`SEATA_ENABLED=false`保持非部署环境可启动。正式下单方法同时声明本地事务和10秒全局事务；trade通过显式、签名绑定的`TX_XID`调用product版本化库存预占，随后在trade分支写订单和带XID的Outbox。只有全局切面正常返回后才把对应Outbox解析为明确提交，解析失败保留未知状态供恢复，不以查无事务或超时推断提交。

本地编译、27项trade测试、105项product测试和依赖树已通过。首次VM接入暴露官方协调库 `lock_table.pk(36)` 无法容纳 `command_deduplication` 复合主键；兼容迁移已加入部署与运行检查，真实业务库提交、SQL故障回滚、超时、Feign XID运行顺序、Outbox结果及跨版本回滚仍待迁移部署后复验。完成前不把该业务接入标记为“已实现”。
## 全局结果策略

通用基础组件仅接受带持久证据的`COMMITTED`、`ROLLBACKED`和`TIMEOUT_ROLLBACKED`。前者释放同一XID下所有Outbox，后两者取消这些Outbox；重复或冲突结果不能覆盖既有解析。其他Seata状态一律保持`UNKNOWN`，包括`FINISHED`、`NOT_FOUND`和查询异常。

严格解析器及5项测试已实现。新增`SeataOutboxOutcomeCoordinator`在业务事务外调用服务本地状态来源，并只为`Committed`、`Rollbacked`、`TimeoutRollbacked`生成带查询时间的持久证据；查询异常只返回脱敏异常类型并保持Outbox不变。另5项测试覆盖真实状态名映射、提交/回滚、多事件、未知版本和查询失败。VM探针已复用同一映射，真实MySQL联调确认提交事件可领取、超时回滚事件被取消、查询失败行仍为`UNKNOWN`。事务完成钩子、周期恢复任务和业务编排仍未接入。

单节点虚拟机验证只证明兼容性和恢复语义，不代表生产高可用、容量、网络分区或多协调器故障切换完成。

## 双资源超时恢复（已实现）

探针第三场景使用1秒全局超时，在两个专用资源各把300更新为301后不主动完成事务，等待TC驱动AT回滚。`274f06e` SHA镜像VM验收中，两库均恢复300，两个`undo_log`清空，查询从`Begin`进入清理后的`Finished`，协调器活动记录最终清零。证据见`docs/verification/seata-transactions.json`；该场景仍不等同于进程强杀或网络分区恢复。

## UNKNOWN 批量恢复基础组件（已实现）

基础组件按最小年龄、最大100个不同XID扫描本服务Outbox，再逐个调用严格结果协调器。扫描不加跨实例租约；两个实例可查询同一XID，但只有首个明确结果能从`UNKNOWN`更新，后来者只能得到已解析结果。真实platform InnoDB的28项基础设施测试零跳过，覆盖同XID多事件、提交、回滚、进行中和重复解析；证据见`event-storage.json`。组件不包含定时线程，后续由服务任务或XXL-JOB触发并根据`held`数量告警。

## trade确认核销与finance账本接入（已实现子项）

trade是确认核销唯一编排方，以10秒全局事务锁定并递减自身用户券、保存核销快照和Outbox，再调用finance追加本次收入与服务费两条账本。finance命令强制要求活动且纳入签名的XID；Redis预览删除、文件、消息发布和展示查询均不进入全局事务。

VM通过临时数据库触发器在finance分支成功后强制trade末端本地分支失败，确认trade券/核销/Outbox、finance账本/命令回执全部回滚，Seata恢复完成后原预览与幂等键可成功重试。finance停机时同样失败关闭且不消耗预览，恢复后只提交一次。证据见`docs/verification/trade-redemption-confirmation.json`。本子项不证明撤销、退款/结算竞态、多实例竞争、进程强杀、断电、网络分区或生产高可用。

## trade撤销核销与finance反向账本接入（已实现子项）

trade是撤销唯一编排方，在10秒全局事务中锁核销与券，调用finance锁定原账本并追加等额反向分录，再条件恢复券次数、推进核销为`REVERSED`并写Outbox。公开重放与finance确定性命令键共同阻止重复恢复和重复记账；退款、结算、权限或权威依赖异常均失败关闭。单体同步采用核销行锁和用户券行锁，退款申请按券ID固定顺序锁同一用户券，避免退款与撤销交错造成双重冲回。

本地聚合测试已通过。VM以临时trade末端触发器验证finance已追加反向账本后trade失败时，两库业务事实和命令回执全部由Seata回滚；移除触发器后同一请求可恢复成功。finance停机时trade保持原核销与券状态，恢复后只提交一次；正常提交、注入回滚和跨版本恢复后，两库`undo_log`及协调器全局/分支/锁记录最终均清零。证据见`docs/verification/trade-redemption-reversal.json`。本子项不证明退款/结算实现后的真实并发竞态、多实例竞争、进程强杀、断电、网络分区或生产高可用。

## finance消费者退款申请接入（已实现子项）

finance是退款唯一编排方：identity会话校验位于全局事务外，短事务内先调用trade按订单优先、券ID升序锁定并推进退款券，再写finance退款主从事实、执行尝试与带XID的Outbox。trade内部命令强制要求当前XID并把XID、正文和公开幂等键纳入服务签名；任一权威校验或本地写入失败均不能降级成功。全局事务成功返回后才允许finance解析该XID下Outbox为已提交。

本地测试覆盖无XID失败关闭、回执篡改拒绝、同键异请求冲突和原有支付/核销事务回归。VM已验证真实协调器提交、末端finance写入故障触发双库回滚并用原键恢复、identity/trade依赖停机失败闭合、trade/finance `undo_log`和协调器活动表最终清零，以及上一四服务版本回退与当前恢复；证据见`docs/verification/finance-refund-request.json`。退款申请事务子项标记“已实现”。渠道调用明确不进入此事务，超时租约、Worker强杀和结果回写待后续切片实现。

## finance退款结果事务接入（已实现子项）

退款渠道调用始终位于数据库及Seata事务外。finance只在取得短租约、渠道返回后开启10秒全局事务，再次锁定执行尝试并校验租约持有者与有效期；随后调用trade推进券及订单售后终态，并在finance同一分支更新退款、逐券、支付聚合、不可变资金冲回账本和结果Outbox。任何trade回执不一致、租约过期或本地分支失败均不能降级成功。

VM以临时finance账本触发器在trade结果分支成功后强制finance末端失败，确认trade券/订单与finance退款、账本整体回滚，释放过期租约后原渠道幂等键可恢复成功。正常成功、人工处理、Broker中断与重复事件场景同样保持单一合法结果；证据见`docs/verification/finance-refund-execution.json`。该子项标记“已实现”；真实进程强杀、断电、多实例竞争、网络分区和生产高可用仍未验证。

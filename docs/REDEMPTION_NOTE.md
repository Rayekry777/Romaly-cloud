# 商户核销备注更新

2026-11-05状态：已实现。`PUT /v1/merchant/redemptions/{id}/note`保持operationId `updateMerchantRedemptionNote`；源码、本地57项回归、实际VM接口/OpenAPI、独立消息身份、审计消费、finance/Broker/platform故障恢复及trade/platform跨版本回退均已通过。最终运行证据为`docs/verification/redemption-note.json`，部署提交为`2256b1f54a200f6bbf09d45593b2a769b1429dae`。

## 接口与权限

请求沿用单体`RedemptionNoteUpdateDTO`：`{"note":" 商家备注 "}`。原始字符串最多500字符，长度先于trim校验；null、缺失字段、空串或完全空白字符串均清空为null，其他值使用Java原`trim()`，不扩大为Unicode strip。原始空白字符串超过500字符也拒绝400。空请求体、JSON null、非法JSON及非正Long ID均400。

本次PUT专用经营拦截器先于ID和正文绑定调用merchant权威资格；Service仍取得相同请求的当前权威回执。消费者、管理员Token不能进入商户登录域，未激活、停用、门店状态和会话注销保持原商户门禁。租户、店长、核销员均可更新本店核销备注，不额外要求`ORDER_READ`。缺失与跨店核销始终404 `REDEMPTION_NOT_FOUND`，且不得调用finance或记录成功审计。没有新增公开幂等键要求。

任何原核销状态均可更新备注，包括已撤销、已结算和已退款；本操作不作可撤销或可退款资格判断。成功返回原有31字段`VoucherRedemptionVO`，只有`merchantNote`使用本次规范化结果；历史名称、金额、真实useCount、订单来源及最新退款展示规则继续由既有详情组装服务提供。

## 事务与失败语义

单体`VoucherRedemptionServiceImpl.updateNote`在`@Transactional`内更新备注、登记审计并执行`toVO`。详情组装失败会回滚备注；单体商户审计在`afterCompletion`独立写入`FAILED/业务事务已回滚`，不会把该请求记录为成功。微服务不能先提交备注后调用finance并返回503，否则会出现“更新已提交但客户端收到失败”的已知差异。

微服务处理顺序：

1. 校验商户经营身份及本店核销存在性，规范化备注。
2. 在数据库写事务外，使用核销历史副本和本次备注完成现有31字段组装，读取当前券、订单和finance最小权威上下文。finance异常仍返回503 `FINANCE_AUTHORITY_UNAVAILABLE`，原备注保持不变。
3. 短本地事务按`id + shop_id`锁核销行，只更新`merchant_note`并追加成功审计Outbox。事务不访问远端、不发送RocketMQ、不进入Seata全局事务。Outbox保存失败会回滚备注。
4. 返回已经组装完成的VO，不在提交后执行新的远程查询。组装或短事务失败时，用独立短事务保存失败审计Outbox；审计保存异常只记录ID和异常类型，并保留原业务异常，沿用单体best-effort失败审计语义。

备注更新不使用完整Entity覆盖更新，避免把并发撤销已推进的状态、时间和金额快照写回旧值。同一备注重复提交仍可成功，每次保留独立操作审计；不存在本接口原本未要求的请求幂等去重。

预读详情是本次请求的展示快照，和各服务同时变化的资金、券状态之间不承诺全局一致快照；这与既有核销详情的边界一致。本操作只修改备注，不把这些展示状态用于执行资金、库存或履约命令。

## 审计事实与消息

trade复用V2已有`event_outbox`，不新增表、列、索引、Flyway或跨库授权。成功审计与备注在同一trade事务提交，失败审计独立提交；platform仍独占`operation_audit_log`。固定事实为：

| 字段 | 值 |
|---|---|
| eventType | `OperationAuditRecorded` |
| producerService | `roamly-trade` |
| aggregateType / aggregateId | `VoucherRedemption` / 核销字符串ID |
| actorType / actorId | `MERCHANT` / 当前真实操作商户账号ID |
| action / objectType | `REDEMPTION_NOTE_UPDATED` / `VOUCHER_REDEMPTION` |
| result | 成功`SUCCEEDED`，失败`FAILED` |
| reason | `备注已更新`、`备注已清空`或`业务事务已回滚` |
| Topic | 逻辑`roamly.domain-event`，物理`roamly-domain-event` |

不把备注正文、Token、密码或密钥放入日志及审计payload。审计不参与业务状态投影，aggregateVersion为0；消费去重使用原eventId，不以版本0覆盖核销业务事实。失败重试保持原eventId和载荷。

`TradeAuditPublisher`只领取`roamly-trade + OperationAuditRecorded`，并再次校验生产者、事件类型和领域Topic。它使用显式`tradeAuditProducer` Bean，不能复用订单延迟生产者或领取订单延迟Outbox。仅Broker接受后确认本地事件；发送失败保留并延后5秒，过期租约不能确认，Broker接收但确认失败可由相同eventId再次投递。

`TradeAuditDeliveryService`每轮最多20条。`TradeAuditDeliveryJob`在启用独立RocketMQ传输且XXL-JOB启用时注册`tradeAuditDelivery`，任意事件保留报告调度失败。没有增加本地轮询线程。VM已将该任务注册为五秒CRON `0/5 * * * * ? *`、首节点路由和串行执行，groupId为6、jobId为19；成功、Broker失败和恢复日志分别为102263、102309、102349。

## 独立配置与部署

公共配置仅新增`ray.trade-audit.*`：

| 配置 | 环境变量 | 默认与用途 |
|---|---|---|
| `ray.trade-audit.transport` | `RAY_TRADE_AUDIT_TRANSPORT` | 默认`disabled`，显式`rocketmq`创建发布器 |
| `ray.trade-audit.access-key` | `RAY_TRADE_AUDIT_ACCESS_KEY` | 启用时必填，独立发送账号 |
| `ray.trade-audit.secret-key` | `RAY_TRADE_AUDIT_SECRET_KEY` | 启用时必填，不复用延迟订单账号 |

NameServer地址复用已有`ray.rocketmq.namesrv-addr`；生产者group和instanceName固定`roamly-trade-audit`。VM使用独立只写`roamly-domain-event`的最小ACL账号，通过私有只读环境文件注入，没有覆盖旧真实环境文件或开放中间件主机端口；该身份的跨Topic、消费和管理拒绝另见`docs/verification/rocketmq-acl.json`。

platform已将`OperationAuditRecorded/roamly-trade`和精确动作/对象/操作者白名单接入既有消费与审计追加链路。VM真实事件已从trade Outbox经Broker进入platform Inbox和`operation_audit_log`；相同eventId强制重投后仍保持一条Inbox和一条审计事实。传输默认disabled时Outbox继续保持待投递，不丢弃审计事实。

## 本地与远程验收

本地已执行`mvn --no-transfer-progress -pl roamly-trade -am '-Dtest=RedemptionNote*Test,TradeAudit*Test,MerchantOrderWebConfigurationTest,RedemptionQueryControllerTest,RedemptionDetailQueryServiceTest,RedemptionListQueryServiceTest' '-Dsurefire.failIfNoSpecifiedTests=false' test`，57项零失败、零跳过，相关模块编译通过。

覆盖真实MVC的ID/JSON/500字符校验、经营门禁优先级、Service本店404/规范化/当前资金故障零备注写、状态快照返回、单列参数SQL、Spring事务代理提交/回滚/独立失败审计、事件载荷、发布后确认/租约/失败重试/Topic隔离、20条批次与XXL-JOB条件/失败回执，并回归既有核销列表/详情。随机端口实际`/v3/api-docs`验证PUT、operationId、安全、响应、500字符Schema和31字段详情，`/doc.html`200及两个Swagger UI路径404均通过。测试中的事务连接使用mock JDBC，不能代替真实MySQL回滚证明；`git diff --check`及新增文件空白扫描通过。

VM以提交`2256b1f`构建trade镜像`sha256:b67ea74ddd55723ff77515282ccfc5f78f248175b46a6e5a3d9415950fda11f4`和platform镜像`sha256:ed27048a0009ec171fd32c19c4e5d9e47b0358ea5d3f0ea2ed046374905f3765`，完成14组门禁：商户认证、500字符限制和跨店404；备注trim、清空及31字段返回；参数化窄更新不覆盖其他业务列；finance停机返回503且核销整行零写，同时形成一条脱敏FAILED事实；成功事件形成一条Inbox和一条审计事实；相同eventId重投去重；Broker中断保留已提交备注及原事件，恢复后确认；platform停机不回滚备注，恢复后消费一次；实际OpenAPI、Knife4j单一UI和Gateway内部路径隔离；trade/platform账号跨库读取均以1142拒绝。trade保持V5、platform保持V6。

运行期间共验证5个审计事件；全部夹具清零。上一trade/platform镜像恢复后新PUT不存在，当前镜像恢复后接口重新出现；最终23组件健康，应用只读根，只有Gateway发布18080，无关应用容器保持，受限日志未发现凭据。证据中的`credentialsExposed=false`只代表本次探针、受限日志和交付证据未暴露凭据，不替代密钥轮换制度。

本子项未验证真实进程强杀、断电、多实例调度竞争、TLS、审计Outbox插入故障以及备注更新与撤销的真实并发竞态；其中Outbox同事务回滚和窄列SQL已有本地Spring事务/持久化测试，但不冒充上述VM故障注入。全量运行单体对照继续属于阶段21。

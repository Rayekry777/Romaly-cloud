# 可靠消息与发现投影

## 问题与约束

数据库与Broker不能用一次本地事务同时提交，至少一次投递会重复；发现页又需联合门店、商品和销量。Outbox、Inbox及可重建投影将事实提交、Broker确认和展示刷新分开。

统一信封包含eventId、eventType、aggregateType、aggregateId、aggregateVersion、occurredAt、traceId、producerService和payload，仅传必要快照，不传Entity。

## 发布与消费

```mermaid
sequenceDiagram
  participant B as 业务事务
  participant O as Outbox
  participant R as RocketMQ
  participant I as Inbox和消费效果
  B->>O: 同事务保存业务与事件
  Note over O: 全局结果明确COMMITTED才可发布
  O->>R: 原eventId
  R-->>O: SEND_OK
  O->>O: Broker已确认
  R->>I: 至少一次投递
  I->>I: 本地事务去重与更新
  I-->>R: 提交后ACK
```

实际投递状态PENDING/SENT/CONFIRMED/CANCELLED，全局结果COMMITTED/UNKNOWN/ROLLED_BACK。发送后崩溃允许重发，CONFIRMED只证明Broker接受。Inbox和效果必须同事务，否则先保存去重、后执行失败会吞消息。

Outbox是可靠记录机制，不等于每个领域都走MQ：例如support当前使用HTTP Outbox向platform幂等审计入口投递，identity保留HTTP兼容路径、测试部署启用RocketMQ。启用哪个transport以各服务配置和实际发布为准；HTTP接收方用自己的命令去重事务维护审计幂等。

## Seata未知结果

只有TC明确终态或受限明确提交回调才能解除UNKNOWN。TC清理后的Finished、NOT_FOUND和超时不能证明成功。

trade在业务分支内保存product_global_commit_delivery，回滚随分支删除，提交后才对Worker可见；同步通知product失败后用原XID由XXL任务恢复。数据库租约/token防并发提交，避免仅靠进程回调丢失明确提交证据。

## Topic、ACL与重放

物理Topic使用连字符，RocketMQ 5.3.1不接受逻辑名称中的句点：

| 逻辑名称 | 物理Topic |
|---|---|
| roamly.domain-event | roamly-domain-event |
| roamly.order-delay | roamly-order-delay |
| roamly.refund-execution | roamly-refund-execution |
| roamly.realtime-event | roamly-realtime-event |
| roamly.dead-letter | roamly-dead-letter |

生产、消费、消费组与管理身份分离。达到限定重试后保留原body、eventId及路由到死信，重放校验来源、Topic、Tag、消费者和聚合白名单。不能生成新业务事件替代失败事件，也不能把仍然非法的载荷强行重放。

重试次数以各消费者实现为准，Discovery当前为5次；业务消费者不使用管理账号。

## 发现投影与全量校准

merchant发布完整门店快照，product发布商品、库存与销量快照；Discovery只写本库投影和Inbox。各聚合独立比较版本，同版本再比较发生时间，失效/删除事实阻止乱序复活。

查询先对全部候选执行城市、分类、类型、关键词、定位过滤及评分排序，再分页；商品销量汇总与代表券按原规则选取。无关键词使用CASE排序，避免MySQL将整数常量解析成列位置。

Bootstrap按分页保存runId、cursor及RUNNING/COMPLETE，来源中断保留游标、失败关闭，完整一轮后才清理缺源旧投影。版本和时间栅栏保护并发新事件及本轮开始后新增的投影。

## 恢复与取舍

Broker故障保留原eventId补发；消费异常回滚Inbox和效果。Bootstrap不能用不完整来源清空投影；死信先定位原因再受限重放。

投影仅供展示，不能决定库存、金额、权限、券、退款、核销或结算。P95测量属于测试数据集，不能当作生产SLA。[验证入口](../README.md#验证数据)保留原始证据。

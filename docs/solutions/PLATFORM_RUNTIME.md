# 媒体、实时通信与运行观测

## 问题与约束

文件调用、实时连接与任务执行跨越数据库事务边界。对象成功但元数据失败会产生孤儿，消息竞争消费无法广播全部实例，双调度源会重复执行。

platform独占媒体元数据、对象访问和连接；业务服务拥有业务资源和媒体ID关系。support独占客服附件元数据，platform仅执行受限对象字节操作。

## 私有媒体与补偿

SeaweedFS提供私有S3兼容存储，platform使用AWS SDK。读取经过业务归属、状态和权限校验，不把内部对象地址当匿名链接。

点评、动态、商品和头像通过各自恢复状态保存operationId、前后集合或阶段，支持准备、提交和回滚。上传/复制/删除位于数据库与Seata事务外；迟到取消不能复活已经回滚的绑定。

```mermaid
sequenceDiagram
  participant B as 业务服务
  participant P as platform
  participant S as 私有S3
  B->>P: 准备目标媒体（operationId）
  P->>P: 校验归属与保存恢复状态
  B->>B: 提交业务与媒体关系
  alt 业务成功
    B->>P: 幂等确认
    P->>S: 清理被替换旧对象
  else 业务失败
    B->>P: 幂等回滚
    P->>P: 恢复原集合
  end
```

identity持久化头像变更意图及租约，platform保留绑定历史与取消墓碑。临时清理按过期索引有限扫描，标记后删除对象；删除失败保留重试标记。客服临时附件24小时，由数据库时间生成期限，下载仍按工单和消息可见性授权。

## 实时连接与跨实例扇出

管理员SSE票据30秒、一次性GETDEL消费，连接时仍查询identity权限；商户WebSocket由merchant权威会话绑定门店。连接只在进程内，不是业务事实。

MQ消息由Inbox去重后，经独立HMAC签名Redis频道扇出；各实例抑制重复eventId并按角色/门店过滤。Pub/Sub跨Redis DB可见，HMAC防止仅持有Redis密码的其他组件伪造通知。

实时消息仅提示回查权威接口，断线重连重新认证并读取当前数据；Pub/Sub不持久，漏通知不能等于业务丢失。管理员注销、禁用、改密通过失效事件清理连接。

## 调度与恢复

XXL-JOB统一唤醒业务任务，当前20个处理器覆盖Outbox、媒体、关单、退款、结算、SLA及投影。存在本地兼容@Scheduled的任务只在XXL关闭时加载，SSE心跳是不写业务数据的例外。

批次串行有界，失败在调度中心可见；重复靠业务条件、幂等键与租约收敛。手动触发通过认证管理端且固定原执行器地址，不允许任意地址覆盖。

## 指标、日志与Trace

Boot OpenTelemetry传播W3C上下文，Gateway/Feign/Outbox/MQ/XXL形成父子链路，不额外挂第二套Agent。恢复任务使用已保存上下文。

Prometheus抓取应用、Seata和Alertmanager；Grafana统一查询Prometheus/Loki/Tempo。Alloy限定Docker来源、写Loki前脱敏，用低基数标签，不能把eventId或用户ID当标签。

消息/任务面板的日志失败信号不是Broker精确队列深度。内网告警路由已配置，外部接收器需单独设置。诊断先按请求ID/traceId定位，再读取有限时间窗日志，不导出env。

## 取舍与使用

已有单机持久化、恢复和限定双实例实时验证，不代表生产HA。对象异常检查S3与绑定状态，连接异常检查权威会话和签名，任务异常检查调度互斥、执行器及租约。命令见[运维手册](../OPERATIONS_RUNBOOK.md)。

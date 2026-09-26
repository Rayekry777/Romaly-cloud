# RocketMQ 基础测试部署（已实现；业务接入开发中）

本子阶段仅验证官方5.3.1 NameServer/Broker的启动、内部路由、发送查询与重建后持久化。既有identity HTTP审计投递保持运行；不启动通用Outbox发布器，不领取历史业务事件。无业务HTTP/OpenAPI或Flyway变化。

使用与现有5.3.1客户端相同版本的Apache官方发布ZIP，核验官方SHA512后提取到忽略的.runtime目录，以已有固定摘要的Microsoft Java21镜像构建并按Git SHA标记。镜像加速站停滞及官方Registry EOF后采用此方式，不修改Docker配置。broker为单机测试实例，SYNC_FLUSH仅提供本机刷盘确认，不代表多副本高可用。各服务只连接Compose内网，不发布端口；当前内网测试未配置Broker ACL，正式业务生产消费接入前必须补齐客户端认证和Topic授权。

官方依据：
- https://archive.apache.org/dist/rocketmq/5.3.1/rocketmq-all-5.3.1-bin-release.zip.sha512
- https://github.com/apache/rocketmq/tree/rocketmq-all-5.3.1/distribution
- https://github.com/apache/rocketmq/blob/rocketmq-all-5.3.1/tools/src/main/java/org/apache/rocketmq/tools/command/message/SendMessageCommand.java
- https://github.com/apache/rocketmq/blob/rocketmq-all-5.3.1/tools/src/main/java/org/apache/rocketmq/tools/command/message/QueryMsgByKeySubCommand.java

测试环境限制：NameServer容器384MiB/Broker容器1GiB；显式Java堆及直接内存上限，避免官方默认8GiB堆。独立rocketmq-store与日志卷；禁止删除数据卷或覆盖core/.env。自动建Topic和订阅组关闭；部署只创建独立roamly-verification Topic。五个计划中的业务Topic待权限与消费者语义就绪后分别创建，延迟/重试/死信尚未验收。

健康检查只探测本地监听；发布验收另查实际集群注册、Topic路由、SEND_OK、消息查询和容器重建后的旧消息。首次部署没有前一已验证MQ版本，失败停止新增两容器并保留卷；后续失败定向恢复旧MQ镜像及配置，不操作应用容器。

首次实测发现端口就绪早于异步注册，部署和重建验收增加最多60秒的真实集群注册等待。首次失败停止时默认10秒宽限不足，Broker退出137但OOMKilled=false；两容器改为90秒正常退出宽限，后续恢复仍需实际消息验证。

实际客户端拒绝Topic中的句点（允许字符为`[%|a-zA-Z0-9_-]`），而mqadmin异常时可能仍返回退出码0。部署脚本同时检查Java异常并要求真实业务结果；此前只凭退出码的Topic创建结果不作为验收证据。测试使用`roamly-verification`。

业务接入采用以下逻辑名称到物理Topic的固定映射（开发中，尚未写入适配器）：

| 原计划及已有Outbox逻辑名称 | Broker物理Topic |
|---|---|
| roamly.domain-event | roamly-domain-event |
| roamly.order-delay | roamly-order-delay |
| roamly.refund-execution | roamly-refund-execution |
| roamly.realtime-event | roamly-realtime-event |
| roamly.dead-letter | roamly-dead-letter |

旧Outbox事实不改写；正式启用业务发布器前必须实现显式白名单映射并验证真实发送。现有适配器模拟测试未发现此限制，不能作为业务接入验收。


## 真实验收与运行操作

`92dd3c0`已部署；[部署证据](verification/rocketmq-deployment.json)记录注册与Topic，[恢复证据](verification/rocketmq-runtime.json)记录SEND_OK及相同消息ID、队列和偏移在两容器重建后仍可查询。原6容器ID保持，8容器全部健康；Gateway readiness=200，identity与platform无凭据请求=401，外部internal=404。只有Gateway发布18080。无新增OpenAPI或Flyway。

本地使用`.venv/Scripts/python.exe scripts/deploy_rocketmq.py`按已提交SHA构建部署；使用`scripts/verify_rocketmq.py`执行真实发送及保留卷重建演练。IDEA业务发布器尚未接入，不能通过添加地址就启用历史Outbox发送。

VM进入`/home/ub001/roamly-cloud/releases/92dd3c0c209dfcb232599151cc17a8e006c3f3b6/rocketmq`后，使用以下操作（后续发布以verified记录为准）：

```sh
docker compose up -d --wait rocketmq-nameserver rocketmq-broker
docker compose ps rocketmq-nameserver rocketmq-broker
docker compose logs --tail 50 rocketmq-nameserver rocketmq-broker
docker compose stop rocketmq-broker rocketmq-nameserver
```

不得添加`--remove-orphans`、删除卷或覆盖其他分组配置。受限store日志中重启末尾包含空记录边界与逻辑队列截断提示，本次已通过原消息恢复检查；不据此宣称完整日志无告警。恢复验收仅覆盖正常重建，ACL、业务幂等、延迟/死信、断电/强杀、多副本和跨版本回滚未验证。
